package io.github.huoyucat.distributedsky.central;

import io.github.huoyucat.distributedsky.common.BlockCoordinate;
import io.github.huoyucat.distributedsky.common.BootstrapFile;
import io.github.huoyucat.distributedsky.common.ChunkCoordinate;
import io.github.huoyucat.distributedsky.common.ComponentDelta;
import io.github.huoyucat.distributedsky.common.ComponentKey;
import io.github.huoyucat.distributedsky.common.ComponentKind;
import io.github.huoyucat.distributedsky.common.ProtocolConstants;
import io.github.huoyucat.distributedsky.common.ProtocolException;
import io.github.huoyucat.distributedsky.common.ProtocolHashes;
import io.github.huoyucat.distributedsky.common.PlayerStateDelta;
import io.github.huoyucat.distributedsky.common.ShardDefinition;
import io.github.huoyucat.distributedsky.common.SnapshotComponent;
import io.github.huoyucat.distributedsky.common.SnapshotHash;
import io.github.huoyucat.distributedsky.common.SnapshotManifestV2;
import io.github.huoyucat.distributedsky.common.TickFrameResult;
import io.github.huoyucat.distributedsky.common.TickRange;
import io.github.huoyucat.distributedsky.minecraft.CanonicalNbt;
import net.minecraft.nbt.CompoundTag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;

class JournalReplayTest {
    private static final UUID WORLD =
            UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID SNAPSHOT =
            UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final UUID LEASE =
            UUID.fromString("00000000-0000-0000-0000-000000000003");
    private static final String SHARD = "shard_a";
    private static final String WORKER = "worker_a";
    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
    private static final String GENESIS =
            ProtocolHashes.genesisFrameHash(WORLD, SHARD);

    @TempDir
    Path temporary;

    @Test
    void emptyJournalReturnsSnapshotOwnedState() throws Exception {
        SnapshotBundle snapshot = snapshot();
        DeltaJournalStore store = new DeltaJournalStore(temporary);
        JournalHead head = store.initialize(JournalHead.genesis(
                WORLD, SHARD, SNAPSHOT, 1L, 0L, NOW));

        JournalReplay.ReplayResult replay =
                JournalReplay.replay(snapshot, head, store.loadChain(head));

        assertEquals(1L, replay.stateRevision());
        assertEquals(0L, replay.committedTick());
        assertEquals(GENESIS, replay.headFrameHash());
        assertEquals(3, replay.components().size());
    }

    @Test
    void replaysVerifiedFrameToDurableHead() throws Exception {
        SnapshotBundle snapshot = snapshot();
        DeltaJournalStore store = new DeltaJournalStore(temporary);
        JournalHead genesis = store.initialize(JournalHead.genesis(
                WORLD, SHARD, SNAPSHOT, 1L, 0L, NOW));
        TickFrameResult frame = frame(GENESIS, false);
        JournalBatchEncoder.EncodedBatch encoded = JournalBatchEncoder.encode(
                genesis,
                List.of(new JournalBatchEncoder.AcceptedFrame(frame, List.of())),
                UUID.fromString("00000000-0000-0000-0000-000000000010"),
                NOW);
        JournalHead head = store.publish(
                genesis, encoded.manifest(), encoded.files(), NOW);

        JournalReplay.ReplayResult replay =
                JournalReplay.replay(snapshot, head, store.loadChain(head));

        assertEquals(2L, replay.stateRevision());
        assertEquals(1L, replay.committedTick());
        assertEquals(frame.frameHash(), replay.headFrameHash());
        assertEquals(1, replay.framesSinceSnapshot());
    }

    @Test
    void rejectsInternallyInvalidFrameHashEvenWhenFilesAreConsistent() throws Exception {
        SnapshotBundle snapshot = snapshot();
        DeltaJournalStore store = new DeltaJournalStore(temporary);
        JournalHead genesis = store.initialize(JournalHead.genesis(
                WORLD, SHARD, SNAPSHOT, 1L, 0L, NOW));
        TickFrameResult invalid = frame(GENESIS, true);
        JournalBatchEncoder.EncodedBatch encoded = JournalBatchEncoder.encode(
                genesis,
                List.of(new JournalBatchEncoder.AcceptedFrame(invalid, List.of())),
                UUID.fromString("00000000-0000-0000-0000-000000000011"),
                NOW);
        JournalHead head = store.publish(
                genesis, encoded.manifest(), encoded.files(), NOW);

        assertThrows(ProtocolException.class,
                () -> JournalReplay.replay(snapshot, head, store.loadChain(head)));
    }

