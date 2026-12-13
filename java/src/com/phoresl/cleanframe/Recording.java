package com.phoresl.cleanframe;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.WritableByteChannel;
import java.nio.charset.StandardCharsets;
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
    private final Process process;
    private final WritableByteChannel channel;
    private final BlockingQueue<ByteBuffer> freeBuffers;
    private final BlockingQueue<QueuedFrame> queuedFrames;
    private final Thread writerThread;
    private volatile boolean finished;

    private Recording(int width, int height, int framesPerSecond, Path path, Process process) {
        this.width = width;
        this.height = height;
        this.framesPerSecond = framesPerSecond;
        this.path = path;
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

    public static Recording start(Path directory, int width, int height, int framesPerSecond)
            throws IOException {
        String fileName =
                LocalDateTime.now().format(FILE_DATE_FORMAT)
                        + "_"
                        + width
                        + "x"
                        + height
                        + "_"
                        + framesPerSecond
                        + "fps.mkv";
        Path path = directory.resolve(fileName);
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
                        path.toString());
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();

        Recording recording = new Recording(width, height, framesPerSecond, path, process);
        recording.writerThread.start();
        Thread outputThread =
                new Thread(recording::forwardFfmpegOutput, "CleanFrameInPZ ffmpeg output");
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

    /** Lets the writer flush the queued frames and close {@code ffmpeg}. Does not wait for it. */
    public void finish() {
        finished = true;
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
            if (exitCode == 0) {
                FrameCapture.log("Video saved: " + path + ".");
            } else {
                FrameCapture.log("ffmpeg exited with code " + exitCode + " for " + path + ".");
            }
        } catch (IOException | InterruptedException exception) {
            finished = true;
            process.destroy();
            FrameCapture.log("Can't write frames to ffmpeg for " + path + ": " + exception + ".");
        }
    }

    private void forwardFfmpegOutput() {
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
