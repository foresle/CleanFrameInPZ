package com.phoresl.cleanframe;

import zombie.GameTime;
import zombie.ZomboidFileSystem;
import zombie.core.Core;
import zombie.core.PerformanceSettings;
import zombie.core.SpriteRenderer;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Decides on the main game thread which frames go to the video and queues their capture.
 *
 * <p>Called from the game methods that {@link Agent} hooks, so every entry point is public.
 *
 * <p>Frame duplication is on unless the JVM property {@code clean_frame_in_pz.duplicate_frames} is
 * set to {@code false}. Sound is recorded only with frame duplication, because without it the video
 * runs faster than real time.
 */
public final class FrameCapture {
    // Must match id in mod.info.
    private static final String MOD_ID = "CleanFrameInPZ";
    private static final String LOG_PREFIX = "[" + MOD_ID + "] ";
    private static final String DUPLICATE_FRAMES_PROPERTY = "clean_frame_in_pz.duplicate_frames";
    private static final String VIDEOS_DIRECTORY_NAME = "Videos";
    private static final long NANOSECONDS_PER_SECOND = 1_000_000_000L;

    // A stuck ffmpeg must not keep the game from closing.
    private static final long GAME_EXIT_WAIT_MILLISECONDS = 60_000;

    private static Recording recording;
    private static boolean disabledUntilSessionEnd;
    private static boolean uncappedWarningLogged;
    private static boolean duplicateFrames;
    private static long previousFrameNanoseconds;
    private static long videoTimeNanoseconds;
    private static long queuedFrameCount;

    // Written by the main thread on every frame and read by the sound thread, so that the video
    // and the sound skip the same pauses.
    private static volatile boolean gamePaused;

    private FrameCapture() {}

    public static void onRenderFrameUI() {
        try {
            captureFrame();
        } catch (RuntimeException exception) {
            log(
                    "Frame capture failed, recording is off until the game session ends: "
                            + exception
                            + ".");
            exception.printStackTrace(System.out);
            stopRecording();
            disabledUntilSessionEnd = true;
        }
    }

    public static void onIngameStateExit() {
        stopRecording();
        disabledUntilSessionEnd = false;
        uncappedWarningLogged = false;
    }

    /**
     * Stops the recording and waits for its file to be complete, because the threads that write it
     * end together with the game.
     */
    public static void onGameExit() {
        if (recording == null) {
            return;
        }
        Recording closingRecording = recording;
        stopRecording();
        try {
            if (!closingRecording.awaitWritten(GAME_EXIT_WAIT_MILLISECONDS)) {
                log(
                        "The video was not finished before the game closed, its parts may stay"
                                + " next to "
                                + closingRecording.path()
                                + ".");
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
    }

    /** Whether the game was paused at the last frame the main thread drew. */
    static boolean isGamePaused() {
        return gamePaused;
    }

    private static void captureFrame() {
        gamePaused = GameTime.isGamePaused();
        if (disabledUntilSessionEnd) {
            return;
        }
        // The sound learns about the pause together with this frame, so the first frame on pause
        // still goes to the video to fill the time since the previous frame. Later frames on pause
        // are skipped.
        if (gamePaused && previousFrameNanoseconds == 0) {
            return;
        }
        if (PerformanceSettings.instance.isFramerateUncapped()) {
            if (!uncappedWarningLogged) {
                log(
                        "Uncapped frame rate is not supported, nothing is recorded until the frame"
                                + " rate is capped.");
                uncappedWarningLogged = true;
            }
            stopRecording();
            return;
        }
        uncappedWarningLogged = false;

        if (recording != null && recording.isFinished()) {
            // The writer has already logged why it stopped.
            recording = null;
            disabledUntilSessionEnd = true;
            return;
        }

        int width = Core.getInstance().getScreenWidth();
        int height = Core.getInstance().getScreenHeight();
        int framesPerSecond = PerformanceSettings.getLockFPS();
        if (recording != null && !recording.matches(width, height, framesPerSecond)) {
            stopRecording();
        }
        if (recording == null && !startRecording(width, height, framesPerSecond)) {
            disabledUntilSessionEnd = true;
            return;
        }

        int copies = countCopies(framesPerSecond);
        if (gamePaused) {
            // Time spent on pause must not count as video time.
            previousFrameNanoseconds = 0;
        }
        if (copies > 0) {
            SpriteRenderer.instance.drawGeneric(new CaptureDrawer(recording, copies));
        }
    }

    /**
     * Returns how many times the current frame goes into the video.
     *
     * <p>Without duplication every frame is written once. With duplication the video timeline
     * follows real time without pauses: when the game gives fewer frames than its frame rate, a
     * frame is repeated to fill the gap.
     */
    private static int countCopies(int framesPerSecond) {
        long nowNanoseconds = System.nanoTime();
        // After a pause or at the start the sound begins together with this frame, so this frame
        // only starts the clock and the next one fills the time from here.
        long elapsedNanoseconds =
                previousFrameNanoseconds == 0 ? 0 : nowNanoseconds - previousFrameNanoseconds;
        previousFrameNanoseconds = nowNanoseconds;

        if (!duplicateFrames) {
            queuedFrameCount++;
            return 1;
        }
        videoTimeNanoseconds += elapsedNanoseconds;
        long targetFrameCount =
                Math.round(
                        (double) videoTimeNanoseconds * framesPerSecond / NANOSECONDS_PER_SECOND);
        int copies = (int) Math.max(0, targetFrameCount - queuedFrameCount);
        queuedFrameCount += copies;
        return copies;
    }

    private static boolean startRecording(int width, int height, int framesPerSecond) {
        // The agent runs in every save, so only the mod list of the save tells whether to
        // record it.
        if (!ZomboidFileSystem.instance.getModIDs().contains(MOD_ID)) {
            log("The mod is off in the mod list of this save, nothing is recorded.");
            return false;
        }
        String duplicateFramesValue = System.getProperty(DUPLICATE_FRAMES_PROPERTY, "true");
        switch (duplicateFramesValue) {
            case "true" -> duplicateFrames = true;
            case "false" -> duplicateFrames = false;
            default -> {
                log(
                        "Property "
                                + DUPLICATE_FRAMES_PROPERTY
                                + " is '"
                                + duplicateFramesValue
                                + "', expected true or false. Recording is off until the game"
                                + " session ends.");
                return false;
            }
        }

        Path videosDirectory =
                Path.of(ZomboidFileSystem.instance.getCacheDirSub(VIDEOS_DIRECTORY_NAME));
        try {
            Files.createDirectories(videosDirectory);
            recording =
                    Recording.start(
                            videosDirectory, width, height, framesPerSecond, duplicateFrames);
        } catch (IOException exception) {
            log(
                    "Can't start recording, recording is off until the game session ends: "
                            + exception
                            + ".");
            return false;
        }
        previousFrameNanoseconds = 0;
        videoTimeNanoseconds = 0;
        queuedFrameCount = 0;
        log(
                "Recording started: "
                        + recording.path()
                        + " (duplicate frames: "
                        + duplicateFrames
                        + ", sound: "
                        + recording.hasSound()
                        + ").");
        return true;
    }

    private static void stopRecording() {
        if (recording == null) {
            return;
        }
        recording.finish();
        log("Recording stopped after " + queuedFrameCount + " frames: " + recording.path() + ".");
        recording = null;
        // A game session that starts on pause must not start a recording.
        previousFrameNanoseconds = 0;
    }

    static void log(String message) {
        System.out.println(LOG_PREFIX + message);
    }
}
