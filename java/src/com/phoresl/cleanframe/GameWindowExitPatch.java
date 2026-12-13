package com.phoresl.cleanframe;

import me.zed_0xff.zombie_buddy.Patch;

/**
 * Finishes the current video when the game closes. Quitting straight to the desktop skips the main
 * menu, so {@link IngameStateExitPatch} does not run then.
 */
@Patch(className = "zombie.GameWindow", methodName = "exit")
public class GameWindowExitPatch {
    @Patch.OnEnter
    public static void enter() {
        FrameCapture.onGameExit();
    }
}
