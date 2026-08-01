package io.github.huoyucat.distributedsky.common;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Worker acknowledgement for a two-phase player ownership operation.
 */
public record PlayerTransferAck(
        UUID transferId,
        PlayerTransferRequest.Phase phase,
        UUID playerId,
        long ownershipEpoch,
        boolean accepted,
        long lastAppliedSeq,
        String playerStateHash,
        String playerPayloadHash,
        long playerPayloadLength,
        int playerPayloadIndex,
        String message,
        Instant respondedAt,
        String ackHash
) {
    public PlayerTransferAck {
        Objects.requireNonNull(transferId, "transferId");
        Objects.requireNonNull(phase, "phase");
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(message, "message");
        Objects.requireNonNull(respondedAt, "respondedAt");
        requireHash(playerStateHash, "playerStateHash");
        requireHash(playerPayloadHash, "playerPayloadHash");
        requireHash(ackHash, "ackHash");
        if (ownershipEpoch < 0 || lastAppliedSeq < 0
                || message.length() > 256
                || playerPayloadLength < 0
                || playerPayloadLength
                > ProtocolConstants.MAX_WIRE_PAYLOAD_BYTES) {
            throw new IllegalArgumentException(
                    "Invalid player transfer acknowledgement");
        }
        boolean absent = ProtocolConstants.ABSENT_HASH.equals(
                playerPayloadHash);
        if (absent) {
            if (playerPayloadIndex != -1 || playerPayloadLength != 0) {
                throw new IllegalArgumentException(
                        "Absent transfer ACK payload carries bytes");
            }
        } else if (playerPayloadIndex < 0 || playerPayloadLength == 0) {
            throw new IllegalArgumentException(
                    "Present transfer ACK payload is incomplete");
        }
        if (!accepted && !absent) {
            throw new IllegalArgumentException(
                    "Rejected transfer ACK cannot carry player state");
        }
    }

    public PlayerTransferAck withComputedHash() {
        return new PlayerTransferAck(
                transferId,
                phase,
                playerId,
                ownershipEpoch,
                accepted,
                lastAppliedSeq,
                playerStateHash,
                playerPayloadHash,
                playerPayloadLength,
                playerPayloadIndex,
                message,
                respondedAt,
                ProtocolHashes.playerTransferAckHash(this));
    }

    private static void requireHash(String hash, String field) {
        if (!SnapshotHash.isSha256(hash)) {
            throw new IllegalArgumentException(
                    field + " is not a SHA-256");
        }
    }
}
