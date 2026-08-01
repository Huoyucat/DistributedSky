package io.github.huoyucat.distributedsky.common;

import java.util.Objects;

public record UseItemOnPayload(
        Hand hand,
        int blockX,
        int blockY,
        int blockZ,
        PlayerActionPayload.Face face,
        double hitX,
        double hitY,
        double hitZ,
        boolean inside,
        boolean worldBorderHit,
        int sequence
) {
    public UseItemOnPayload {
        Objects.requireNonNull(hand, "hand");
        Objects.requireNonNull(face, "face");
        if (!Double.isFinite(hitX)
                || !Double.isFinite(hitY)
                || !Double.isFinite(hitZ)) {
            throw new IllegalArgumentException("Block hit contains a non-finite value");
        }
        if (sequence < 0) {
            throw new IllegalArgumentException("Use-item sequence cannot be negative");
        }
    }

    public enum Hand {
        MAIN_HAND,
        OFF_HAND
    }
}
