package foresle.clean_frame_in_pz;

import me.zed_0xff.zombie_buddy.Patch;

/**
 * Ends the current video when the player leaves the game session.
 */
@Patch(className = "zombie.gameStates.IngameState", methodName = "exit")
public class IngameStateExitPatch {
    @Patch.OnEnter
    public static void enter() {
        FrameCapture.onIngameStateExit();
    }
}
