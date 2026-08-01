package io.github.huoyucat.distributedsky.common;

import java.nio.file.Path;
import java.util.Objects;

public record BootstrapFile(
        String relativePath,
        String payloadHash,
        long payloadLength,
        int payloadIndex
) implements Comparable<BootstrapFile> {
    public BootstrapFile {
        Objects.requireNonNull(relativePath, "relativePath");
        if (!SnapshotHash.isSha256(payloadHash)) {
            throw new IllegalArgumentException("Invalid bootstrap payloadHash");
        }
        if (payloadLength < 0 || payloadLength > ProtocolConstants.MAX_WIRE_PAYLOAD_BYTES
                || payloadIndex < 0) {
            throw new IllegalArgumentException("Invalid bootstrap payload reference");
        }
        Path path = Path.of(relativePath);
        String normalized = path.normalize().toString().replace('\\', '/');
        if (path.isAbsolute() || !normalized.equals(relativePath)
                || normalized.startsWith("../") || normalized.equals("..")
                || !(normalized.equals("level.dat")
                || normalized.equals(ProtocolConstants.WORLD_GEN_SETTINGS)
                || normalized.startsWith("datapacks/"))) {
            throw new IllegalArgumentException("Unsafe bootstrap path: " + relativePath);
        }
    }

    @Override
    public int compareTo(BootstrapFile other) {
        return relativePath.compareTo(other.relativePath);
    }
}
