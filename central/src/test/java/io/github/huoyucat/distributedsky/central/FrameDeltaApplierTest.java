package io.github.huoyucat.distributedsky.central;

import io.github.huoyucat.distributedsky.common.ClientEffectBatch;
import io.github.huoyucat.distributedsky.common.ComponentDelta;
import io.github.huoyucat.distributedsky.common.ComponentKind;
import io.github.huoyucat.distributedsky.common.ComponentKey;
import io.github.huoyucat.distributedsky.common.PlayerStateDelta;
import io.github.huoyucat.distributedsky.common.ProtocolConstants;
import io.github.huoyucat.distributedsky.common.ProtocolException;
import io.github.huoyucat.distributedsky.common.SnapshotHash;
import io.github.huoyucat.distributedsky.common.TickFrameResult;
import io.github.huoyucat.distributedsky.common.TickRange;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FrameDeltaApplierTest {

    private static final String ABSENT = ProtocolConstants.ABSENT_HASH;
    private static final String HASH_A = SnapshotHash.sha256("a");
    private static final String HASH_B = SnapshotHash.sha256("b");
    private static final String HASH_C = SnapshotHash.sha256("c");
    private static final String FRAME_HASH = SnapshotHash.sha256("framehash");
    private static final ChunkAt CHUNK = new ChunkAt(0, 0);

    private record ChunkAt(int x, int z) {
        ComponentKey key(ComponentKind kind) {
            return new ComponentKey(kind, new io.github.huoyucat.distributedsky.common.ChunkCoordinate(x, z));
        }
    }

    private static TickFrameResult frame(List<ComponentDelta> components,
                                         PlayerStateDelta player,
                                         ClientEffectBatch effects) {
        return new TickFrameResult(
                UUID.fromString("00000000-0000-0000-0000-000000000001"),
                UUID.fromString("00000000-0000-0000-0000-000000000002"),
                UUID.fromString("00000000-0000-0000-0000-000000000003"),
                "shard_a",
                "worker_a",
                UUID.fromString("00000000-0000-0000-0000-000000000004"),
                1L,
                1L,
                new TickRange(0L, 1L),
                ABSENT,
                SnapshotHash.sha256("request"),
                SnapshotHash.sha256("halo-before"),
                SnapshotHash.sha256("halo-after"),
                components,
                player,
                effects,
                FRAME_HASH,
                "0.3.0",
                Instant.EPOCH,
                true);
    }

    private static ComponentData present(ComponentKind kind, String stateHash, byte[] payload) {
        return new ComponentData(
                CHUNK.key(kind),
                stateHash,
                SnapshotHash.sha256(payload),
                payload,
                false);
    }

    private static ComponentData present(ComponentKind kind, String stateHash) {
        return present(kind, stateHash, ("payload-" + kind).getBytes(StandardCharsets.UTF_8));
    }

    private static ComponentData absent(ComponentKind kind) {
        return new ComponentData(
                CHUNK.key(kind),
                ABSENT,
                ABSENT,
                new byte[0],
                true);
    }

    private static ComponentDelta unchanged(ComponentKind kind, ChunkAt chunk, String hash) {
        return new ComponentDelta(chunk.key(kind), hash, hash, ABSENT, 0L, -1, false);
    }

    private static ComponentDelta unchanged(ComponentKind kind, String hash) {
        return unchanged(kind, CHUNK, hash);
    }

    private static ComponentDelta changedPresent(ComponentKind kind, String beforeHash,
                                                  String afterHash, byte[] payload, int index) {
        return new ComponentDelta(
                CHUNK.key(kind),
                beforeHash,
                afterHash,
                SnapshotHash.sha256(payload),
                payload.length,
                index,
                false);
    }

    private static ComponentDelta changedPresent(ComponentKind kind, ChunkAt chunk, String beforeHash,
                                                  String afterHash, byte[] payload, int index) {
        return new ComponentDelta(
                chunk.key(kind),
                beforeHash,
                afterHash,
                SnapshotHash.sha256(payload),
                payload.length,
                index,
                false);
    }

    private static ComponentDelta changedAbsent(ComponentKind kind, String beforeHash) {
        return new ComponentDelta(CHUNK.key(kind), beforeHash, ABSENT, ABSENT, 0L, -1, true);
    }

    private static Map<ComponentKind, ComponentData> beforeAllPresent() {
        EnumMap<ComponentKind, ComponentData> map = new EnumMap<>(ComponentKind.class);
        map.put(ComponentKind.CHUNK, present(ComponentKind.CHUNK, HASH_A));
        map.put(ComponentKind.ENTITY, present(ComponentKind.ENTITY, HASH_B));
        map.put(ComponentKind.POI, present(ComponentKind.POI, HASH_C));
        return map;
    }

    @Test
    void appliesMixedChangesAcrossAllThreeComponents() throws ProtocolException {
        byte[] entityPayload = "entity-data".getBytes(StandardCharsets.UTF_8);
        byte[] snapshot = entityPayload.clone();
        String entityAfter = SnapshotHash.sha256("entity-after");
        List<ComponentDelta> deltas = List.of(
                unchanged(ComponentKind.CHUNK, HASH_A),
                changedPresent(ComponentKind.ENTITY, HASH_B, entityAfter, entityPayload, 0),
                changedAbsent(ComponentKind.POI, HASH_C));
        Map<ComponentKind, ComponentData> before = beforeAllPresent();

        Map<ComponentKind, ComponentData> result =
                FrameDeltaApplier.apply(frame(deltas, null, null), before, List.of(entityPayload));

        assertSame(before.get(ComponentKind.CHUNK), result.get(ComponentKind.CHUNK));
        ComponentData entity = result.get(ComponentKind.ENTITY);
        assertEquals(entityAfter, entity.stateHash());
        assertEquals(SnapshotHash.sha256(entityPayload), entity.payloadHash());
        assertFalse(entity.absent());
        assertArrayEquals(snapshot, entity.payload());
        ComponentData poi = result.get(ComponentKind.POI);
        assertTrue(poi.absent());
        assertEquals(ABSENT, poi.stateHash());
        assertEquals(ABSENT, poi.payloadHash());
        assertArrayEquals(new byte[0], poi.payload());
    }

    @Test
    void allUnchangedComponentsReuseBeforeValuesWithoutPayloads() throws ProtocolException {
        List<ComponentDelta> deltas = List.of(
                unchanged(ComponentKind.CHUNK, HASH_A),
                unchanged(ComponentKind.ENTITY, HASH_B),
                unchanged(ComponentKind.POI, HASH_C));
        Map<ComponentKind, ComponentData> before = beforeAllPresent();

        Map<ComponentKind, ComponentData> result =
                FrameDeltaApplier.apply(frame(deltas, null, null), before, List.of());

        assertSame(before.get(ComponentKind.CHUNK), result.get(ComponentKind.CHUNK));
        assertSame(before.get(ComponentKind.ENTITY), result.get(ComponentKind.ENTITY));
        assertSame(before.get(ComponentKind.POI), result.get(ComponentKind.POI));
    }

    @Test
    void rejectsNullInputs() {
        Map<ComponentKind, ComponentData> before = beforeAllPresent();
        List<ComponentDelta> deltas = List.of(
                unchanged(ComponentKind.CHUNK, HASH_A),
                unchanged(ComponentKind.ENTITY, HASH_B),
                unchanged(ComponentKind.POI, HASH_C));
        TickFrameResult f = frame(deltas, null, null);
        assertThrows(NullPointerException.class,
                () -> FrameDeltaApplier.apply(null, before, List.of()));
        assertThrows(NullPointerException.class,
                () -> FrameDeltaApplier.apply(f, null, List.of()));
        assertThrows(NullPointerException.class,
                () -> FrameDeltaApplier.apply(f, before, null));
    }

    @Test
    void rejectsNullBeforeEntry() {
        EnumMap<ComponentKind, ComponentData> bad = new EnumMap<>(ComponentKind.class);
        bad.put(ComponentKind.CHUNK, null);
        bad.put(ComponentKind.ENTITY, present(ComponentKind.ENTITY, HASH_B));
        bad.put(ComponentKind.POI, present(ComponentKind.POI, HASH_C));
        List<ComponentDelta> deltas = List.of(
                unchanged(ComponentKind.CHUNK, HASH_A),
                unchanged(ComponentKind.ENTITY, HASH_B),
                unchanged(ComponentKind.POI, HASH_C));
        assertThrows(ProtocolException.class,
                () -> FrameDeltaApplier.apply(frame(deltas, null, null), bad, List.of()));
    }

    @Test
    void rejectsNullPayloadEntry() {
        List<ComponentDelta> deltas = List.of(
                unchanged(ComponentKind.CHUNK, HASH_A),
                unchanged(ComponentKind.ENTITY, HASH_B),
                unchanged(ComponentKind.POI, HASH_C));
        assertThrows(ProtocolException.class,
                () -> FrameDeltaApplier.apply(frame(deltas, null, null), beforeAllPresent(),
                        java.util.Arrays.asList(new byte[0], null)));
    }

    @Test
    void rejectsBeforeKeyMismatch() {
        EnumMap<ComponentKind, ComponentData> before = new EnumMap<>(ComponentKind.class);
        before.put(ComponentKind.CHUNK, present(ComponentKind.CHUNK, HASH_A));
        before.put(ComponentKind.ENTITY, present(ComponentKind.ENTITY, HASH_B));
        before.put(ComponentKind.POI, present(ComponentKind.POI, HASH_C));
        ChunkAt other = new ChunkAt(1, 1);
        List<ComponentDelta> deltas = List.of(
                unchanged(ComponentKind.CHUNK, other, HASH_A),
                unchanged(ComponentKind.ENTITY, HASH_B),
                unchanged(ComponentKind.POI, HASH_C));
        assertThrows(ProtocolException.class,
                () -> FrameDeltaApplier.apply(frame(deltas, null, null), before, List.of()));
    }

    @Test
    void rejectsBeforeStateHashMismatch() {
        EnumMap<ComponentKind, ComponentData> before = new EnumMap<>(ComponentKind.class);
        before.put(ComponentKind.CHUNK, present(ComponentKind.CHUNK, HASH_B));
        before.put(ComponentKind.ENTITY, present(ComponentKind.ENTITY, HASH_B));
        before.put(ComponentKind.POI, present(ComponentKind.POI, HASH_C));
        List<ComponentDelta> deltas = List.of(
                unchanged(ComponentKind.CHUNK, HASH_A),
                unchanged(ComponentKind.ENTITY, HASH_B),
                unchanged(ComponentKind.POI, HASH_C));
        assertThrows(ProtocolException.class,
                () -> FrameDeltaApplier.apply(frame(deltas, null, null), before, List.of()));
    }

    @Test
    void rejectsMissingBeforeComponentKind() {
        EnumMap<ComponentKind, ComponentData> before = new EnumMap<>(ComponentKind.class);
        before.put(ComponentKind.ENTITY, present(ComponentKind.ENTITY, HASH_B));
        before.put(ComponentKind.POI, present(ComponentKind.POI, HASH_C));
        List<ComponentDelta> deltas = List.of(
                unchanged(ComponentKind.CHUNK, HASH_A),
                unchanged(ComponentKind.ENTITY, HASH_B),
                unchanged(ComponentKind.POI, HASH_C));
        assertThrows(ProtocolException.class,
                () -> FrameDeltaApplier.apply(frame(deltas, null, null), before, List.of()));
    }

    @Test
    void rejectsDuplicateAndMissingComponentKind() {
        EnumMap<ComponentKind, ComponentData> before = new EnumMap<>(ComponentKind.class);
        before.put(ComponentKind.CHUNK, present(ComponentKind.CHUNK, HASH_A));
        before.put(ComponentKind.ENTITY, present(ComponentKind.ENTITY, HASH_B));
        before.put(ComponentKind.POI, present(ComponentKind.POI, HASH_C));
        ChunkAt second = new ChunkAt(1, 0);
        List<ComponentDelta> deltas = List.of(
                unchanged(ComponentKind.CHUNK, HASH_A),
                unchanged(ComponentKind.CHUNK, second, HASH_A),
                unchanged(ComponentKind.ENTITY, HASH_B));
        assertThrows(ProtocolException.class,
                () -> FrameDeltaApplier.apply(frame(deltas, null, null), before, List.of()));
    }

    @Test
    void rejectsComponentPayloadIndexOutOfRange() {
        byte[] payload = "p".getBytes(StandardCharsets.UTF_8);
        String after = SnapshotHash.sha256("after");
        List<ComponentDelta> deltas = List.of(
                changedPresent(ComponentKind.CHUNK, HASH_A, after, payload, 5),
                unchanged(ComponentKind.ENTITY, HASH_B),
                unchanged(ComponentKind.POI, HASH_C));
        assertThrows(ProtocolException.class,
                () -> FrameDeltaApplier.apply(frame(deltas, null, null), beforeAllPresent(),
                        List.of(payload)));
    }

    @Test
    void rejectsComponentPayloadLengthMismatch() {
        byte[] payload = "payload".getBytes(StandardCharsets.UTF_8);
        String after = SnapshotHash.sha256("after");
        List<ComponentDelta> deltas = List.of(
                changedPresent(ComponentKind.CHUNK, HASH_A, after, payload, 0),
                unchanged(ComponentKind.ENTITY, HASH_B),
                unchanged(ComponentKind.POI, HASH_C));
        assertThrows(ProtocolException.class,
                () -> FrameDeltaApplier.apply(frame(deltas, null, null), beforeAllPresent(),
                        List.of(new byte[]{1, 2})));
    }

    @Test
    void rejectsComponentPayloadHashMismatch() {
        String after = SnapshotHash.sha256("after");
        List<ComponentDelta> deltas = List.of(
                changedPresent(ComponentKind.CHUNK, HASH_A, after, "expected".getBytes(StandardCharsets.UTF_8), 0),
                unchanged(ComponentKind.ENTITY, HASH_B),
                unchanged(ComponentKind.POI, HASH_C));
        assertThrows(ProtocolException.class,
                () -> FrameDeltaApplier.apply(frame(deltas, null, null), beforeAllPresent(),
                        List.of("different".getBytes(StandardCharsets.UTF_8))));
    }

    @Test
    void rejectsUnreferencedPayloadOnUnmannedFrame() {
        List<ComponentDelta> deltas = List.of(
                unchanged(ComponentKind.CHUNK, HASH_A),
                unchanged(ComponentKind.ENTITY, HASH_B),
                unchanged(ComponentKind.POI, HASH_C));
        assertThrows(ProtocolException.class,
                () -> FrameDeltaApplier.apply(frame(deltas, null, null), beforeAllPresent(),
                        List.of(new byte[]{9})));
    }

    @Test
    void playerPayloadReferenceIsNotRejected() throws ProtocolException {
        byte[] playerPayload = "player-state".getBytes(StandardCharsets.UTF_8);
        PlayerStateDelta player = new PlayerStateDelta(
                UUID.fromString("00000000-0000-0000-0000-000000000070"),
                1L,
                2L,
                new long[]{1L},
                new long[0],
                HASH_A,
                HASH_C,
                SnapshotHash.sha256("before"),
                SnapshotHash.sha256(playerPayload),
                0);
        List<ComponentDelta> deltas = List.of(
                unchanged(ComponentKind.CHUNK, HASH_A),
                unchanged(ComponentKind.ENTITY, HASH_B),
                unchanged(ComponentKind.POI, HASH_C));

        Map<ComponentKind, ComponentData> result =
                FrameDeltaApplier.apply(frame(deltas, player, null), beforeAllPresent(),
                        List.of(playerPayload));

        assertEquals(3, result.size());
    }

    @Test
    void rejectsPlayerPayloadHashMismatch() {
        byte[] playerPayload = "player-state".getBytes(StandardCharsets.UTF_8);
        PlayerStateDelta player = new PlayerStateDelta(
                UUID.fromString("00000000-0000-0000-0000-000000000071"),
                1L,
                2L,
                new long[]{1L},
                new long[0],
                HASH_A,
                HASH_C,
                SnapshotHash.sha256("before"),
                HASH_B,
                0);
        List<ComponentDelta> deltas = List.of(
                unchanged(ComponentKind.CHUNK, HASH_A),
                unchanged(ComponentKind.ENTITY, HASH_B),
                unchanged(ComponentKind.POI, HASH_C));
        assertThrows(ProtocolException.class,
                () -> FrameDeltaApplier.apply(frame(deltas, player, null), beforeAllPresent(),
                        List.of(playerPayload)));
    }

    @Test
    void rejectsPlayerPayloadIndexOutOfRange() {
        byte[] playerPayload = "player-state".getBytes(StandardCharsets.UTF_8);
        PlayerStateDelta player = new PlayerStateDelta(
                UUID.fromString("00000000-0000-0000-0000-000000000072"),
                1L,
                2L,
                new long[]{1L},
                new long[0],
                HASH_A,
                HASH_C,
                SnapshotHash.sha256("before"),
                SnapshotHash.sha256(playerPayload),
                4);
        List<ComponentDelta> deltas = List.of(
                unchanged(ComponentKind.CHUNK, HASH_A),
                unchanged(ComponentKind.ENTITY, HASH_B),
                unchanged(ComponentKind.POI, HASH_C));
        assertThrows(ProtocolException.class,
                () -> FrameDeltaApplier.apply(frame(deltas, player, null), beforeAllPresent(),
                        List.of(playerPayload)));
    }

    @Test
    void effectPayloadReferenceIsNotRejected() throws ProtocolException {
        byte[] effectPayload = "effect-data".getBytes(StandardCharsets.UTF_8);
        ClientEffectBatch effects = new ClientEffectBatch(List.of(
                new ClientEffectBatch.ClientEffect(
                        "particle",
                        UUID.fromString("00000000-0000-0000-0000-000000000080"),
                        0L, 64L, 0L,
                        SnapshotHash.sha256(effectPayload),
                        0,
                        effectPayload.length)));
        List<ComponentDelta> deltas = List.of(
                unchanged(ComponentKind.CHUNK, HASH_A),
                unchanged(ComponentKind.ENTITY, HASH_B),
                unchanged(ComponentKind.POI, HASH_C));

        Map<ComponentKind, ComponentData> result =
                FrameDeltaApplier.apply(frame(deltas, null, effects), beforeAllPresent(),
                        List.of(effectPayload));

        assertEquals(3, result.size());
    }

    @Test
    void rejectsEffectPayloadHashMismatch() {
        byte[] effectPayload = "effect-data".getBytes(StandardCharsets.UTF_8);
        ClientEffectBatch effects = new ClientEffectBatch(List.of(
                new ClientEffectBatch.ClientEffect(
                        "particle",
                        UUID.fromString("00000000-0000-0000-0000-000000000081"),
                        0L, 64L, 0L,
                        HASH_B,
                        0,
                        effectPayload.length)));
        List<ComponentDelta> deltas = List.of(
                unchanged(ComponentKind.CHUNK, HASH_A),
                unchanged(ComponentKind.ENTITY, HASH_B),
                unchanged(ComponentKind.POI, HASH_C));
        assertThrows(ProtocolException.class,
                () -> FrameDeltaApplier.apply(frame(deltas, null, effects), beforeAllPresent(),
                        List.of(effectPayload)));
    }

    @Test
    void rejectsEffectPayloadLengthMismatch() {
        byte[] effectPayload = "effect-data".getBytes(StandardCharsets.UTF_8);
        ClientEffectBatch effects = new ClientEffectBatch(List.of(
                new ClientEffectBatch.ClientEffect(
                        "particle",
                        UUID.fromString("00000000-0000-0000-0000-000000000082"),
                        0L, 64L, 0L,
                        SnapshotHash.sha256(effectPayload),
                        0,
                        effectPayload.length)));
        List<ComponentDelta> deltas = List.of(
                unchanged(ComponentKind.CHUNK, HASH_A),
                unchanged(ComponentKind.ENTITY, HASH_B),
                unchanged(ComponentKind.POI, HASH_C));
        assertThrows(ProtocolException.class,
                () -> FrameDeltaApplier.apply(frame(deltas, null, effects), beforeAllPresent(),
                        List.of(new byte[]{1, 2})));
    }

    @Test
    void componentAndPlayerSharePayloadReference() throws ProtocolException {
        byte[] shared = "shared".getBytes(StandardCharsets.UTF_8);
        String after = SnapshotHash.sha256("after");
        PlayerStateDelta player = new PlayerStateDelta(
                UUID.fromString("00000000-0000-0000-0000-000000000090"),
                1L, 2L, new long[]{1L}, new long[0],
                HASH_A, HASH_C, SnapshotHash.sha256("before"), SnapshotHash.sha256(shared), 0);
        List<ComponentDelta> deltas = List.of(
                changedPresent(ComponentKind.CHUNK, HASH_A, after, shared, 0),
                unchanged(ComponentKind.ENTITY, HASH_B),
                unchanged(ComponentKind.POI, HASH_C));
        Map<ComponentKind, ComponentData> result =
                FrameDeltaApplier.apply(frame(deltas, player, null), beforeAllPresent(),
                        List.of(shared));
        assertEquals(after, result.get(ComponentKind.CHUNK).stateHash());
    }

    @Test
    void resultMapIsImmutable() throws ProtocolException {
        List<ComponentDelta> deltas = List.of(
                unchanged(ComponentKind.CHUNK, HASH_A),
                unchanged(ComponentKind.ENTITY, HASH_B),
                unchanged(ComponentKind.POI, HASH_C));
        Map<ComponentKind, ComponentData> result =
                FrameDeltaApplier.apply(frame(deltas, null, null), beforeAllPresent(), List.of());
        assertThrows(UnsupportedOperationException.class,
                () -> result.put(ComponentKind.CHUNK, beforeAllPresent().get(ComponentKind.CHUNK)));
    }

    @Test
    void componentPayloadIsDefensivelyCopied() throws ProtocolException {
        byte[] payload = "entity-data".getBytes(StandardCharsets.UTF_8);
        byte[] expected = payload.clone();
        String after = SnapshotHash.sha256("after");
        List<ComponentDelta> deltas = List.of(
                unchanged(ComponentKind.CHUNK, HASH_A),
                changedPresent(ComponentKind.ENTITY, HASH_B, after, payload, 0),
                unchanged(ComponentKind.POI, HASH_C));
        Map<ComponentKind, ComponentData> result =
                FrameDeltaApplier.apply(frame(deltas, null, null), beforeAllPresent(),
                        List.of(payload));

        payload[0] = (byte) 0xFF;
        assertArrayEquals(expected, result.get(ComponentKind.ENTITY).payload());

        byte[] exposed = result.get(ComponentKind.ENTITY).payload();
        assertNotSame(expected, exposed);
        exposed[0] = (byte) 0x00;
        assertArrayEquals(expected, result.get(ComponentKind.ENTITY).payload());
    }

    @Test
    void rejectsUnreferencedPayloadEvenWithPlayerPresent() {
        byte[] effectPayload = "effect-data".getBytes(StandardCharsets.UTF_8);
        byte[] stray = "stray".getBytes(StandardCharsets.UTF_8);
        ClientEffectBatch effects = new ClientEffectBatch(List.of(
                new ClientEffectBatch.ClientEffect(
                        "particle",
                        UUID.fromString("00000000-0000-0000-0000-000000000091"),
                        0L, 64L, 0L,
                        SnapshotHash.sha256(effectPayload),
                        0,
                        effectPayload.length)));
        List<ComponentDelta> deltas = List.of(
                unchanged(ComponentKind.CHUNK, HASH_A),
                unchanged(ComponentKind.ENTITY, HASH_B),
                unchanged(ComponentKind.POI, HASH_C));
        assertThrows(ProtocolException.class,
                () -> FrameDeltaApplier.apply(frame(deltas, null, effects), beforeAllPresent(),
                        List.of(effectPayload, stray)));
    }
}