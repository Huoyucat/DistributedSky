package io.github.huoyucat.distributedsky.common;

import java.util.Objects;
import java.util.UUID;

/**
 * Identifies a visit-player inside a single shard lease. Null is permitted on
 *无人 TickFrames where the shard has no visit player attached. sessionNonce is
 * regenerated per visit/login, ownershipEpoch increments across切岛.
 */
public record PlayerIdentity(
        UUID playerId,
        String playerName,
        UUID sessionNonce,
        long ownershipEpoch
) {
    public PlayerIdentity {
        Objects.requireNonNull(playerId, "playerId");
        if (playerName == null || playerName.isBlank() || playerName.length() > 64) {
            throw new IllegalArgumentException("playerName is blank or too long");
        }
        Objects.requireNonNull(sessionNonce, "sessionNonce");
        if (ownershipEpoch < 0) {
            throw new IllegalArgumentException("ownershipEpoch cannot be negative");
        }
    }

    @Override
    public String toString() {
        return playerName + "/" + playerId + "@ep" + ownershipEpoch;
    }
}