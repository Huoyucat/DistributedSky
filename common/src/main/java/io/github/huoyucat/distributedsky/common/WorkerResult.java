package io.github.huoyucat.distributedsky.common;

import java.time.Instant;
import java.util.Objects;

public record WorkerResult(
        int completedTicks,
        Instant workerStartedAt,
        Instant workerCompletedAt,
        String workerVersion,
        boolean success
) {
    public WorkerResult {
        Objects.requireNonNull(workerStartedAt, "workerStartedAt");
        Objects.requireNonNull(workerCompletedAt, "workerCompletedAt");
        Objects.requireNonNull(workerVersion, "workerVersion");
    }
}
