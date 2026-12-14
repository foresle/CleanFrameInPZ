# How the capture works

This document describes how CleanFrameInPZ takes the picture and the sound from Project Zomboid. Installation and usage are in the [README](README.md).

## Picture

The game draws each frame in two steps. The main game thread decides what to draw and fills a list of drawing commands, and a separate render thread later carries them out with OpenGL. The game draws its interface last, after the world and the names, speech and action progress bars shown over characters, so these are in the video.

The mod is a Java agent, code that the game is launched with and that can change game classes as they load. It inserts a call to the mod at the start of the game method that begins drawing the interface. There the mod adds its own command to the list, between the world and the interface. When the render thread runs this command, the world is fully drawn and the interface is not, and the command copies the image.

The copied images go through a writer thread to `ffmpeg`, which encodes them to H.264 with `libx264`. Encoding runs alongside the game, so recording barely slows it down.

While the game is paused, no images are copied, so the pause is not in the video. When the game renders fewer frames per second than its frame rate limit setting, the mod writes some images more than once, so the video plays at the real pace of play. This can be turned off, and then the video plays faster than real time and has no sound.

A new file starts when the resolution or the frame rate limit changes, because the video is encoded with a fixed resolution and frame rate.

## Sound

The game plays its sound through FMOD, a commercial audio engine. The Java part of the game offers no way to read the mixed sound, and Java code cannot run inside the FMOD mixer without crashing the game.

The game's own native code already copies the final stereo mix into memory for voice chat echo cancellation. It keeps the sound in buffers that are constantly overwritten with the latest sound. The mod reads these buffers from its own thread through the Foreign Function and Memory API, the part of Java that reads native memory. The mod uses the same pause decision for the sound as for the picture, so sound from paused moments is discarded too.

During the recording the sound goes to a temporary file next to the temporary video file. When the recording ends, `ffmpeg` joins them into the final file without encoding the video again, with the sound as a FLAC track trimmed to the length of the video. When the game closes, it waits for the join to finish. If the game crashes or is killed, both temporary files stay in the videos folder and are not joined.

These sound buffers are not a public interface of the game. If a game update removes them, the mod logs that it cannot capture the sound and records the video without it. If an update changes how they work, the sound in the video may break.
