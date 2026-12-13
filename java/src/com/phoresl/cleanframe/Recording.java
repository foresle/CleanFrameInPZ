package com.phoresl.cleanframe;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.WritableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * One video file: an {@code ffmpeg} process that reads raw RGBA frames from its standard input.
 *
 * <p>The render thread fills buffers from a fixed pool and a writer thread pipes them to {@code
 * ffmpeg}, so the render thread waits only when the encoder falls behind by the whole pool.
 *
 * <p>With sound, the frames go to a temporary video file and the sound to a temporary raw file.
 * When the recording ends, the writer joins them into the final file with the sound as a FLAC track
 * and deletes both.
 */
public final class Recording {
    private static final int BUFFER_COUNT = 4;
    private static final int BYTES_PER_PIXEL = 4;
    private static final long FREE_BUFFER_POLL_MILLISECONDS = 100;
    private static final DateTimeFormatter FILE_DATE_FORMAT =
            DateTimeFormatter.ofPattern("yyyyMMddHHmmssSSS");
    private static final QueuedFrame END_MARKER = new QueuedFrame(null, 0);

    private record QueuedFrame(ByteBuffer buffer, int copies) {}

    private final int width;
    private final int height;
    private final int framesPerSecond;
    private final Path path;
    private final Path videoPath;
    // Null when the recording has no sound.
    private final AudioCapture audio;
    private final Process process;
    private final WritableByteChannel channel;
    private final BlockingQueue<ByteBuffer> freeBuffers;
    private final BlockingQueue<QueuedFrame> queuedFrames;
    private final Thread writerThread;
    private volatile boolean finished;

    private Recording(
            int width,
            int height,
            int framesPerSecond,
            Path path,
            Path videoPath,
            AudioCapture audio,
            Process process) {
        this.width = width;
        this.height = height;
        this.framesPerSecond = framesPerSecond;
        this.path = path;
        this.videoPath = videoPath;
        this.audio = audio;
        this.process = process;
        this.channel = Channels.newChannel(process.getOutputStream());
        this.freeBuffers = new ArrayBlockingQueue<>(BUFFER_COUNT);
        this.queuedFrames = new LinkedBlockingQueue<>();
        for (int i = 0; i < BUFFER_COUNT; i++) {
            freeBuffers.add(ByteBuffer.allocateDirect(width * height * BYTES_PER_PIXEL));
        }
        this.writerThread = new Thread(this::writeFrames, "CleanFrameInPZ writer");
        // A daemon thread does not keep the game from quitting.
        this.writerThread.setDaemon(true);
    }

    /**
     * Starts a recording. When {@code withSound} is set but the sound cannot be captured, the
     * reason is logged and the video is recorded without sound.
     */
    public static Recording start(
            Path directory, int width, int height, int framesPerSecond, boolean withSound)
            throws IOException {
        String baseName =
                LocalDateTime.now().format(FILE_DATE_FORMAT)
                        + "_"
                        + width
                        + "x"
                        + height
                        + "_"
                        + framesPerSecond
                        + "fps";
        Path path = directory.resolve(baseName + ".mkv");

        AudioCapture audio = null;
        if (withSound) {
            try {
                audio = AudioCapture.prepare(directory.resolve(baseName + ".audio.raw"));
            } catch (RuntimeException exception) {
                FrameCapture.log(
                        "Can't capture the sound, recording without it: " + exception + ".");
            }
        }
        Path videoPath = audio == null ? path : directory.resolve(baseName + ".video.mkv");

        List<String> command =
                List.of(
                        "ffmpeg",
                        "-hide_banner",
                        "-loglevel",
                        "warning",
                        "-nostdin",
                        "-f",
                        "rawvideo",
                        "-pixel_format",
                        "rgba",
                        "-video_size",
                        width + "x" + height,
                        "-framerate",
                        String.valueOf(framesPerSecond),
                        "-i",
                        "pipe:0",
                        // OpenGL returns rows from the bottom up.
                        "-vf",
                        "vflip",
                        "-c:v",
                        "libx264",
                        "-preset",
                        "veryfast",
                        "-crf",
                        "18",
                        "-pix_fmt",
                        "yuv420p",
                        videoPath.toString());
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        // The sound starts only now, so that it does not run ahead of the video.
        if (audio != null) {
            audio.start();
        }

        Recording recording =
                new Recording(width, height, framesPerSecond, path, videoPath, audio, process);
        recording.writerThread.start();
        Thread outputThread =
                new Thread(() -> forwardFfmpegOutput(process), "CleanFrameInPZ ffmpeg output");
        outputThread.setDaemon(true);
        outputThread.start();
        return recording;
    }

    public int width() {
        return width;
    }

    public int height() {
        return height;
    }

    public Path path() {
        return path;
    }

    public boolean hasSound() {
        return audio != null;
    }

    public boolean isFinished() {
        return finished;
    }

    public boolean matches(int width, int height, int framesPerSecond) {
        return this.width == width
                && this.height == height
                && this.framesPerSecond == framesPerSecond;
    }

