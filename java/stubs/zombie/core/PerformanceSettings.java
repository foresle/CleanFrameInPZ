package zombie.core;

/**
 * Compile-time stub of the game class with the same name, holding only the members the mod uses.
 * <p>
 * The real class lives in {@code projectzomboid.jar}, which is closed and not available in CI. The signatures must
 * match the game, so when the game changes one of them, the stub changes together with the mod. Stubs never go into
 * the mod jar, where they would replace the real class.
 */
public final class PerformanceSettings {
    public static final PerformanceSettings instance = new PerformanceSettings();

    private PerformanceSettings() {
    }

    public static int getLockFPS() {
        throw new UnsupportedOperationException("Compile-time stub.");
    }

    public boolean isFramerateUncapped() {
        throw new UnsupportedOperationException("Compile-time stub.");
    }
}
