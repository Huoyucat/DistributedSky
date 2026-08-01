package io.github.huoyucat.distributedsky.common;

import java.time.Instant;
import java.util.Objects;

public record WorkerHello(
        int protocolVersion,
        String workerId,
        String minecraftVersion,
        String modVersion,
        String buildFingerprint,
        Instant connectedAt
) {
    public WorkerHello {
        ShardDefinition.requireId(workerId, "workerId");
        Objects.requireNonNull(minecraftVersion, "minecraftVersion");
        Objects.requireNonNull(modVersion, "modVersion");
        Objects.requireNonNull(connectedAt, "connectedAt");
        if (protocolVersion != ProtocolConstants.PROTOCOL_VERSION) {
            throw new IllegalArgumentException("Unsupported worker protocol");
        }
        if (!SnapshotHash.isSha256(buildFingerprint)) {
            throw new IllegalArgumentException("Invalid buildFingerprint");
        }
    }
}