    @Test
    void recoversCanonicalPlayerPayloadAndInputHead() throws Exception {
        SnapshotBundle snapshot = snapshot();
        DeltaJournalStore store = new DeltaJournalStore(temporary);
        JournalHead genesis = store.initialize(JournalHead.genesis(
                WORLD, SHARD, SNAPSHOT, 1L, 0L, NOW));
        CompoundTag playerNbt = new CompoundTag();
        playerNbt.putString("playerId",
                "00000000-0000-0000-0000-000000000070");
        byte[] playerPayload = CanonicalNbt.encodePayload(playerNbt);
        String playerStateHash = CanonicalNbt.stateHash(playerNbt);
        UUID playerId = UUID.fromString(
                "00000000-0000-0000-0000-000000000070");
        PlayerStateDelta player = new PlayerStateDelta(
                playerId,
                4L,
                9L,
                new long[]{9L},
                new long[0],
                ProtocolConstants.ABSENT_HASH,
                playerStateHash,
                ProtocolConstants.ABSENT_HASH,
                SnapshotHash.sha256(playerPayload),
                0);
        TickFrameResult frame = frame(GENESIS, false, player);
        JournalBatchEncoder.EncodedBatch encoded = JournalBatchEncoder.encode(
                genesis,
                List.of(new JournalBatchEncoder.AcceptedFrame(
                        frame, List.of(playerPayload))),
                UUID.fromString("00000000-0000-0000-0000-000000000012"),
                NOW);
        JournalHead head = store.publish(
                genesis, encoded.manifest(), encoded.files(), NOW);

        JournalReplay.ReplayResult replay =
                JournalReplay.replay(snapshot, head, store.loadChain(head));

        assertEquals(playerId, replay.playerState().playerId());
        assertEquals(4L, replay.playerState().ownershipEpoch());
        assertEquals(9L, replay.playerState().lastAppliedSeq());
        assertEquals(playerStateHash, replay.playerState().stateHash());
        assertArrayEquals(playerPayload, replay.playerState().payload());
    }

    @Test
    void recoversUnchangedFirstFrameOwnershipBaseline() throws Exception {
        SnapshotBundle snapshot = snapshot();
        DeltaJournalStore store = new DeltaJournalStore(temporary);
        JournalHead genesis = store.initialize(JournalHead.genesis(
                WORLD, SHARD, SNAPSHOT, 1L, 0L, NOW));
        UUID playerId = UUID.fromString(
                "00000000-0000-0000-0000-000000000071");
        CompoundTag playerNbt = new CompoundTag();
        playerNbt.putString("playerId", playerId.toString());
        byte[] playerPayload = CanonicalNbt.encodePayload(playerNbt);
        String playerStateHash = CanonicalNbt.stateHash(playerNbt);
        String playerPayloadHash = SnapshotHash.sha256(playerPayload);
        PlayerStateDelta player = new PlayerStateDelta(
                playerId,
                5L,
                0L,
                new long[0],
                new long[0],
                playerStateHash,
                playerStateHash,
                playerPayloadHash,
                playerPayloadHash,
                0);
        TickFrameResult frame = frame(GENESIS, false, player);
        JournalBatchEncoder.EncodedBatch encoded = JournalBatchEncoder.encode(
                genesis,
                List.of(new JournalBatchEncoder.AcceptedFrame(
                        frame, List.of(playerPayload))),
                UUID.fromString("00000000-0000-0000-0000-000000000013"),
                NOW);
        JournalHead head = store.publish(
                genesis, encoded.manifest(), encoded.files(), NOW);

        JournalReplay.ReplayResult replay =
                JournalReplay.replay(snapshot, head, store.loadChain(head));

        assertEquals(playerId, replay.playerState().playerId());
        assertEquals(5L, replay.playerState().ownershipEpoch());
        assertEquals(playerStateHash, replay.playerState().stateHash());
        assertArrayEquals(playerPayload, replay.playerState().payload());
    }

