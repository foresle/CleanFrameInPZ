package com.phoresl.cleanframe;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * Copies the game sound into a raw file of 16-bit stereo samples while the game is not paused.
 *
 * <p>The sound comes from the echo cancellation of voice chat in the native FMOD integration of the
 * game. It keeps a DSP on the FMOD master channel group whose native callback copies the first two
 * channels of the mix into the ring buffers {@code dspbuf_l} and {@code dspbuf_r} and advances
 * {@code dspbuf_write}. A thread of the mod reads these buffers. A DSP of the mod would need a Java
 * callback on the FMOD mixer thread, and the JVM cannot attach that thread, because its stack is
 * too small.
 *
 * <p>None of this is a public interface of the game, so a game update can remove it. Then {@link
 * #prepare} fails and the video is recorded without sound.
 */
@SuppressWarnings("restricted")
final class AudioCapture {
    private static final String INTEGRATION_LIBRARY = "libfmodintegration64.so";
    private static final String CORE_LIBRARY = "libfmod.so.14";
    private static final int FMOD_OK = 0;

    // The ring buffer length in sample frames, from the size of the dspbuf_l symbol.
    private static final int RING_FRAMES = 20480;

    private static final long POLL_MILLISECONDS = 20;
    private static final long NANOSECONDS_PER_SECOND = 1_000_000_000L;
    private static final long SILENT_BUFFER_WARNING_NANOSECONDS = NANOSECONDS_PER_SECOND;

    // Loaded once, because every library lookup in the global arena keeps a library reference.
    private static SymbolLookup integration;
    private static int sampleRate;

    private final Path path;
    private final MemorySegment left;
    private final MemorySegment right;
    private final MemorySegment writeIndex;
    private final ByteBuffer buffer;
    private final ByteBuffer silence;
    private final Thread thread;
    private FileChannel output;
    private volatile boolean finishing;
    private volatile boolean failed;
    private int readIndex;
    private long previousPollNanoseconds;
    private long unpausedNanoseconds;
    private long copiedFrameCount;
    private long lostFrameCount;
    private boolean silentBufferLogged;

    private AudioCapture(Path path) {
        this.path = path;
        long ringBytes = RING_FRAMES * ValueLayout.JAVA_SHORT.byteSize();
        MemorySegment leftSymbol = integration.findOrThrow("dspbuf_l");
        MemorySegment rightSymbol = integration.findOrThrow("dspbuf_r");
        // The game keeps the right buffer directly before the left one, so their distance shows
        // whether the buffers still have the length the mod reads.
        long distance = leftSymbol.address() - rightSymbol.address();
        if (distance != ringBytes) {
            throw new IllegalStateException(
                    "The sound buffers of the game are "
                            + distance
                            + " bytes apart, expected "
                            + ringBytes);
        }
        this.left = leftSymbol.reinterpret(ringBytes);
        this.right = rightSymbol.reinterpret(ringBytes);
        this.writeIndex =
                integration
                        .findOrThrow("dspbuf_write")
                        .reinterpret(ValueLayout.JAVA_INT.byteSize());
        this.buffer =
                ByteBuffer.allocate(RING_FRAMES * 2 * Short.BYTES).order(ByteOrder.LITTLE_ENDIAN);
        this.silence = ByteBuffer.allocate(buffer.capacity());
        this.thread = new Thread(this::run, "CleanFrameInPZ audio");
        // A daemon thread does not keep the game from quitting.
        this.thread.setDaemon(true);
    }

    /**
     * Checks that the game exposes its sound as expected and prepares a capture into a file of
     * {@code directory} without creating it yet. Throws when the sound is not available.
     *
     * <p>The raw file has no header, so its name carries the sample rate. Without it, the parts
     * left by a crash could not be joined by hand.
     */
    static AudioCapture prepare(Path directory, String baseName) {
        if (integration == null) {
            SymbolLookup library = SymbolLookup.libraryLookup(INTEGRATION_LIBRARY, Arena.global());
            sampleRate = readSampleRate(library);
            integration = library;
        }
        return new AudioCapture(directory.resolve(baseName + "." + sampleRate + "hz.audio.raw"));
    }

    /**
     * Creates the file and starts copying the sound from this moment. When the file cannot be
     * created, the reason is logged and the capture counts as failed.
     */
    void start() {
        try {
            output =
                    FileChannel.open(path, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        } catch (IOException exception) {
            failed = true;
            FrameCapture.log("Can't create the sound file " + path + ": " + exception + ".");
            return;
        }
        readIndex = writeIndex.get(ValueLayout.JAVA_INT, 0);
        previousPollNanoseconds = System.nanoTime();
        thread.start();
    }

    Path path() {
        return path;
    }

    int sampleRate() {
        return sampleRate;
    }

    /** Whether the sound file is missing or incomplete. The reason is already logged. */
    boolean failed() {
        return failed;
    }

    /** Stops copying after the sound that has already arrived. Does not wait for it. */
    void finish() {
        finishing = true;
    }

    /** Waits until the file is complete and closed. Returns at once when it never started. */
    void awaitFinished() throws InterruptedException {
        thread.join();
    }

    private static int readSampleRate(SymbolLookup library) {
        // The integration library keeps the FMOD core system it created in globalSystem.
        MemorySegment system =
                library.findOrThrow("globalSystem")
                        .reinterpret(ValueLayout.ADDRESS.byteSize())
                        .get(ValueLayout.ADDRESS, 0);
        SymbolLookup core = SymbolLookup.libraryLookup(CORE_LIBRARY, Arena.global());
        MethodHandle getSoftwareFormat =
                Linker.nativeLinker()
                        .downcallHandle(
                                core.findOrThrow("FMOD_System_GetSoftwareFormat"),
                                FunctionDescriptor.of(
                                        ValueLayout.JAVA_INT,
                                        ValueLayout.ADDRESS,
                                        ValueLayout.ADDRESS,
                                        ValueLayout.ADDRESS,
                                        ValueLayout.ADDRESS));
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment rate = arena.allocate(ValueLayout.JAVA_INT);
            int result;
            try {
                // The speaker mode and the raw speaker count are optional, so they get null.
                result =
                        (int)
                                getSoftwareFormat.invokeExact(
                                        system, rate, MemorySegment.NULL, MemorySegment.NULL);
            } catch (Throwable throwable) {
                throw new IllegalStateException(
                        "Can't call FMOD_System_GetSoftwareFormat", throwable);
            }
            if (result != FMOD_OK) {
                throw new IllegalStateException(
                        "FMOD_System_GetSoftwareFormat returned FMOD result " + result);
            }
            return rate.get(ValueLayout.JAVA_INT, 0);
        }
    }

    private void run() {
        try {
            while (!finishing) {
                Thread.sleep(POLL_MILLISECONDS);
                copyNewSound();
            }
            copyNewSound();
        } catch (IOException | RuntimeException exception) {
            failed = true;
            FrameCapture.log("Can't write the sound to " + path + ": " + exception + ".");
        } catch (InterruptedException exception) {
            failed = true;
            FrameCapture.log("Sound capture was interrupted for " + path + ".");
            Thread.currentThread().interrupt();
        } finally {
            try {
                output.close();
            } catch (IOException exception) {
                failed = true;
                FrameCapture.log("Can't close the sound file " + path + ": " + exception + ".");
            }
        }
        if (lostFrameCount > 0) {
            FrameCapture.log(
                    "Sound capture fell behind, "
                            + lostFrameCount * 1000 / sampleRate
                            + " ms of sound are replaced with silence in "
                            + path
                            + ".");
        }
    }

    /** Writes the sound that arrived since the previous call, or skips it while on pause. */
    private void copyNewSound() throws IOException {
        long nowNanoseconds = System.nanoTime();
        long elapsedNanoseconds = nowNanoseconds - previousPollNanoseconds;
        previousPollNanoseconds = nowNanoseconds;
        int currentWriteIndex = writeIndex.get(ValueLayout.JAVA_INT, 0);
        int newFrames = Math.floorMod(currentWriteIndex - readIndex, RING_FRAMES);
        readIndex = currentWriteIndex;
        if (FrameCapture.isGamePaused()) {
            // The game keeps mixing music and UI sounds on pause, and the video skips the pause.
            return;
        }

        // When the thread is late by more than the whole ring, the index shows only the last lap
        // and the older sound is overwritten. Silence keeps the sound as long as the video.
        long ringNanoseconds = RING_FRAMES * NANOSECONDS_PER_SECOND / sampleRate;
        if (elapsedNanoseconds > ringNanoseconds) {
            long missingFrames =
                    elapsedNanoseconds * sampleRate / NANOSECONDS_PER_SECOND - newFrames;
            if (missingFrames > 0) {
                writeSilence(missingFrames);
                lostFrameCount += missingFrames;
            }
        }

        buffer.clear();
        for (int i = 0; i < newFrames; i++) {
            int index = (readIndex - newFrames + i + RING_FRAMES) % RING_FRAMES;
            buffer.putShort(left.getAtIndex(ValueLayout.JAVA_SHORT, index));
            buffer.putShort(right.getAtIndex(ValueLayout.JAVA_SHORT, index));
        }
        buffer.flip();
        write(buffer);
        copiedFrameCount += newFrames;

        unpausedNanoseconds += elapsedNanoseconds;
        if (copiedFrameCount == 0
                && unpausedNanoseconds > SILENT_BUFFER_WARNING_NANOSECONDS
                && !silentBufferLogged) {
            FrameCapture.log(
                    "The sound buffer of the game does not advance, the video may be silent: "
                            + path
                            + ".");
            silentBufferLogged = true;
        }
    }

    private void writeSilence(long frames) throws IOException {
        long remainingBytes = frames * 2 * Short.BYTES;
        while (remainingBytes > 0) {
            silence.clear();
            silence.limit((int) Math.min(remainingBytes, silence.capacity()));
            remainingBytes -= silence.remaining();
            write(silence);
        }
    }

    private void write(ByteBuffer data) throws IOException {
        while (data.hasRemaining()) {
            output.write(data);
        }
    }
}
