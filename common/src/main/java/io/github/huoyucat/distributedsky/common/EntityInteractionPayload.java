package io.github.huoyucat.distributedsky.common;

import java.util.Objects;
import java.util.UUID;

/**
 * Uses a stable entity UUID; Worker-local and Central-local numeric entity IDs
 * are never protocol identities.
 */
public record EntityInteractionPayload(
        UUID entityId,
        Action action,
        UseItemOnPayload.Hand hand,
        double locationX,
        double locationY,
        double locationZ,
        boolean secondaryAction
) {
    public EntityInteractionPayload {
        Objects.requireNonNull(entityId, "entityId");
        Objects.requireNonNull(action, "action");
        Objects.requireNonNull(hand, "hand");
        if (!Double.isFinite(locationX)
                || !Double.isFinite(locationY)
                || !Double.isFinite(locationZ)) {
            throw new IllegalArgumentException(
                    "Entity interaction contains a non-finite location");
        }
    }

    public enum Action {
        ATTACK,
        INTERACT,
        INTERACT_AT
    }
}
