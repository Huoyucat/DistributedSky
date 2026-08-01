package io.github.huoyucat.distributedsky.common;

import java.util.Objects;

public record UseItemPayload(
        UseItemOnPayload.Hand hand,
        int sequence,
        float yaw,
        float pitch
) {
    public UseItemPayload {
        Objects.requireNonNull(hand, "hand");
        if (sequence < 0
                || !Float.isFinite(yaw)
                || !Float.isFinite(pitch)) {
            throw new IllegalArgumentException("Invalid use-item payload");
        }
    }
}
