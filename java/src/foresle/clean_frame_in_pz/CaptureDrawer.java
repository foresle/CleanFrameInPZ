package foresle.clean_frame_in_pz;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GL30;

import zombie.core.textures.TextureDraw;

import java.nio.ByteBuffer;

/**
 * Reads the screen on the render thread at the point where it was queued and hands the pixels to
 * the recording.
 */
public class CaptureDrawer extends TextureDraw.GenericDrawer {
    private final Recording recording;
    private final int copies;

    public CaptureDrawer(Recording recording, int copies) {
        this.recording = recording;
        this.copies = copies;
    }

    @Override
    public void render() {
        if (recording.isFinished()) {
            return;
        }
        ByteBuffer buffer;
        try {
            buffer = recording.takeFreeBuffer();
        } catch (InterruptedException exception) {
            FrameCapture.log(
                    "Render thread was interrupted while waiting for a free buffer, the frame is"
                            + " skipped.");
            Thread.currentThread().interrupt();
            return;
        }
        if (buffer == null) {
            return;
        }

        // The game may have another framebuffer or a pixel buffer bound here, so both are restored
        // afterwards.
        int previousReadFramebuffer = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        int previousPixelPackBuffer = GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING);
        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, 0);
        GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, 0);

        buffer.clear();
        GL11.glReadPixels(
                0,
                0,
                recording.width(),
                recording.height(),
                GL11.GL_RGBA,
                GL11.GL_UNSIGNED_BYTE,
                buffer);

        GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, previousPixelPackBuffer);
        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, previousReadFramebuffer);

        recording.queueFrame(buffer, copies);
    }
}
