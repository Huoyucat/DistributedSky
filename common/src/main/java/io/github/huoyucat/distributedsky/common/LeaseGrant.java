package io.github.huoyucat.distributedsky.common;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

public record LeaseGrant(
        UUID leaseId,
        UUID worldId,
        String shardId,
        String workerId,
        long fenceEpoch,
        long baseRevision,
        long baseTick,
        String baseFrameHash,
        Instant issuedAt,
        Instant expiresAt,
        int frameTicks
) {
    public LeaseGrant {
        Objects.requireNonNull(leaseId, "leaseId");
        Objects.requireNonNull(worldId, "worldId");
        ShardDefinition.requireId(shardId, "shardId");
        ShardDefinition.requireId(workerId, "workerId");
        Objects.requireNonNull(issuedAt, "issuedAt");
        Objects.requireNonNull(expiresAt, "expiresAt");
        if (fenceEpoch < 1 || baseRevision < 1 || baseTick < 0) {
            throw new IllegalArgumentException("Lease counters are invalid");
        }
        if (!SnapshotHash.isSha256(baseFrameHash)) {
            throw new IllegalArgumentException("Invalid baseFrameHash");
        }
        if (frameTicks != ProtocolConstants.FRAME_TICKS) {
            throw new IllegalArgumentException("frameTicks must be exactly "
                    + ProtocolConstants.FRAME_TICKS);
        }
        if (!expiresAt.isAfter(issuedAt)) {
            throw new IllegalArgumentException("Lease expiry must follow issue time");
        }
    }

    public boolean isValidAt(Instant now) {
        return now.isBefore(expiresAt);
    }

    public boolean mayStartFrameAt(Instant now) {
        return Duration.between(now, expiresAt).compareTo(
                Duration.ofSeconds(ProtocolConstants.LEASE_START_GUARD_SECONDS)) >= 0;
    }

    public LeaseGrant renewed(Instant now) {
        if (!isValidAt(now)) {
            throw new IllegalStateException("Expired lease cannot be renewed");
        }
        return new LeaseGrant(
                leaseId, worldId, shardId, workerId, fenceEpoch, baseRevision,
                baseTick, baseFrameHash, issuedAt,
                now.plusSeconds(ProtocolConstants.LEASE_TTL_SECONDS), frameTicks);
    }
}
