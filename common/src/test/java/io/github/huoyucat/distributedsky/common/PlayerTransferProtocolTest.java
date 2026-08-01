package io.github.huoyucat.distributedsky.common;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PlayerTransferProtocolTest {
    private static final UUID TRANSFER = UUID.randomUUID();
    private static final UUID WORLD = UUID.randomUUID();
    private static final UUID PLAYER = UUID.randomUUID();
    private static final PlayerIdentity IDENTITY = new PlayerIdentity(
            PLAYER, "Player", UUID.randomUUID(), 7L);

    @Test
    void requestAndAckHashesBindOwnershipAndPayload() {
        byte[] payload = "player-state".getBytes(
                java.nio.charset.StandardCharsets.UTF_8);
        PlayerTransferRequest request = new PlayerTransferRequest(
                TRANSFER,
                WORLD,
                "shard_a",
                "worker_a",
                PlayerTransferRequest.Phase.PREPARE_ACQUIRE,
                IDENTITY,
                42L,
                SnapshotHash.sha256("state"),
                SnapshotHash.sha256(payload),
                payload.length,
                0,
                Instant.parse("2026-01-01T00:00:10Z"),
                ProtocolConstants.ABSENT_HASH).withComputedHash();
        assertEquals(
                ProtocolHashes.playerTransferRequestHash(request),
                request.transferHash());

        PlayerTransferAck ack = new PlayerTransferAck(
                TRANSFER,
                PlayerTransferRequest.Phase.PREPARE_ACQUIRE,
                PLAYER,
                7L,
                true,
                42L,
                SnapshotHash.sha256("state"),
                SnapshotHash.sha256(payload),
                payload.length,
                0,
                "prepared",
                Instant.parse("2026-01-01T00:00:01Z"),
                ProtocolConstants.ABSENT_HASH).withComputedHash();
        assertEquals(
                ProtocolHashes.playerTransferAckHash(ack),
                ack.ackHash());
    }

    @Test
    void nonAcquireAndRejectedMessagesCannotSmugglePayloads() {
        assertThrows(IllegalArgumentException.class, () ->
                new PlayerTransferRequest(
                        TRANSFER,
                        WORLD,
                        "shard_a",
                        "worker_a",
                        PlayerTransferRequest.Phase.COMMIT,
                        IDENTITY,
                        0L,
                        SnapshotHash.sha256("state"),
                        SnapshotHash.sha256("payload"),
                        1L,
                        0,
                        Instant.now(),
                        ProtocolConstants.ABSENT_HASH));
        assertThrows(IllegalArgumentException.class, () ->
                new PlayerTransferAck(
                        TRANSFER,
                        PlayerTransferRequest.Phase.PREPARE_ACQUIRE,
                        PLAYER,
                        7L,
                        false,
                        0L,
                        SnapshotHash.sha256("state"),
                        SnapshotHash.sha256("payload"),
                        1L,
                        0,
                        "rejected",
                        Instant.now(),
                        ProtocolConstants.ABSENT_HASH));
    }
}
