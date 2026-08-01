package io.github.huoyucat.distributedsky.common;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProtocolV2Test {
    private static final UUID WORLD =
            UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID LEASE =
            UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final String RULES = SnapshotHash.sha256("rules");

    @TempDir
    Path temporaryDirectory;

    @Test
    void enforcesSingleChunkTopologyAndWorkerBinding() throws Exception {
        ShardDefinition first = shard("shard-a", "worker-a", 0, 0);
        ShardDefinition separated = shard("shard-b", "worker-b", 5, 0);
        assertDoesNotThrow(() -> ShardTopology.validate(List.of(first, separated)));
        assertFalse(first.haloOverlaps(separated));

        ShardDefinition overlapping = shard("shard-c", "worker-c", 4, 0);
        assertThrows(ProtocolException.class,
                () -> ShardTopology.validate(List.of(first, overlapping)));
        assertThrows(ProtocolException.class,
                () -> ShardTopology.validate(List.of(
                        first, shard("shard-b", "worker-a", 5, 0))));
    }

    @Test
    void snapshotRoundTripsAndValidatesEveryPayload() throws Exception {
        SnapshotBundle fixture = snapshot(shard("shard-a", "worker-a", 0, 0));
        SnapshotV2Validator.validatePayloads(fixture.manifest(), fixture.payloads());
        Path path = temporaryDirectory.resolve("snapshot.json");
        JsonCodec.write(path, fixture.manifest());
        SnapshotManifestV2 decoded = JsonCodec.readStrict(
                path,
                SnapshotManifestV2.class,
                java.util.Set.of(
                        "protocolVersion", "snapshotId", "snapshotGeneration", "shard",
                        "stateRevision", "committedTick", "headFrameHash", "haloHash",
                        "buildFingerprint", "datapackFingerprint", "createdAt",
                        "components", "bootstrapFiles"));
        assertEquals(fixture.manifest(), decoded);

        List<byte[]> corrupted = new ArrayList<>(fixture.payloads());
        corrupted.set(0, "corrupt".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertThrows(ProtocolException.class,
                () -> SnapshotV2Validator.validatePayloads(decoded, corrupted));
    }

    @Test
    void acceptsOneContiguousHashChainedSingleTickFrame() throws Exception {
        Fixture fixture = frameFixture();
        FrameValidator.ValidatedFrame validated = FrameValidator.validate(
                fixture.state(), fixture.lease(), fixture.request(), fixture.result(),
                List.of(), fixture.currentHashes(), Instant.parse("2026-07-30T00:00:05Z"));
        assertEquals(0, validated.payloadBytes());
        assertEquals(fixture.currentHashes(), validated.nextHashes());
    }

    @Test
    void rejectsExpiredStaleOutOfOrderAndHaloMutatingFrames() throws Exception {
        Fixture fixture = frameFixture();
        assertThrows(ProtocolException.class, () -> FrameValidator.validate(
                fixture.state(), fixture.lease(), fixture.request(), fixture.result(),
                List.of(), fixture.currentHashes(), fixture.lease().expiresAt()));

        TickFrameRequest staleUnsigned = new TickFrameRequest(
                fixture.request().requestId(),
                WORLD,
                "shard-a",
                "worker-a",
                LEASE,
                1,
                2,
                fixture.request().tickRange(),
                fixture.request().previousFrameHash(),
                fixture.request().haloHash(),
                fixture.request().tickContexts(),
                null,
                List.of(),
                0L,
                "0".repeat(64));
        TickFrameRequest stale = staleUnsigned.withComputedHash();
        TickFrameResult staleResult = resultFor(stale, stale.haloHash());
        assertThrows(ProtocolException.class, () -> FrameValidator.validate(
                fixture.state(), fixture.lease(), stale, staleResult,
                List.of(), fixture.currentHashes(), Instant.parse("2026-07-30T00:00:05Z")));

        TickFrameResult haloMutation = resultFor(
                fixture.request(), SnapshotHash.sha256("mutated-halo"));
        assertThrows(ProtocolException.class, () -> FrameValidator.validate(
                fixture.state(), fixture.lease(), fixture.request(), haloMutation,
                List.of(), fixture.currentHashes(), Instant.parse("2026-07-30T00:00:05Z")));
    }

    @Test
    void rejectsPayloadTamperingAndWrongBeforeHash() throws Exception {
        Fixture fixture = frameFixture();
        ComponentKey chunk = new ComponentKey(
                ComponentKind.CHUNK, new ChunkCoordinate(0, 0));
        byte[] payload = "new chunk nbt".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        List<ComponentDelta> deltas = new ArrayList<>();
        for (ComponentKind kind : ComponentKind.values()) {
            ComponentKey key = new ComponentKey(kind, new ChunkCoordinate(0, 0));
            if (kind == ComponentKind.CHUNK) {
                deltas.add(new ComponentDelta(
                        chunk,
                        ProtocolConstants.ABSENT_HASH,
                        SnapshotHash.sha256("new state"),
                        SnapshotHash.sha256(payload),
                        payload.length,
                        0,
                        false));
            } else {
                deltas.add(unchanged(key));
            }
        }
        deltas.sort(ComponentDelta::compareTo);
        TickFrameResult unsigned = unsignedResult(
                fixture.request(), fixture.request().haloHash(), deltas);
        TickFrameResult changed = unsigned.withComputedHash();
        assertThrows(ProtocolException.class, () -> FrameValidator.validate(
                fixture.state(), fixture.lease(), fixture.request(), changed,
                List.of("tampered".getBytes(java.nio.charset.StandardCharsets.UTF_8)),
                fixture.currentHashes(), Instant.parse("2026-07-30T00:00:05Z")));

        Map<ComponentKey, String> wrongCurrent = new java.util.HashMap<>(
                fixture.currentHashes());
        wrongCurrent.put(chunk, SnapshotHash.sha256("other"));
        assertThrows(ProtocolException.class, () -> FrameValidator.validate(
                fixture.state(), fixture.lease(), fixture.request(), changed,
                List.of(payload), wrongCurrent, Instant.parse("2026-07-30T00:00:05Z")));
    }

    @Test
    void leaseStartGuardStopsNewWorkBeforeExpiry() {
        LeaseGrant lease = lease();
        assertTrue(lease.mayStartFrameAt(Instant.parse("2026-07-30T00:00:19Z")));
        assertFalse(lease.mayStartFrameAt(Instant.parse("2026-07-30T00:00:21Z")));
    }

    @Test
    void rejectsWrongWorkerBrokenChainReplayAndFence() throws Exception {
        Fixture fixture = frameFixture();
        TickFrameRequest wrongWorkerUnsigned = new TickFrameRequest(
                fixture.request().requestId(),
                fixture.request().worldId(),
                fixture.request().shardId(),
                "worker-b",
                fixture.request().leaseId(),
                fixture.request().fenceEpoch(),
                fixture.request().baseRevision(),
                fixture.request().tickRange(),
                fixture.request().previousFrameHash(),
                fixture.request().haloHash(),
                fixture.request().tickContexts(),
                null,
                List.of(),
                0L,
                "0".repeat(64));
        TickFrameRequest wrongWorker = wrongWorkerUnsigned.withComputedHash();
        assertThrows(ProtocolException.class, () -> FrameValidator.validate(
                fixture.state(), fixture.lease(), wrongWorker,
                resultFor(wrongWorker, wrongWorker.haloHash()),
                List.of(), fixture.currentHashes(),
                Instant.parse("2026-07-30T00:00:05Z")));

        TickFrameRequest brokenUnsigned = new TickFrameRequest(
                fixture.request().requestId(),
                fixture.request().worldId(),
                fixture.request().shardId(),
                fixture.request().workerId(),
                fixture.request().leaseId(),
                fixture.request().fenceEpoch(),
                fixture.request().baseRevision(),
                fixture.request().tickRange(),
                SnapshotHash.sha256("not-the-committed-head"),
                fixture.request().haloHash(),
                fixture.request().tickContexts(),
                null,
                List.of(),
                0L,
                "0".repeat(64));
        TickFrameRequest broken = brokenUnsigned.withComputedHash();
        assertThrows(ProtocolException.class, () -> FrameValidator.validate(
                fixture.state(), fixture.lease(), broken,
                resultFor(broken, broken.haloHash()),
                List.of(), fixture.currentHashes(),
                Instant.parse("2026-07-30T00:00:05Z")));

        ShardStateRecord committed = fixture.state().committed(fixture.result());
        assertThrows(ProtocolException.class, () -> FrameValidator.validate(
                committed, fixture.lease(), fixture.request(), fixture.result(),
                List.of(), fixture.currentHashes(),
                Instant.parse("2026-07-30T00:00:05Z")));

        LeaseGrant wrongFence = new LeaseGrant(
                fixture.lease().leaseId(),
                fixture.lease().worldId(),
                fixture.lease().shardId(),
                fixture.lease().workerId(),
                fixture.lease().fenceEpoch() + 1,
                fixture.lease().baseRevision(),
                fixture.lease().baseTick(),
                fixture.lease().baseFrameHash(),
                fixture.lease().issuedAt(),
                fixture.lease().expiresAt(),
                fixture.lease().frameTicks());
        assertThrows(ProtocolException.class, () -> FrameValidator.validate(
                fixture.state(), wrongFence, fixture.request(), fixture.result(),
                List.of(), fixture.currentHashes(),
                Instant.parse("2026-07-30T00:00:05Z")));
    }

    @Test
    void snapshotCompactionKeepsRevisionWhileFramesAdvanceIt() {
        Fixture fixture = frameFixture();
        ShardStateRecord committed = fixture.state().committed(fixture.result());
        assertEquals(fixture.state().stateRevision() + 1, committed.stateRevision());
        SnapshotBundle compacted = snapshot(committed.shard());
        SnapshotManifestV2 manifest = new SnapshotManifestV2(
                compacted.manifest().protocolVersion(),
                compacted.manifest().snapshotId(),
                committed.snapshotGeneration() + 1,
                committed.shard(),
                committed.stateRevision(),
                committed.committedTick(),
                committed.headFrameHash(),
                compacted.manifest().haloHash(),
                compacted.manifest().buildFingerprint(),
                compacted.manifest().datapackFingerprint(),
                compacted.manifest().createdAt(),
                compacted.manifest().components(),
                compacted.manifest().bootstrapFiles());
        ShardStateRecord snapshotted = committed.snapshotted(manifest);
        assertEquals(committed.stateRevision(), snapshotted.stateRevision());
        assertEquals(0, snapshotted.framesSinceSnapshot());
        assertEquals(0, snapshotted.deltaBytesSinceSnapshot());
    }

    @Test
    void failedShardRecoveryKeepsDurableHeadAndAdvancesFence() {
        ShardStateRecord running = frameFixture().state();
        ShardStateRecord failed = running.fail(
                new ProtocolException(
                        "Worker attempted to mutate the read-only halo"));
        ShardStateRecord recovered = failed.recoverFromFailure();

        assertEquals(ShardLifecycleState.FROZEN, recovered.state());
        assertEquals(failed.stateRevision(), recovered.stateRevision());
        assertEquals(failed.committedTick(), recovered.committedTick());
        assertEquals(failed.headFrameHash(), recovered.headFrameHash());
        assertEquals(failed.fenceEpoch() + 1, recovered.fenceEpoch());
        assertEquals(null, recovered.activeLeaseId());
        assertEquals(null, recovered.lastError());
        assertThrows(IllegalStateException.class,
                recovered::recoverFromFailure);
    }

    private static Fixture frameFixture() {
        ShardDefinition shard = shard("shard-a", "worker-a", 0, 0);
        SnapshotBundle bundle = snapshot(shard);
        ShardStateRecord frozen = ShardStateRecord.registered(shard).frozenAndFenced();
        LeaseGrant lease = lease();
        ShardStateRecord state = frozen.leased(lease, bundle.manifest());
        TickFrameRequest request = request(state);
        TickFrameResult result = resultFor(request, request.haloHash());
        Map<ComponentKey, String> hashes = new java.util.HashMap<>();
        for (ComponentKind kind : ComponentKind.values()) {
            hashes.put(new ComponentKey(kind, shard.ownedChunk()),
                    ProtocolConstants.ABSENT_HASH);
        }
        return new Fixture(state, lease, request, result, Map.copyOf(hashes));
    }

    private static TickFrameRequest request(ShardStateRecord state) {
        List<GlobalTickContext> contexts = new ArrayList<>();
        for (int tick = 0; tick < ProtocolConstants.FRAME_TICKS; tick++) {
            contexts.add(new GlobalTickContext(
                    tick, 1000 + tick, 6000 + tick,
                    false, false, "normal", RULES));
        }
        TickFrameRequest unsigned = new TickFrameRequest(
                UUID.fromString("33333333-3333-3333-3333-333333333333"),
                WORLD,
                "shard-a",
                "worker-a",
                LEASE,
                1,
                1,
                new TickRange(0, ProtocolConstants.FRAME_TICKS),
                state.headFrameHash(),
                snapshot(state.shard()).manifest().haloHash(),
                contexts,
                null,
                List.of(),
                0L,
                "0".repeat(64));
        return unsigned.withComputedHash();
    }

    private static TickFrameResult resultFor(
            TickFrameRequest request, String haloAfterHash) {
        List<ComponentDelta> deltas = java.util.Arrays.stream(ComponentKind.values())
                .map(kind -> unchanged(new ComponentKey(
                        kind, new ChunkCoordinate(0, 0))))
                .sorted()
                .toList();
        return unsignedResult(request, haloAfterHash, deltas).withComputedHash();
    }

    private static TickFrameResult unsignedResult(
            TickFrameRequest request,
            String haloAfterHash,
            List<ComponentDelta> deltas
    ) {
        return new TickFrameResult(
                UUID.fromString("44444444-4444-4444-4444-444444444444"),
                request.requestId(),
                request.worldId(),
                request.shardId(),
                request.workerId(),
                request.leaseId(),
                request.fenceEpoch(),
                request.baseRevision(),
                request.tickRange(),
                request.previousFrameHash(),
                request.requestHash(),
                request.haloHash(),
                haloAfterHash,
                deltas,
                null,
                null,
                "0".repeat(64),
                ProtocolConstants.VERSION,
                Instant.parse("2026-07-30T00:00:06Z"),
                true);
    }

    private static ComponentDelta unchanged(ComponentKey key) {
        return new ComponentDelta(
                key,
                ProtocolConstants.ABSENT_HASH,
                ProtocolConstants.ABSENT_HASH,
                ProtocolConstants.ABSENT_HASH,
                0,
                -1,
                false);
    }

    private static LeaseGrant lease() {
        return new LeaseGrant(
                LEASE,
                WORLD,
                "shard-a",
                "worker-a",
                1,
                1,
                0,
                ProtocolHashes.genesisFrameHash(WORLD, "shard-a"),
                Instant.parse("2026-07-30T00:00:00Z"),
                Instant.parse("2026-07-30T00:00:30Z"),
                ProtocolConstants.FRAME_TICKS);
    }

    private static ShardDefinition shard(
            String shardId, String workerId, int chunkX, int chunkZ) {
        return new ShardDefinition(
                WORLD,
                shardId,
                ProtocolConstants.DIMENSION,
                new BlockCoordinate(chunkX * 16 + 1, 80, chunkZ * 16 + 1),
                new ChunkCoordinate(chunkX, chunkZ),
                workerId,
                ProtocolConstants.HALO_RADIUS);
    }

    private static SnapshotBundle snapshot(ShardDefinition shard) {
        List<SnapshotComponent> components = new ArrayList<>();
        for (int x = shard.ownedChunk().x() - shard.haloRadius();
             x <= shard.ownedChunk().x() + shard.haloRadius(); x++) {
            for (int z = shard.ownedChunk().z() - shard.haloRadius();
                 z <= shard.ownedChunk().z() + shard.haloRadius(); z++) {
                for (ComponentKind kind : ComponentKind.values()) {
                    components.add(new SnapshotComponent(
                            new ComponentKey(kind, new ChunkCoordinate(x, z)),
                            ProtocolConstants.ABSENT_HASH,
                            ProtocolConstants.ABSENT_HASH,
                            0,
                            -1,
                            true));
                }
            }
        }
        components.sort(SnapshotComponent::compareTo);
        String haloHash = ProtocolHashes.componentSetHash(
                components.stream()
                        .filter(component -> !shard.owns(
                                component.key().chunk().x(),
                                component.key().chunk().z()))
                        .toList());
        byte[] level = "level".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] worldGen = "world-gen".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        SnapshotManifestV2 manifest = new SnapshotManifestV2(
                ProtocolConstants.PROTOCOL_VERSION,
                UUID.fromString("55555555-5555-5555-5555-555555555555"),
                1,
                shard,
                1,
                0,
                ProtocolHashes.genesisFrameHash(WORLD, shard.shardId()),
                haloHash,
                BuildFingerprint.current(),
                SnapshotHash.sha256("empty-datapacks"),
                Instant.parse("2026-07-30T00:00:00Z"),
                components,
                List.of(
                        new BootstrapFile(
                                ProtocolConstants.WORLD_GEN_SETTINGS,
                                SnapshotHash.sha256(worldGen),
                                worldGen.length,
                                1),
                        new BootstrapFile(
                                "level.dat",
                                SnapshotHash.sha256(level),
                                level.length,
                                0)));
        return new SnapshotBundle(manifest, List.of(level, worldGen));
    }

    private record SnapshotBundle(
            SnapshotManifestV2 manifest, List<byte[]> payloads) {
    }

    private record Fixture(
            ShardStateRecord state,
            LeaseGrant lease,
            TickFrameRequest request,
            TickFrameResult result,
            Map<ComponentKey, String> currentHashes
    ) {
    }
}
