package io.github.huoyucat.distributedsky.common;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

public record FrameAck(
        UUID frameId,
        UUID requestId,
        UUID leaseId,
        long committedRevision,
        long committedTick,
        String headFrameHash,
        Instant committedAt,
        long durableHead,
        List<Long> appliedSeqs,
        String playerStateHash
) {
    public FrameAck {
        Objects.requireNonNull(frameId, "frameId");
        Objects.requireNonNull(requestId, "requestId");
        Objects.requireNonNull(leaseId, "leaseId");
        Objects.requireNonNull(committedAt, "committedAt");
        if (committedRevision < 2 || committedTick < ProtocolConstants.FRAME_TICKS) {
            throw new IllegalArgumentException("Invalid committed frame counters");
        }
        if (!SnapshotHash.isSha256(headFrameHash)) {
            throw new IllegalArgumentException("Invalid headFrameHash");
        }
        if (durableHead < 0 || durableHead > committedRevision) {
            throw new IllegalArgumentException("durableHead outside [0, committedRevision]");
        }
        appliedSeqs = appliedSeqs == null ? List.of() : List.copyOf(appliedSeqs);
        if (playerStateHash != null && !SnapshotHash.isSha256(playerStateHash)) {
            throw new IllegalArgumentException("Invalid playerStateHash");
        }
    }
}
