package io.github.huoyucat.distributedsky.common;

import java.nio.file.Path;

/**
 * Minecraft 26.2 stores even the Overworld below its namespaced dimensions
 * directory. Snapshot paths intentionally remain the stable protocol paths
 * region/..., entities/... and poi/...; this class maps them to live storage.
 */
public final class Minecraft26Storage {
    private Minecraft26Storage() {
    }

    public static Path overworldDirectory(Path worldDirectory) {
        return worldDirectory.resolve("dimensions/minecraft/overworld");
    }

    public static Path resolveWorldPayload(Path worldDirectory, String relative)
            throws ProtocolException {
        Path root = ProtocolConstants.REGION_FILES.contains(relative)
                ? overworldDirectory(worldDirectory)
                : worldDirectory;
        return SnapshotLayout.resolvePayload(root, relative);
    }
}
