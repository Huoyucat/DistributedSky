package io.github.huoyucat.distributedsky.central;

import io.github.huoyucat.distributedsky.common.SnapshotHash;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlayerTransferStoreTest {
    private static final UUID PLAYER = UUID.fromString(
            "00000000-0000-0000-0000-000000000001");
    private static final UUID TRANSFER = UUID.fromString(
            "00000000-0000-0000-0000-000000000002");
    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");

    @Test
    void sourceReleaseIsRecoveredUntilTargetCommitExists(@TempDir Path root)
            throws Exception {
        byte[] source = "source-player".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] target = "target-player".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        PlayerTransferStore.start(
                root, TRANSFER, PLAYER, "shard_a", "shard_b",
                4L, 5L, NOW);
        PlayerTransferStore.markSourceReleased(
                root, PLAYER, TRANSFER, "shard_a", 4L, 40L,
                SnapshotHash.sha256("source-state"), source, NOW);

        List<PlayerTransferStore.RecoveredBaseline> released =
                PlayerTransferStore.recover(root);
        assertEquals(1, released.size());
        assertEquals("shard_a", released.getFirst().shardId());
        assertEquals(4L, released.getFirst().ownershipEpoch());

        PlayerTransferStore.markCommitted(
                root, PLAYER, TRANSFER, "shard_b", 5L, 40L,
                SnapshotHash.sha256("target-state"), target, NOW.plusSeconds(1));
        List<PlayerTransferStore.RecoveredBaseline> committed =
                PlayerTransferStore.recover(root);
        assertEquals(1, committed.size());
        assertEquals("shard_b", committed.getFirst().shardId());
        assertEquals(5L, committed.getFirst().ownershipEpoch());
    }

    @Test
    void incompleteIntentWithoutMarkersIsIgnored(@TempDir Path root)
            throws Exception {
        PlayerTransferStore.start(
                root, TRANSFER, PLAYER, "shard_a", "shard_b",
                1L, 2L, NOW);
        assertTrue(PlayerTransferStore.recover(root).isEmpty());
        assertTrue(Files.exists(root.resolve(PLAYER.toString())
                .resolve(TRANSFER.toString()).resolve("intent.json")));
    }
}
