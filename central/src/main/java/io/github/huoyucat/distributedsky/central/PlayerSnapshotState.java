package io.github.huoyucat.distributedsky.central;

import io.github.huoyucat.distributedsky.common.ProtocolConstants;
import io.github.huoyucat.distributedsky.common.ProtocolException;
import io.github.huoyucat.distributedsky.common.SnapshotHash;
import io.github.huoyucat.distributedsky.minecraft.CanonicalNbt;

import java.io.IOException;
import java.util.Objects;
import java.util.UUID;

/**
 * Player baseline stored beside a compacted world Snapshot. This prevents
 * deleting acknowledged Delta batches from deleting the latest player state.
 */
public record PlayerSnapshotState(
        int protocolVersion,
        UUID snapshotId,
        UUID playerId,
        long ownershipEpoch,
        long lastAppliedSeq,
        String stateHash,
        String payloadHash,
        long payloadLength,
        byte[] payload
) {
    public PlayerSnapshotState {
        Objects.requireNonNull(snapshotId, "snapshotId");
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(stateHash, "stateHash");
        Objects.requireNonNull(payloadHash, "payloadHash");
        payload = payload.clone();
        if (protocolVersion != ProtocolConstants.PROTOCOL_VERSION
                || ownershipEpoch < 0 || lastAppliedSeq < 0
                || !SnapshotHash.isSha256(stateHash)
                || !SnapshotHash.isSha256(payloadHash)
                || payloadLength != payload.length
                || payloadLength <= 0
                || payloadLength > ProtocolConstants.MAX_WIRE_PAYLOAD_BYTES) {
            throw new IllegalArgumentException(
                    "Invalid player Snapshot metadata");
        }
    }

    public static PlayerSnapshotState create(
            UUID snapshotId,
            UUID playerId,
            long ownershipEpoch,
            long lastAppliedSeq,
            String stateHash,
            byte[] payload) throws ProtocolException {
        try {
            if (!stateHash.equals(CanonicalNbt.stateHash(
                    CanonicalNbt.decodePayload(payload)))) {
                throw new ProtocolException(
                        "Player Snapshot canonical state hash mismatch");
            }
            return new PlayerSnapshotState(
                    ProtocolConstants.PROTOCOL_VERSION,
                    snapshotId,
                    playerId,
                    ownershipEpoch,
                    lastAppliedSeq,
                    stateHash,
                    SnapshotHash.sha256(payload),
                    payload.length,
                    payload);
        } catch (IOException exception) {
            throw new ProtocolException(
                    "Player Snapshot payload is not canonical NBT",
                    exception);
        }
    }

    public void validate(UUID expectedSnapshotId)
            throws ProtocolException {
        if (!snapshotId.equals(expectedSnapshotId)
                || !SnapshotHash.sha256(payload).equals(payloadHash)) {
            throw new ProtocolException(
                    "Player Snapshot identity/payload hash mismatch");
        }
        try {
            if (!stateHash.equals(CanonicalNbt.stateHash(
                    CanonicalNbt.decodePayload(payload)))) {
                throw new ProtocolException(
                        "Player Snapshot canonical state hash mismatch");
            }
        } catch (IOException exception) {
            throw new ProtocolException(
                    "Player Snapshot payload is not canonical NBT",
                    exception);
        }
    }

    public Metadata metadata() {
        return new Metadata(
                protocolVersion,
                snapshotId,
                playerId,
                ownershipEpoch,
                lastAppliedSeq,
                stateHash,
                payloadHash,
                payloadLength);
    }

    @Override
    public byte[] payload() {
        return payload.clone();
    }

    public record Metadata(
            int protocolVersion,
            UUID snapshotId,
            UUID playerId,
            long ownershipEpoch,
            long lastAppliedSeq,
            String stateHash,
            String payloadHash,
            long payloadLength
    ) {
        public PlayerSnapshotState withPayload(byte[] payload) {
            return new PlayerSnapshotState(
                    protocolVersion,
                    snapshotId,
                    playerId,
                    ownershipEpoch,
                    lastAppliedSeq,
                    stateHash,
                    payloadHash,
                    payloadLength,
                    payload);
        }
    }
}
