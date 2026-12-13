package foresle.clean_frame_in_pz;

import me.zed_0xff.zombie_buddy.Patch;

/**
 * Hooks the point of a frame where the world is already drawn and the UI is not.
 */
@Patch(className = "zombie.gameStates.IngameState", methodName = "renderFrameUI")
public class RenderFrameUIPatch {
    @Patch.OnEnter
    public static void enter() {
        FrameCapture.onRenderFrameUI();
    }
}