    private static SnapshotBundle snapshot() throws Exception {
        ShardDefinition shard = new ShardDefinition(
                WORLD, SHARD, ProtocolConstants.DIMENSION,
                new BlockCoordinate(0, 64, 0),
                new ChunkCoordinate(0, 0),
                WORKER,
                ProtocolConstants.HALO_RADIUS);
        List<SnapshotComponent> components = new ArrayList<>();
        for (int x = -2; x <= 2; x++) {
            for (int z = -2; z <= 2; z++) {
                for (ComponentKind kind : ComponentKind.values()) {
                    components.add(new SnapshotComponent(
                            new ComponentKey(kind, new ChunkCoordinate(x, z)),
                            ProtocolConstants.ABSENT_HASH,
                            ProtocolConstants.ABSENT_HASH,
                            0L,
                            -1,
                            true));
                }
            }
        }
        components.sort(Comparator.naturalOrder());
        byte[] level = "level".getBytes(StandardCharsets.UTF_8);
        byte[] settings = "settings".getBytes(StandardCharsets.UTF_8);
        List<byte[]> payloads = List.of(level, settings);
        List<BootstrapFile> bootstrap = List.of(
                new BootstrapFile(
                        ProtocolConstants.WORLD_GEN_SETTINGS,
                        SnapshotHash.sha256(settings), settings.length, 1),
                new BootstrapFile(
                        "level.dat", SnapshotHash.sha256(level), level.length, 0))
                .stream().sorted().toList();
        String haloHash = ProtocolHashes.componentSetHash(
                components.stream()
                        .filter(component -> !shard.owns(
                                component.key().chunk().x(),
                                component.key().chunk().z()))
                        .toList());
        SnapshotManifestV2 manifest = new SnapshotManifestV2(
                ProtocolConstants.PROTOCOL_VERSION,
                SNAPSHOT,
                1L,
                shard,
                1L,
                0L,
                GENESIS,
                haloHash,
                SnapshotHash.sha256("build"),
                SnapshotHash.sha256("datapack"),
                NOW,
                components,
                bootstrap);
        return new SnapshotBundle(manifest, payloads);
    }

    private static TickFrameResult frame(String previousHash, boolean invalidHash) {
        return frame(previousHash, invalidHash, null);
    }

    private static TickFrameResult frame(
            String previousHash,
            boolean invalidHash,
            PlayerStateDelta player) {
        List<ComponentDelta> components = java.util.Arrays.stream(ComponentKind.values())
                .map(kind -> new ComponentDelta(
                        new ComponentKey(kind, new ChunkCoordinate(0, 0)),
                        ProtocolConstants.ABSENT_HASH,
                        ProtocolConstants.ABSENT_HASH,
                        ProtocolConstants.ABSENT_HASH,
                        0L,
                        -1,
                        false))
                .sorted()
                .toList();
        TickFrameResult unsigned = new TickFrameResult(
                UUID.fromString("00000000-0000-0000-0000-000000000020"),
                UUID.fromString("00000000-0000-0000-0000-000000000021"),
                WORLD,
                SHARD,
                WORKER,
                LEASE,
                1L,
                1L,
                new TickRange(0L, 1L),
                previousHash,
                SnapshotHash.sha256("request"),
                SnapshotHash.sha256("halo"),
                SnapshotHash.sha256("halo"),
                components,
                player,
                null,
                ProtocolConstants.ABSENT_HASH,
                ProtocolConstants.VERSION,
                NOW,
                true);
        TickFrameResult valid = unsigned.withComputedHash();
        if (!invalidHash) {
            return valid;
        }
        return new TickFrameResult(
                valid.frameId(), valid.requestId(), valid.worldId(), valid.shardId(),
                valid.workerId(), valid.leaseId(), valid.fenceEpoch(), valid.baseRevision(),
                valid.tickRange(), valid.previousFrameHash(), valid.requestHash(),
                valid.haloBeforeHash(), valid.haloAfterHash(), valid.components(),
                player, null, SnapshotHash.sha256("forged"),
                valid.workerVersion(), valid.completedAt(), valid.success());
    }
}
