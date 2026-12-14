package zombie.core;

/**
 * Compile-time stub of the game class with the same name, holding only the members the mod uses.
 *
 * <p>The real class lives in {@code projectzomboid.jar}, which is closed and not available in CI.
 * The signatures must match the game, so when the game changes one of them, the stub changes
 * together with the mod. Stubs exist only for compilation and never go into the mod jar.
 */
public final class Core {
    private Core() {}

    public static Core getInstance() {
        throw new UnsupportedOperationException("Compile-time stub.");
    }

    public int getScreenWidth() {
        throw new UnsupportedOperationException("Compile-time stub.");
    }

    public int getScreenHeight() {
        throw new UnsupportedOperationException("Compile-time stub.");
    }
}
