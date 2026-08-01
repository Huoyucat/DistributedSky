package io.github.huoyucat.distributedsky.central;

import io.github.huoyucat.distributedsky.common.ClientEffectBatch;
import io.github.huoyucat.distributedsky.common.ComponentDelta;
import io.github.huoyucat.distributedsky.common.ComponentKind;
import io.github.huoyucat.distributedsky.common.ComponentKey;
import io.github.huoyucat.distributedsky.common.DurableBatchManifest;
import io.github.huoyucat.distributedsky.common.DurableFrameRef;
import io.github.huoyucat.distributedsky.common.JsonCodec;
import io.github.huoyucat.distributedsky.common.PlayerStateDelta;
import io.github.huoyucat.distributedsky.common.ProtocolConstants;
import io.github.huoyucat.distributedsky.common.ProtocolException;
import io.github.huoyucat.distributedsky.common.SnapshotHash;
import io.github.huoyucat.distributedsky.common.TickFrameResult;
import io.github.huoyucat.distributedsky.common.TickRange;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JournalBatchEncoderTest {

    private static final UUID WORLD = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID WORLD2 = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final UUID BASE = UUID.fromString("00000000-0000-0000-0000-000000000003");
    private static final String SHARD = "shard_a";
    private static final String SHARD2 = "shard_b";
    private static final String WORKER = "worker_a";
    private static final UUID LEASE = UUID.fromString("00000000-0000-0000-0000-000000000004");
    private static final UUID REQ = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final UUID BATCH = UUID.fromString("00000000-0000-0000-0000-000000000010");
    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
    private static final Instant CREATED = Instant.parse("2026-01-02T00:00:00Z");
    private static final String ABSENT = ProtocolConstants.ABSENT_HASH;
    private static final String H_A = SnapshotHash.sha256("a");
    private static final String H_B = SnapshotHash.sha256("b");
    private static final String H_C = SnapshotHash.sha256("c");
    private static final io.github.huoyucat.distributedsky.common.ChunkCoordinate CHUNK0 =
            new io.github.huoyucat.distributedsky.common.ChunkCoordinate(0, 0);

    private record FrameSpec(UUID frameId, List<ComponentDelta> components,
                              PlayerStateDelta player, ClientEffectBatch effects,
                              List<byte[]> payloads) {
        static FrameSpec unchanged(UUID frameId) {
            return new FrameSpec(frameId, unchangedAll(), null, null, List.of());
        }
    }

    private record Encoded(List<TickFrameResult> results,
                           JournalBatchEncoder.EncodedBatch batch) {
    }

    private static JournalHead genesis() {
        return JournalHead.genesis(WORLD, SHARD, BASE, 1L, 0L, NOW);
    }

    private static UUID uuid(int lower) {
        return UUID.fromString(String.format("00000000-0000-0000-0000-%012x", lower));
    }

    private static ComponentKey key(ComponentKind kind) {
        return new ComponentKey(kind, CHUNK0);
    }

    private static List<ComponentDelta> unchangedAll() {
        return List.of(
                unchanged(ComponentKind.CHUNK, H_A),
                unchanged(ComponentKind.ENTITY, H_B),
                unchanged(ComponentKind.POI, H_C));
    }

    private static ComponentDelta unchanged(ComponentKind kind, String hash) {
        return new ComponentDelta(key(kind), hash, hash, ABSENT, 0L, -1, false);
    }

    private static ComponentDelta changedPresent(ComponentKind kind, String before,
                                                  String after, byte[] payload, int index) {
        return new ComponentDelta(key(kind), before, after,
                SnapshotHash.sha256(payload), payload.length, index, false);
    }

    private static ComponentDelta changedPresentWrongHash(ComponentKind kind, String before,
                                                           String after, byte[] payload,
                                                           String wrongHash, int index) {
        return new ComponentDelta(key(kind), before, after,
                wrongHash, payload.length, index, false);
    }

    private static ComponentDelta changedPresentWrongLength(ComponentKind kind, String before,
                                                             String after, byte[] payload,
                                                              long wrongLength, int index) {
        return new ComponentDelta(key(kind), before, after,
                SnapshotHash.sha256(payload), wrongLength, index, false);
    }

    private static PlayerStateDelta changedPlayer(byte[] payload, int index) {
        return new PlayerStateDelta(
                uuid(0x70), 1L, 2L, new long[]{1L}, new long[0],
                H_A, H_C, SnapshotHash.sha256("before-p"),
                SnapshotHash.sha256(payload), index);
    }

    private static PlayerStateDelta changedPlayerWrongHash(byte[] payload, int index) {
        return new PlayerStateDelta(
                uuid(0x71), 1L, 2L, new long[]{1L}, new long[0],
                H_A, H_C, SnapshotHash.sha256("before-p"),
                SnapshotHash.sha256("different-player"), index);
    }

    private static ClientEffectBatch effects(byte[] payload, int index) {
        return new ClientEffectBatch(List.of(
                new ClientEffectBatch.ClientEffect(
                        "particle", uuid(0x80), 0L, 64L, 0L,
                        SnapshotHash.sha256(payload), index, payload.length)));
    }

    private static ClientEffectBatch effectsWrongHash(byte[] payload, int index) {
        return new ClientEffectBatch(List.of(
                new ClientEffectBatch.ClientEffect(
                        "particle", uuid(0x81), 0L, 64L, 0L,
                        SnapshotHash.sha256("different-effect"), index, payload.length)));
    }

    private static ClientEffectBatch effectsWrongLength(byte[] payload, int index) {
        return new ClientEffectBatch(List.of(
                new ClientEffectBatch.ClientEffect(
                        "particle", uuid(0x82), 0L, 64L, 0L,
                        SnapshotHash.sha256(payload), index, payload.length + 1)));
    }

    private static TickFrameResult buildResult(JournalHead head, int i,
                                                List<ComponentDelta> comps,
                                                PlayerStateDelta player,
                                                ClientEffectBatch effects,
                                                UUID frameId, String previousFrameHash) {
        TickFrameResult raw = new TickFrameResult(
                frameId, REQ, head.worldId(), head.shardId(), WORKER, LEASE, 1L,
                head.durableRevision() + (long) i,
                new TickRange(head.durableTick() + (long) i,
                        head.durableTick() + (long) i + 1L),
                previousFrameHash,
                SnapshotHash.sha256("request-" + i),
                SnapshotHash.sha256("halo-before-" + i),
                SnapshotHash.sha256("halo-after-" + i),
                comps, player, effects,
                ABSENT,
                ProtocolConstants.VERSION,
                NOW.plusSeconds(i),
                true);
        return raw.withComputedHash();
    }

    private static Encoded encodeSpecs(JournalHead head, List<FrameSpec> specs,
                                        UUID batchId, Instant created) throws ProtocolException {
        List<TickFrameResult> results = new ArrayList<>();
        String previous = ABSENT;
        for (int i = 0; i < specs.size(); i++) {
            FrameSpec spec = specs.get(i);
            TickFrameResult result = buildResult(head, i, spec.components,
                    spec.player, spec.effects, spec.frameId, previous);
            results.add(result);
            previous = result.frameHash();
        }
        List<JournalBatchEncoder.AcceptedFrame> frames = new ArrayList<>();
        for (int i = 0; i < results.size(); i++) {
            frames.add(new JournalBatchEncoder.AcceptedFrame(
                    results.get(i), specs.get(i).payloads));
        }
        return new Encoded(results, JournalBatchEncoder.encode(head, frames, batchId, created));
    }

    private static List<FrameSpec> unchangedSpecs(int n) {
        List<FrameSpec> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            out.add(FrameSpec.unchanged(uuid(0x100 + i)));
        }
        return out;
    }

    @Test
    void singleFrameEncodesOneFrameBatch() throws Exception {
        Encoded enc = encodeSpecs(genesis(), List.of(FrameSpec.unchanged(uuid(0xA0))),
                BATCH, CREATED);
        DurableBatchManifest m = enc.batch().manifest();
        assertEquals(1, m.frames().size());
        assertEquals(ProtocolConstants.PROTOCOL_VERSION, m.protocolVersion());
        assertEquals(BATCH, m.batchId());
        assertEquals(WORLD, m.worldId());
        assertEquals(SHARD, m.shardId());
        assertEquals(BASE, m.baseSnapshotId());
        assertEquals(1L, m.baseRevision());
        assertEquals(2L, m.endRevision());
        assertEquals(0L, m.startTick());
        assertEquals(1L, m.endTick());
        assertEquals(ABSENT, m.previousBatchHash());
        assertEquals(CREATED, m.createdAt());

        DurableFrameRef frame = m.frames().get(0);
        assertEquals(uuid(0xA0), frame.frameId());
        assertEquals(2L, frame.stateRevision());
        assertEquals(new TickRange(0L, 1L), frame.tickRange());
        assertEquals(enc.results().get(0).frameHash(), frame.frameHash());
        assertTrue(frame.worldPayloads().isEmpty());
        assertTrue(frame.playerPayloads().isEmpty());

        assertEquals(Set.of("frames/00/result.json"), enc.batch().files().keySet());
        byte[] meta = enc.batch().file("frames/00/result.json");
        assertArrayEquals(JsonCodec.toJsonBytes(enc.results().get(0)), meta);
        assertEquals(SnapshotHash.sha256(meta), frame.metadataHash());
        assertEquals(meta.length, frame.metadataLength());
    }

    @Test
    void manifestHashVerifies() throws Exception {
        Encoded enc = encodeSpecs(genesis(), unchangedSpecs(3), BATCH, CREATED);
        assertDoesNotThrow(() -> enc.batch().manifest().verifyHash());
        assertEquals(enc.batch().manifest().manifestHash(),
                io.github.huoyucat.distributedsky.common.ProtocolHashes
                        .durableBatchHash(enc.batch().manifest()));
    }

    @Test
    void tenFramesEncodeContiguousBatch() throws Exception {
        JournalHead head = genesis();
        Encoded enc = encodeSpecs(head, unchangedSpecs(10), BATCH, CREATED);
        DurableBatchManifest m = enc.batch().manifest();
        assertEquals(10, m.frames().size());
        assertEquals(11L, m.endRevision());
        assertEquals(10L, m.endTick());
        Set<String> keys = enc.batch().files().keySet();
        assertEquals(10, keys.size());
        for (int i = 0; i < 10; i++) {
            DurableFrameRef frame = m.frames().get(i);
            assertEquals(head.durableRevision() + (long) i + 1L, frame.stateRevision());
            assertEquals(new TickRange((long) i, (long) i + 1L), frame.tickRange());
            assertTrue(keys.contains("frames/" + String.format("%02d", i) + "/result.json"));
        }
        String previousFrameHash = null;
        for (int i = 0; i < 10; i++) {
            TickFrameResult result = enc.results().get(i);
            if (i > 0) {
                assertEquals(previousFrameHash, result.previousFrameHash());
            }
            previousFrameHash = result.frameHash();
        }
    }

    @Test
    void frameHashChainIsEnforced() throws Exception {
        JournalHead head = genesis();
        UUID f0 = uuid(0xA0);
        UUID f1 = uuid(0xA1);
        TickFrameResult r0 = buildResult(head, 0, unchangedAll(), null, null, f0, ABSENT);
        TickFrameResult r1 = buildResult(head, 1, unchangedAll(), null, null, f1,
                SnapshotHash.sha256("wrong-previous-frame-hash"));
        List<JournalBatchEncoder.AcceptedFrame> frames = List.of(
                new JournalBatchEncoder.AcceptedFrame(r0, List.of()),
                new JournalBatchEncoder.AcceptedFrame(r1, List.of()));
        ProtocolException ex = assertThrows(ProtocolException.class,
                () -> JournalBatchEncoder.encode(head, frames, BATCH, CREATED));
        assertTrue(ex.getMessage().contains("previousFrameHash"));
    }

    @Test
    void firstFramePreviousHashIsNotForcedAgainstHead() throws Exception {
        JournalHead head = genesis();
        UUID f0 = uuid(0xA0);
        TickFrameResult r0 = buildResult(head, 0, unchangedAll(), null, null, f0,
                SnapshotHash.sha256("arbitrary-not-ABSENT"));
        JournalBatchEncoder.EncodedBatch batch = JournalBatchEncoder.encode(head,
                List.of(new JournalBatchEncoder.AcceptedFrame(r0, List.of())), BATCH, CREATED);
        assertEquals(r0.frameHash(), batch.manifest().frames().get(0).frameHash());
    }

    @Test
    void classifiesWorldPlayerAndEffectPayloads() throws Exception {
        byte[] worldBytes = "world".getBytes(StandardCharsets.UTF_8);
        byte[] playerBytes = "player".getBytes(StandardCharsets.UTF_8);
        byte[] effectBytes = "effect".getBytes(StandardCharsets.UTF_8);
        String chunkAfter = SnapshotHash.sha256("chunk-after");
        List<ComponentDelta> comps = List.of(
                changedPresent(ComponentKind.CHUNK, H_A, chunkAfter, worldBytes, 0),
                unchanged(ComponentKind.ENTITY, H_B),
                unchanged(ComponentKind.POI, H_C));
        PlayerStateDelta player = changedPlayer(playerBytes, 1);
        ClientEffectBatch eff = effects(effectBytes, 2);
        FrameSpec spec = new FrameSpec(uuid(0xA0), comps, player, eff,
                List.of(worldBytes, playerBytes, effectBytes));
        Encoded enc = encodeSpecs(genesis(), List.of(spec), BATCH, CREATED);
        DurableFrameRef frame = enc.batch().manifest().frames().get(0);

        assertEquals(1, frame.worldPayloads().size());
        assertEquals(0, frame.worldPayloads().get(0).payloadIndex());
        assertEquals("frames/00/world/000.bin", frame.worldPayloads().get(0).relativePath());
        assertEquals(2, frame.playerPayloads().size());
        assertEquals(1, frame.playerPayloads().get(0).payloadIndex());
        assertEquals("frames/00/player/001.bin", frame.playerPayloads().get(0).relativePath());
        assertEquals(2, frame.playerPayloads().get(1).payloadIndex());
        assertEquals("frames/00/player/002.bin", frame.playerPayloads().get(1).relativePath());

        Set<String> keys = enc.batch().files().keySet();
        assertEquals(Set.of(
                "frames/00/result.json",
                "frames/00/world/000.bin",
                "frames/00/player/001.bin",
                "frames/00/player/002.bin"), keys);
        assertArrayEquals(worldBytes, enc.batch().file("frames/00/world/000.bin"));
        assertArrayEquals(playerBytes, enc.batch().file("frames/00/player/001.bin"));
        assertArrayEquals(effectBytes, enc.batch().file("frames/00/player/002.bin"));
    }

    @Test
    void sharedIndexBelongsOnlyToWorld() throws Exception {
        byte[] shared = "shared".getBytes(StandardCharsets.UTF_8);
        String chunkAfter = SnapshotHash.sha256("chunk-after");
        List<ComponentDelta> comps = List.of(
                changedPresent(ComponentKind.CHUNK, H_A, chunkAfter, shared, 0),
                unchanged(ComponentKind.ENTITY, H_B),
                unchanged(ComponentKind.POI, H_C));
        PlayerStateDelta player = changedPlayer(shared, 0);
        ClientEffectBatch eff = effects(shared, 0);
        FrameSpec spec = new FrameSpec(uuid(0xA0), comps, player, eff, List.of(shared));
        Encoded enc = encodeSpecs(genesis(), List.of(spec), BATCH, CREATED);
        DurableFrameRef frame = enc.batch().manifest().frames().get(0);

        assertEquals(1, frame.worldPayloads().size());
        assertEquals(0, frame.worldPayloads().get(0).payloadIndex());
        assertEquals("frames/00/world/000.bin", frame.worldPayloads().get(0).relativePath());
        assertTrue(frame.playerPayloads().isEmpty());
        assertEquals(Set.of("frames/00/result.json", "frames/00/world/000.bin"),
                enc.batch().files().keySet());
    }

    @Test
    void fileKeysAndMetadataHashMatchSerializedResult() throws Exception {
        byte[] worldBytes = "world2".getBytes(StandardCharsets.UTF_8);
        String chunkAfter = SnapshotHash.sha256("chunk-after2");
        List<ComponentDelta> comps = List.of(
                changedPresent(ComponentKind.CHUNK, H_A, chunkAfter, worldBytes, 0),
                unchanged(ComponentKind.ENTITY, H_B),
                unchanged(ComponentKind.POI, H_C));
        FrameSpec spec = new FrameSpec(uuid(0xA0), comps, null, null, List.of(worldBytes));
        Encoded enc = encodeSpecs(genesis(), List.of(spec), BATCH, CREATED);
        TickFrameResult result = enc.results().get(0);
        DurableFrameRef frame = enc.batch().manifest().frames().get(0);

        byte[] expectedMeta = JsonCodec.toJsonBytes(result);
        assertArrayEquals(expectedMeta, enc.batch().file("frames/00/result.json"));
        assertEquals(SnapshotHash.sha256(expectedMeta), frame.metadataHash());
        assertEquals(expectedMeta.length, frame.metadataLength());
        assertEquals(SnapshotHash.sha256(worldBytes), frame.worldPayloads().get(0).payloadHash());
        assertEquals(worldBytes.length, frame.worldPayloads().get(0).payloadLength());
    }

    @Test
