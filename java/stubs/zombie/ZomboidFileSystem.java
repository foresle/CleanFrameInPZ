package zombie;

import java.util.List;

/**
 * Compile-time stub of the game class with the same name, holding only the members the mod uses.
 *
 * <p>The real class lives in {@code projectzomboid.jar}, which is closed and not available in CI.
 * The signatures must match the game, so when the game changes one of them, the stub changes
 * together with the mod. Stubs exist only for compilation and never go into the mod jar.
 */
public final class ZomboidFileSystem {
    public static final ZomboidFileSystem instance = new ZomboidFileSystem();

    private ZomboidFileSystem() {}

    public String getCacheDirSub(String subPath) {
        throw new UnsupportedOperationException("Compile-time stub.");
    }

    public List<String> getModIDs() {
        throw new UnsupportedOperationException("Compile-time stub.");
    }
}