    /** Waits for a free buffer. Returns {@code null} when the recording finished while waiting. */
    public ByteBuffer takeFreeBuffer() throws InterruptedException {
        while (!finished) {
            ByteBuffer buffer =
                    freeBuffers.poll(FREE_BUFFER_POLL_MILLISECONDS, TimeUnit.MILLISECONDS);
            if (buffer != null) {
                return buffer;
            }
        }
        return null;
    }

    /**
     * Waits until the writer has saved the file after {@link #finish}. Returns {@code false} when
     * it is still working after {@code milliseconds}.
     */
    public boolean awaitWritten(long milliseconds) throws InterruptedException {
        writerThread.join(milliseconds);
        return !writerThread.isAlive();
    }

    public void queueFrame(ByteBuffer buffer, int copies) {
        queuedFrames.add(new QueuedFrame(buffer, copies));
    }

    /**
     * Stops the sound and lets the writer flush the queued frames and close {@code ffmpeg}. Does
     * not wait for it.
     */
    public void finish() {
        finished = true;
        if (audio != null) {
            audio.finish();
        }
        queuedFrames.add(END_MARKER);
    }

    private void writeFrames() {
        try {
            while (true) {
                QueuedFrame frame = queuedFrames.take();
                if (frame == END_MARKER) {
                    break;
                }
                for (int copy = 0; copy < frame.copies(); copy++) {
                    ByteBuffer view = frame.buffer().duplicate();
                    while (view.hasRemaining()) {
                        channel.write(view);
                    }
                }
                freeBuffers.add(frame.buffer());
            }
            channel.close();
            int exitCode = process.waitFor();
            if (exitCode != 0) {
                FrameCapture.log("ffmpeg exited with code " + exitCode + " for " + videoPath + ".");
                discardSound();
                return;
            }
        } catch (IOException | InterruptedException exception) {
            finished = true;
            process.destroy();
            FrameCapture.log(
                    "Can't write frames to ffmpeg for " + videoPath + ": " + exception + ".");
            discardSound();
            return;
        }

        if (audio == null) {
            FrameCapture.log("Video saved: " + path + ".");
            return;
        }
        try {
            addSound();
        } catch (InterruptedException exception) {
            FrameCapture.log(
                    "Adding the sound was interrupted, the parts stay in "
                            + videoPath
                            + " and "
                            + audio.path()
                            + ".");
            Thread.currentThread().interrupt();
        }
    }

    /** Joins the temporary video and sound files into the final file and deletes them. */
    private void addSound() throws InterruptedException {
        audio.awaitFinished();
        if (audio.failed()) {
            try {
                Files.move(videoPath, path);
            } catch (IOException exception) {
                FrameCapture.log(
                        "Can't rename " + videoPath + " to " + path + ": " + exception + ".");
                return;
            }
            deleteTemporaryFile(audio.path());
            FrameCapture.log("Video saved without sound: " + path + ".");
            return;
        }

        List<String> command =
                List.of(
                        "ffmpeg",
                        "-hide_banner",
                        "-loglevel",
                        "warning",
                        "-nostdin",
                        "-i",
                        videoPath.toString(),
                        "-f",
                        "s16le",
                        "-ar",
                        String.valueOf(audio.sampleRate()),
                        "-ch_layout",
                        "stereo",
                        "-i",
                        audio.path().toString(),
                        "-map",
                        "0:v",
                        "-map",
                        "1:a",
                        "-c:v",
                        "copy",
                        // The video and the sound stop at slightly different moments, so the
                        // sound is padded with silence and cut at the end of the video.
                        "-af",
                        "apad",
                        "-shortest",
                        "-c:a",
                        "flac",
                        path.toString());
        int exitCode;
        try {
            Process joinProcess = new ProcessBuilder(command).redirectErrorStream(true).start();
            forwardFfmpegOutput(joinProcess);
            exitCode = joinProcess.waitFor();
        } catch (IOException exception) {
            FrameCapture.log(
                    "Can't start ffmpeg to add the sound, the parts stay in "
                            + videoPath
                            + " and "
                            + audio.path()
                            + ": "
                            + exception
                            + ".");
            return;
        }
        if (exitCode != 0) {
            deleteTemporaryFile(path);
            FrameCapture.log(
                    "ffmpeg exited with code "
                            + exitCode
                            + " while adding the sound, the parts stay in "
                            + videoPath
                            + " and "
                            + audio.path()
                            + ".");
            return;
        }
        deleteTemporaryFile(videoPath);
        deleteTemporaryFile(audio.path());
        FrameCapture.log("Video saved: " + path + ".");
    }

    /** Stops the sound of a recording whose video failed and deletes the sound file. */
    private void discardSound() {
        if (audio == null) {
            return;
        }
        audio.finish();
        try {
            audio.awaitFinished();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return;
        }
        deleteTemporaryFile(audio.path());
    }

    private static void deleteTemporaryFile(Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException exception) {
            FrameCapture.log("Can't delete " + file + ": " + exception + ".");
        }
    }

    private static void forwardFfmpegOutput(Process process) {
        try (BufferedReader reader =
                new BufferedReader(
                        new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                FrameCapture.log("ffmpeg: " + line);
            }
        } catch (IOException exception) {
            FrameCapture.log("Can't read ffmpeg output: " + exception + ".");
        }
    }
}
