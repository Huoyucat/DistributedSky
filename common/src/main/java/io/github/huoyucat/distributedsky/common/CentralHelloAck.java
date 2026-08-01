package io.github.huoyucat.distributedsky.common;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

public record CentralHelloAck(
        int protocolVersion,
        UUID worldId,
        String buildFingerprint,
        int frameTicks,
        int haloRadius,
        Instant acceptedAt
) {
    public CentralHelloAck {
        Objects.requireNonNull(worldId, "worldId");
        Objects.requireNonNull(acceptedAt, "acceptedAt");
        if (protocolVersion != ProtocolConstants.PROTOCOL_VERSION
                || frameTicks != ProtocolConstants.FRAME_TICKS
                || haloRadius != ProtocolConstants.HALO_RADIUS
                || !SnapshotHash.isSha256(buildFingerprint)) {
            throw new IllegalArgumentException("Invalid Central hello acknowledgement");
        }
    }
}
