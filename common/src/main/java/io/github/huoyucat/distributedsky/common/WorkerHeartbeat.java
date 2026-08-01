package io.github.huoyucat.distributedsky.common;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

public record WorkerHeartbeat(
        String workerId,
        UUID leaseId,
        long fenceEpoch,
        boolean paused,
        Instant sentAt
) {
    public WorkerHeartbeat {
        ShardDefinition.requireId(workerId, "workerId");
        Objects.requireNonNull(sentAt, "sentAt");
        if (fenceEpoch < 0) {
            throw new IllegalArgumentException("Negative fenceEpoch");
        }
    }
}
