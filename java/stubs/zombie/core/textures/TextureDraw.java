package zombie.core.textures;

/**
 * Compile-time stub of the game class with the same name, holding only the members the mod uses.
 * <p>
 * The real class lives in {@code projectzomboid.jar}, which is closed and not available in CI. The signatures must
 * match the game, so when the game changes one of them, the stub changes together with the mod. Stubs never go into
 * the mod jar, where they would replace the real class.
 */
public final class TextureDraw {
    private TextureDraw() {
    }

    /**
     * Stub of the nested game class that runs custom code on the render thread.
     */
    public abstract static class GenericDrawer {
        public abstract void render();
    }
}
