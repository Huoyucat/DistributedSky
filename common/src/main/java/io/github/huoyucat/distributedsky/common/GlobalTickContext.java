package io.github.huoyucat.distributedsky.common;

import java.util.Objects;

public record GlobalTickContext(
        long shardTick,
        long gameTime,
        long dayTime,
        boolean raining,
        boolean thundering,
        String difficulty,
        String gameRulesHash
) {
    public GlobalTickContext {
        if (shardTick < 0 || gameTime < 0 || dayTime < 0) {
            throw new IllegalArgumentException("Tick context times cannot be negative");
        }
        Objects.requireNonNull(difficulty, "difficulty");
        if (!SnapshotHash.isSha256(gameRulesHash)) {
            throw new IllegalArgumentException("Invalid gameRulesHash");
        }
    }
}
