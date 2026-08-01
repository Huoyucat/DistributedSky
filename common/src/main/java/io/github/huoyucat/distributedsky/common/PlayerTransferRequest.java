package io.github.huoyucat.distributedsky.common;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * One phase of the ownership protocol. Player payloads are canonical NBT and
 * are optional only when acquiring a brand-new player.
 */
public record PlayerTransferRequest(
        UUID transferId,
        UUID worldId,
        String shardId,
        String workerId,
        Phase phase,
        PlayerIdentity player,
        long lastAppliedSeq,
        String playerStateHash,
        String playerPayloadHash,
        long playerPayloadLength,
        int playerPayloadIndex,
        Instant deadline,
        String transferHash
) {
    public PlayerTransferRequest {
        Objects.requireNonNull(transferId, "transferId");
        Objects.requireNonNull(worldId, "worldId");
        ShardDefinition.requireId(shardId, "shardId");
        ShardDefinition.requireId(workerId, "workerId");
        Objects.requireNonNull(phase, "phase");
        Objects.requireNonNull(player, "player");
        Objects.requireNonNull(deadline, "deadline");
        requireHash(playerStateHash, "playerStateHash");
        requireHash(playerPayloadHash, "playerPayloadHash");
        requireHash(transferHash, "transferHash");
        if (lastAppliedSeq < 0
                || playerPayloadLength < 0
                || playerPayloadLength
                > ProtocolConstants.MAX_WIRE_PAYLOAD_BYTES) {
            throw new IllegalArgumentException(
                    "Invalid player transfer counters");
        }
        boolean absent = ProtocolConstants.ABSENT_HASH.equals(
                playerPayloadHash);
        if (absent != ProtocolConstants.ABSENT_HASH.equals(
                playerStateHash)) {
            throw new IllegalArgumentException(
                    "Player state/payload absence differs");
        }
        if (absent) {
            if (playerPayloadIndex != -1 || playerPayloadLength != 0) {
                throw new IllegalArgumentException(
                        "Absent player transfer payload carries bytes");
            }
        } else if (playerPayloadIndex < 0 || playerPayloadLength == 0) {
            throw new IllegalArgumentException(
                    "Present player transfer payload is incomplete");
        }
        if (phase != Phase.PREPARE_ACQUIRE && !absent) {
            throw new IllegalArgumentException(
                    "Only PREPARE_ACQUIRE can carry player state");
        }
    }

    public PlayerTransferRequest withComputedHash() {
        return new PlayerTransferRequest(
                transferId,
                worldId,
                shardId,
                workerId,
                phase,
                player,
                lastAppliedSeq,
                playerStateHash,
                playerPayloadHash,
                playerPayloadLength,
                playerPayloadIndex,
                deadline,
                ProtocolHashes.playerTransferRequestHash(this));
    }

    public enum Phase {
        PREPARE_ACQUIRE,
        PREPARE_RELEASE,
        COMMIT,
        ABORT
    }

    private static void requireHash(String hash, String field) {
        if (!SnapshotHash.isSha256(hash)) {
            throw new IllegalArgumentException(
                    field + " is not a SHA-256");
        }
    }
}