void acceptedFrameDefensivelyCopiesPayloads() {
        byte[] payload = "entity-data".getBytes(StandardCharsets.UTF_8);
        byte[] expected = payload.clone();
        String chunkAfter = SnapshotHash.sha256("chunk-after");
        List<ComponentDelta> comps = List.of(
                changedPresent(ComponentKind.CHUNK, H_A, chunkAfter, payload, 0),
                unchanged(ComponentKind.ENTITY, H_B),
                unchanged(ComponentKind.POI, H_C));
        TickFrameResult result = buildResult(genesis(), 0, comps, null, null, uuid(0xA0), ABSENT);

        List<byte[]> mutableList = new ArrayList<>();
        mutableList.add(payload);
        JournalBatchEncoder.AcceptedFrame af =
                new JournalBatchEncoder.AcceptedFrame(result, mutableList);

        payload[0] = (byte) 0xFF;
        mutableList.add(new byte[]{9});
        assertArrayEquals(expected, af.payloads().get(0));
        assertEquals(1, af.payloads().size());

        List<byte[]> exposed = af.payloads();
        exposed.get(0)[0] = 0x00;
        assertThrows(UnsupportedOperationException.class, () -> exposed.add(new byte[]{1}));
        assertArrayEquals(expected, af.payloads().get(0));
        assertEquals(1, af.payloads().size());
    }

    @Test
    void encodedBatchFilesAreDefensivelyCopied() throws Exception {
        Encoded enc = encodeSpecs(genesis(), List.of(FrameSpec.unchanged(uuid(0xA0))),
                BATCH, CREATED);
        Map<String, byte[]> files = enc.batch().files();
        byte[] expected = files.get("frames/00/result.json").clone();

        files.get("frames/00/result.json")[0] = (byte) 0xFF;
        assertThrows(UnsupportedOperationException.class,
                () -> files.put("frames/00/extra.bin", new byte[]{1}));
        assertArrayEquals(expected, enc.batch().file("frames/00/result.json"));

        byte[] exposed = enc.batch().file("frames/00/result.json");
        exposed[0] = 0x00;
        assertArrayEquals(expected, enc.batch().file("frames/00/result.json"));
    }

    @Test
    void rejectsNullEncodeArguments() {
        JournalHead head = genesis();
        List<JournalBatchEncoder.AcceptedFrame> valid = List.of(
                new JournalBatchEncoder.AcceptedFrame(
                        buildResult(head, 0, unchangedAll(), null, null, uuid(0xA0), ABSENT),
                        List.of()));
        assertThrows(NullPointerException.class,
                () -> JournalBatchEncoder.encode(null, valid, BATCH, CREATED));
        assertThrows(NullPointerException.class,
                () -> JournalBatchEncoder.encode(head, null, BATCH, CREATED));
        assertThrows(NullPointerException.class,
                () -> JournalBatchEncoder.encode(head, valid, null, CREATED));
        assertThrows(NullPointerException.class,
                () -> JournalBatchEncoder.encode(head, valid, BATCH, null));
    }

    @Test
    void rejectsNullPayloadEntryInAcceptedFrame() {
        assertThrows(NullPointerException.class, () ->
                new JournalBatchEncoder.AcceptedFrame(
                        buildResult(genesis(), 0, unchangedAll(), null, null, uuid(0xA0), ABSENT),
                        java.util.Arrays.asList(new byte[]{1}, null)));
    }

    @Test
    void rejectsUnreferencedPayload() {
        byte[] stray = "stray".getBytes(StandardCharsets.UTF_8);
        FrameSpec spec = new FrameSpec(uuid(0xA0), unchangedAll(), null, null, List.of(stray));
        assertThrows(ProtocolException.class, () -> encodeSpecs(genesis(), List.of(spec),
                BATCH, CREATED));
    }

    @Test
    void rejectsComponentPayloadIndexOutOfRange() {
        byte[] payload = "p".getBytes(StandardCharsets.UTF_8);
        String chunkAfter = SnapshotHash.sha256("chunk-after");
        List<ComponentDelta> comps = List.of(
                changedPresent(ComponentKind.CHUNK, H_A, chunkAfter, payload, 5),
                unchanged(ComponentKind.ENTITY, H_B),
                unchanged(ComponentKind.POI, H_C));
        FrameSpec spec = new FrameSpec(uuid(0xA0), comps, null, null, List.of(payload));
        assertThrows(ProtocolException.class, () -> encodeSpecs(genesis(), List.of(spec),
                BATCH, CREATED));
    }

    @Test
    void rejectsComponentPayloadHashMismatch() {
        byte[] payload = "p".getBytes(StandardCharsets.UTF_8);
        String chunkAfter = SnapshotHash.sha256("chunk-after");
        List<ComponentDelta> comps = List.of(
                changedPresentWrongHash(ComponentKind.CHUNK, H_A, chunkAfter, payload,
                        SnapshotHash.sha256("different"), 0),
                unchanged(ComponentKind.ENTITY, H_B),
                unchanged(ComponentKind.POI, H_C));
        FrameSpec spec = new FrameSpec(uuid(0xA0), comps, null, null, List.of(payload));
        assertThrows(ProtocolException.class, () -> encodeSpecs(genesis(), List.of(spec),
                BATCH, CREATED));
    }

    @Test
    void rejectsComponentPayloadLengthMismatch() {
        byte[] payload = "payload".getBytes(StandardCharsets.UTF_8);
        String chunkAfter = SnapshotHash.sha256("chunk-after");
        List<ComponentDelta> comps = List.of(
                changedPresentWrongLength(ComponentKind.CHUNK, H_A, chunkAfter, payload,
                        payload.length + 1L, 0),
                unchanged(ComponentKind.ENTITY, H_B),
                unchanged(ComponentKind.POI, H_C));
        FrameSpec spec = new FrameSpec(uuid(0xA0), comps, null, null, List.of(payload));
        assertThrows(ProtocolException.class, () -> encodeSpecs(genesis(), List.of(spec),
                BATCH, CREATED));
    }

    @Test
    void rejectsPlayerPayloadHashMismatch() {
        byte[] playerBytes = "player".getBytes(StandardCharsets.UTF_8);
        List<ComponentDelta> comps = unchangedAll();
        PlayerStateDelta player = changedPlayerWrongHash(playerBytes, 0);
        FrameSpec spec = new FrameSpec(uuid(0xA0), comps, player, null, List.of(playerBytes));
        assertThrows(ProtocolException.class, () -> encodeSpecs(genesis(), List.of(spec),
                BATCH, CREATED));
    }

    @Test
    void rejectsEffectPayloadHashMismatch() {
        byte[] effectBytes = "effect".getBytes(StandardCharsets.UTF_8);
        List<ComponentDelta> comps = unchangedAll();
        ClientEffectBatch eff = effectsWrongHash(effectBytes, 0);
        FrameSpec spec = new FrameSpec(uuid(0xA0), comps, null, eff, List.of(effectBytes));
        assertThrows(ProtocolException.class, () -> encodeSpecs(genesis(), List.of(spec),
                BATCH, CREATED));
    }

    @Test
    void rejectsEffectPayloadLengthMismatch() {
        byte[] effectBytes = "effect".getBytes(StandardCharsets.UTF_8);
        List<ComponentDelta> comps = unchangedAll();
        ClientEffectBatch eff = effectsWrongLength(effectBytes, 0);
        FrameSpec spec = new FrameSpec(uuid(0xA0), comps, null, eff, List.of(effectBytes));
        assertThrows(ProtocolException.class, () -> encodeSpecs(genesis(), List.of(spec),
                BATCH, CREATED));
    }

    private static List<JournalBatchEncoder.AcceptedFrame> oneUnchangedFrame() {
        return List.of(new JournalBatchEncoder.AcceptedFrame(
                buildResult(genesis(), 0, unchangedAll(), null, null, uuid(0xA0), ABSENT),
                List.of()));
    }

    @Test
    void rejectsWorldMismatch() {
        JournalHead head2 = JournalHead.genesis(WORLD2, SHARD, BASE, 1L, 0L, NOW);
        assertThrows(ProtocolException.class,
                () -> JournalBatchEncoder.encode(head2, oneUnchangedFrame(), BATCH, CREATED));
    }

    @Test
    void rejectsShardMismatch() {
        JournalHead head2 = JournalHead.genesis(WORLD, SHARD2, BASE, 1L, 0L, NOW);
        assertThrows(ProtocolException.class,
                () -> JournalBatchEncoder.encode(head2, oneUnchangedFrame(), BATCH, CREATED));
    }

    @Test
    void rejectsBaseRevisionMismatch() {
        JournalHead head2 = JournalHead.genesis(WORLD, SHARD, BASE, 2L, 0L, NOW);
        assertThrows(ProtocolException.class,
                () -> JournalBatchEncoder.encode(head2, oneUnchangedFrame(), BATCH, CREATED));
    }

    @Test
    void rejectsStartTickMismatch() {
        JournalHead head2 = JournalHead.genesis(WORLD, SHARD, BASE, 1L, 5L, NOW);
        assertThrows(ProtocolException.class,
                () -> JournalBatchEncoder.encode(head2, oneUnchangedFrame(), BATCH, CREATED));
    }

    @Test
    void rejectsZeroFrames() {
        assertThrows(ProtocolException.class,
                () -> encodeSpecs(genesis(), List.of(), BATCH, CREATED));
    }

    @Test
    void rejectsElevenFrames() {
        assertThrows(ProtocolException.class,
                () -> encodeSpecs(genesis(), unchangedSpecs(11), BATCH, CREATED));
    }

    @Test
    void rejectsDuplicateFrameId() {
        UUID duplicate = uuid(0xD0);
        List<FrameSpec> specs = List.of(
                FrameSpec.unchanged(duplicate),
                FrameSpec.unchanged(duplicate));
        assertThrows(ProtocolException.class,
                () -> encodeSpecs(genesis(), specs, BATCH, CREATED));
    }

    @Test
    void returnsAbsentHashForMissingFile() throws Exception {
        Encoded enc = encodeSpecs(genesis(), List.of(FrameSpec.unchanged(uuid(0xA0))),
                BATCH, CREATED);
        assertNull(enc.batch().file("frames/00/missing.bin"));
    }

    @Test
    void acceptedFrameResultDefensivelyCopiesPlayerArrays() {
        long[] applied = {7L};
        long[] rejected = {8L};
        byte[] payload = "player".getBytes(StandardCharsets.UTF_8);
        PlayerStateDelta player = new PlayerStateDelta(
                uuid(0x99), 1L, 7L, applied, rejected,
                H_A, H_B, H_A, SnapshotHash.sha256(payload), 0);
        TickFrameResult result = buildResult(
                genesis(), 0, unchangedAll(), player, null, uuid(0xA0), ABSENT);
        JournalBatchEncoder.AcceptedFrame accepted =
                new JournalBatchEncoder.AcceptedFrame(result, List.of(payload));

        accepted.result().playerStateDelta().appliedSeqs()[0] = 70L;
        accepted.result().playerStateDelta().rejectedSeqs()[0] = 80L;

        assertArrayEquals(new long[]{7L}, accepted.result().playerStateDelta().appliedSeqs());
        assertArrayEquals(new long[]{8L}, accepted.result().playerStateDelta().rejectedSeqs());
    }
}
