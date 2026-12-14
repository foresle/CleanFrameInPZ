package zombie.core;

import zombie.core.textures.TextureDraw;

/**
 * Compile-time stub of the game class with the same name, holding only the members the mod uses.
 *
 * <p>The real class lives in {@code projectzomboid.jar}, which is closed and not available in CI.
 * The signatures must match the game, so when the game changes one of them, the stub changes
 * together with the mod. Stubs exist only for compilation and never go into the mod jar.
 */
public final class SpriteRenderer {
    public static final SpriteRenderer instance = new SpriteRenderer();

    private SpriteRenderer() {}

    public TextureDraw drawGeneric(TextureDraw.GenericDrawer genericDrawer) {
        throw new UnsupportedOperationException("Compile-time stub.");
    }
}
