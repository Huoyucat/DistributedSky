package io.github.huoyucat.distributedsky.common;

import java.util.Objects;

/**
 * Reference to a single authoritative input slice routed by Central to a
 * Worker. The actual payload bytes travel in the(enclosing WireFrame payloads
 * list at payloadIndex (or as inline text for MOVE no-op where payloadIndex
 * == -1). seq is assigned contiguous by Central inside one shard lease across
 * visit switches. inputHash is SHA-256 over (playerId|type|clientSequence|
 * payloadHash) for idempotency dedup. Allowed absent on无人 TickFrames where
 * the shard has no visit player attached.
 */
public record PlayerInput(
        long seq,
        long clientSequence,
        String inputHash,
        PlayerInputType type,
        String payloadHash,
        long payloadLength,
        int payloadIndex
) {
    public PlayerInput {
        if (seq < 0) {
            throw new IllegalArgumentException("seq cannot be negative");
        }
        if (clientSequence < 0) {
            throw new IllegalArgumentException("clientSequence cannot be negative");
        }
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(inputHash, "inputHash");
        if (!SnapshotHash.isSha256(inputHash)) {
            throw new IllegalArgumentException("inputHash is not a SHA-256");
        }
        if (payloadHash == null) {
            payloadHash = ProtocolConstants.ABSENT_HASH;
        }
        if (!SnapshotHash.isSha256(payloadHash)) {
            throw new IllegalArgumentException("payloadHash is not a SHA-256");
        }
        if (payloadLength < 0 || payloadLength > ProtocolConstants.MAX_WIRE_PAYLOAD_BYTES) {
            throw new IllegalArgumentException("Invalid payloadLength: " + payloadLength);
        }
        if (ProtocolConstants.ABSENT_HASH.equals(payloadHash)) {
            if (payloadIndex != -1 || payloadLength != 0) {
                throw new IllegalArgumentException("Absent input payload carries an index");
            }
        } else if (payloadIndex < 0) {
            throw new IllegalArgumentException("Present input payload requires an index");
        }
    }

    public enum PlayerInputType {
        MOVE,
        PLAYER_CONTROLS,
        ABILITIES,
        SET_CARRIED_ITEM,
        PLAYER_ACTION,
        USE_ITEM_ON,
        USE_ITEM,
        ATTACK_ENTITY,
        INTERACT_ENTITY,
        SET_CREATIVE_SLOT,
        CONTAINER_CLICK,
        CONTAINER_CLOSE
    }

    public PlayerInput withComputedHash(PlayerIdentity identity) {
        return new PlayerInput(
                seq,
                clientSequence,
                ProtocolHashes.playerInputHash(identity, this),
                type,
                payloadHash,
                payloadLength,
                payloadIndex);
    }
}
