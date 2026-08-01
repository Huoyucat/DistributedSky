package io.github.huoyucat.distributedsky.common;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

public record LeaseRenewRequest(
        UUID leaseId,
        String workerId,
        String shardId,
        long fenceEpoch,
        long acknowledgedRevision,
        long acknowledgedTick,
        String headFrameHash,
        Instant requestedAt
) {
    public LeaseRenewRequest {
        Objects.requireNonNull(leaseId, "leaseId");
        ShardDefinition.requireId(workerId, "workerId");
        ShardDefinition.requireId(shardId, "shardId");
        Objects.requireNonNull(requestedAt, "requestedAt");
        if (fenceEpoch < 1 || acknowledgedRevision < 1 || acknowledgedTick < 0) {
            throw new IllegalArgumentException("Invalid lease renewal counters");
        }
        if (!SnapshotHash.isSha256(headFrameHash)) {
            throw new IllegalArgumentException("Invalid headFrameHash");
        }
    }
}
