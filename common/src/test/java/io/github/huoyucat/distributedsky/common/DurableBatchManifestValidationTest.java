package io.github.huoyucat.distributedsky.common;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DurableBatchManifestValidationTest {

    private static final String HASH =
            "cf45448965c7c9754ed5e1f74c79c4cd112ebee7d505673ea2bc3ca21953b905";
    private static final UUID BATCH = UUID.randomUUID();
    private static final UUID WORLD = UUID.randomUUID();
    private static final UUID SNAPSHOT = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-07-31T00:00:00Z");

    private static DurablePayloadRef payload(int index, String path) {
        return new DurablePayloadRef(path, HASH, 1L, index);
    }

    private static DurableFrameRef frame(int i, long baseRevision, long startTick) {
        return new DurableFrameRef(
                UUID.randomUUID(),
                baseRevision + i + 1,
                new TickRange(startTick + i, startTick + i + 1),
                HASH,
                "frames/frame-" + i + ".json",
                HASH,
                1L,
                List.of(payload(0, "world/world-" + i + ".bin")),
                List.of(payload(1, "players/player-" + i + ".bin")));
    }

    private static DurableBatchManifest manifest(List<DurableFrameRef> frames) {
        long baseRevision = 1L;
        long startTick = 0L;
        return new DurableBatchManifest(
                ProtocolConstants.PROTOCOL_VERSION,
                BATCH,
                WORLD,
                "shard-1",
                SNAPSHOT,
                baseRevision,
                baseRevision + frames.size(),
                startTick,
                startTick + frames.size(),
                HASH,
                frames,
                NOW,
                HASH);
    }

    private static DurableBatchManifest oneFrameManifest() {
        return manifest(List.of(frame(0, 1L, 0L)));
    }

    private static List<DurableFrameRef> tenFrames() {
        List<DurableFrameRef> frames = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            frames.add(frame(i, 1L, 0L));
        }
        return frames;
    }

    @Test
    void acceptsOneFrame() {
        DurableBatchManifest m = oneFrameManifest();
        assertEquals(1, m.frames().size());
        assertEquals(1L + 1, m.endRevision());
        assertEquals(0L + 1, m.endTick());
    }

    @Test
    void acceptsTenFrames() {
        DurableBatchManifest m = manifest(tenFrames());
        assertEquals(10, m.frames().size());
        assertEquals(1L + 10, m.endRevision());
        assertEquals(0L + 10, m.endTick());
    }

    @Test
    void defensiveCopiesFrames() {
        List<DurableFrameRef> source = new ArrayList<>(tenFrames());
        DurableBatchManifest m = manifest(source);
        source.add(frame(99, 1L, 0L));
        assertEquals(10, m.frames().size());
        assertNotSame(source, m.frames());
    }

    @Test
    void rejectsZeroFrames() {
        assertThrows(IllegalArgumentException.class, () -> manifest(List.of()));
    }

    @Test
    void rejectsElevenFrames() {
        List<DurableFrameRef> frames = tenFrames();
        frames.add(frame(0, 1L, 0L));
        assertThrows(IllegalArgumentException.class, () -> manifest(frames));
    }

    @Test
    void rejectsBadProtocolVersion() {
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> new DurableBatchManifest(
                        ProtocolConstants.PROTOCOL_VERSION + 1,
                        BATCH, WORLD, "shard-1", SNAPSHOT,
                        1L, 2L, 0L, 1L, HASH,
                        List.of(frame(0, 1L, 0L)), NOW, HASH));
        assertTrue(ex.getMessage().contains("protocolVersion"));
    }

    @Test
    void rejectsNullBatchId() {
        assertThrows(NullPointerException.class,
                () -> new DurableBatchManifest(
                        ProtocolConstants.PROTOCOL_VERSION,
                        null, WORLD, "shard-1", SNAPSHOT,
                        1L, 2L, 0L, 1L, HASH,
                        List.of(frame(0, 1L, 0L)), NOW, HASH));
    }

    @Test
    void rejectsNullWorldId() {
        assertThrows(NullPointerException.class,
                () -> new DurableBatchManifest(
                        ProtocolConstants.PROTOCOL_VERSION,
                        BATCH, null, "shard-1", SNAPSHOT,
                        1L, 2L, 0L, 1L, HASH,
                        List.of(frame(0, 1L, 0L)), NOW, HASH));
    }

    @Test
    void rejectsNullBaseSnapshotId() {
        assertThrows(NullPointerException.class,
                () -> new DurableBatchManifest(
                        ProtocolConstants.PROTOCOL_VERSION,
                        BATCH, WORLD, "shard-1", null,
                        1L, 2L, 0L, 1L, HASH,
                        List.of(frame(0, 1L, 0L)), NOW, HASH));
    }

    @Test
    void rejectsNullCreatedAt() {
        assertThrows(NullPointerException.class,
                () -> new DurableBatchManifest(
                        ProtocolConstants.PROTOCOL_VERSION,
                        BATCH, WORLD, "shard-1", SNAPSHOT,
                        1L, 2L, 0L, 1L, HASH,
                        List.of(frame(0, 1L, 0L)), null, HASH));
    }

    @Test
    void rejectsBadShardId() {
        assertThrows(IllegalArgumentException.class,
                () -> new DurableBatchManifest(
                        ProtocolConstants.PROTOCOL_VERSION,
                        BATCH, WORLD, "SHARD", SNAPSHOT,
                        1L, 2L, 0L, 1L, HASH,
                        List.of(frame(0, 1L, 0L)), NOW, HASH));
    }

    @Test
    void rejectsBaseRevisionBelowOne() {
        long base = 0L;
        assertThrows(IllegalArgumentException.class,
                () -> new DurableBatchManifest(
                        ProtocolConstants.PROTOCOL_VERSION,
                        BATCH, WORLD, "shard-1", SNAPSHOT,
                        base, base + 1, 0L, 1L, HASH,
                        List.of(frame(0, base, 0L)), NOW, HASH));
    }

    @Test
    void rejectsWrongEndRevision() {
        assertThrows(IllegalArgumentException.class,
                () -> new DurableBatchManifest(
                        ProtocolConstants.PROTOCOL_VERSION,
                        BATCH, WORLD, "shard-1", SNAPSHOT,
                        1L, 999L, 0L, 1L, HASH,
                        List.of(frame(0, 1L, 0L)), NOW, HASH));
    }

    @Test
    void rejectsWrongEndTick() {
        assertThrows(IllegalArgumentException.class,
                () -> new DurableBatchManifest(
                        ProtocolConstants.PROTOCOL_VERSION,
                        BATCH, WORLD, "shard-1", SNAPSHOT,
                        1L, 2L, 0L, 999L, HASH,
                        List.of(frame(0, 1L, 0L)), NOW, HASH));
    }

    @Test
    void rejectsNegativeStartTick() {
        long startTick = -1L;
        assertThrows(IllegalArgumentException.class,
                () -> new DurableBatchManifest(
                        ProtocolConstants.PROTOCOL_VERSION,
                        BATCH, WORLD, "shard-1", SNAPSHOT,
                        1L, 2L, startTick, startTick + 1, HASH,
                        List.of(frame(0, 1L, startTick)), NOW, HASH));
    }

    @Test
    void rejectsFrameStateRevisionGap() {
        DurableFrameRef bad = new DurableFrameRef(
                UUID.randomUUID(),
                99L,
                new TickRange(0L, 1L),
                HASH,
                "frames/frame-x.json",
                HASH,
                1L,
                List.of(),
                List.of());
        assertThrows(IllegalArgumentException.class,
                () -> new DurableBatchManifest(
                        ProtocolConstants.PROTOCOL_VERSION,
                        BATCH, WORLD, "shard-1", SNAPSHOT,
                        1L, 2L, 0L, 1L, HASH,
                        List.of(bad), NOW, HASH));
    }

    @Test
    void rejectsFrameTickRangeGap() {
        DurableFrameRef bad = new DurableFrameRef(
                UUID.randomUUID(),
                2L,
                new TickRange(5L, 6L),
                HASH,
                "frames/frame-x.json",
                HASH,
                1L,
                List.of(),
                List.of());
        assertThrows(IllegalArgumentException.class,
                () -> new DurableBatchManifest(
                        ProtocolConstants.PROTOCOL_VERSION,
                        BATCH, WORLD, "shard-1", SNAPSHOT,
                        1L, 2L, 0L, 1L, HASH,
                        List.of(bad), NOW, HASH));
    }

    @Test
    void rejectsDuplicateFrameId() {
        UUID id = UUID.randomUUID();
        DurableFrameRef a = new DurableFrameRef(
                id, 2L, new TickRange(0L, 1L), HASH,
                "frames/frame-0.json", HASH, 1L,
                List.of(payload(0, "world/w0.bin")), List.of());
        DurableFrameRef b = new DurableFrameRef(
                id, 3L, new TickRange(1L, 2L), HASH,
                "frames/frame-1.json", HASH, 1L,
                List.of(payload(0, "world/w1.bin")), List.of());
        assertThrows(IllegalArgumentException.class,
                () -> new DurableBatchManifest(
                        ProtocolConstants.PROTOCOL_VERSION,
                        BATCH, WORLD, "shard-1", SNAPSHOT,
                        1L, 3L, 0L, 2L, HASH,
                        List.of(a, b), NOW, HASH));
    }

    @Test
    void rejectsDuplicateMetadataPathAcrossFrames() {
        DurableFrameRef a = new DurableFrameRef(
                UUID.randomUUID(), 2L, new TickRange(0L, 1L), HASH,
                "frames/shared.json", HASH, 1L,
                List.of(payload(0, "world/w0.bin")), List.of());
        DurableFrameRef b = new DurableFrameRef(
                UUID.randomUUID(), 3L, new TickRange(1L, 2L), HASH,
                "frames/shared.json", HASH, 1L,
                List.of(payload(0, "world/w1.bin")), List.of());
        assertThrows(IllegalArgumentException.class,
                () -> new DurableBatchManifest(
                        ProtocolConstants.PROTOCOL_VERSION,
                        BATCH, WORLD, "shard-1", SNAPSHOT,
                        1L, 3L, 0L, 2L, HASH,
                        List.of(a, b), NOW, HASH));
    }

    @Test
    void rejectsPayloadPathCollisionAcrossFrames() {
        DurableFrameRef a = new DurableFrameRef(
                UUID.randomUUID(), 2L, new TickRange(0L, 1L), HASH,
                "frames/frame-0.json", HASH, 1L,
                List.of(payload(0, "world/shared.bin")), List.of());
        DurableFrameRef b = new DurableFrameRef(
                UUID.randomUUID(), 3L, new TickRange(1L, 2L), HASH,
                "frames/frame-1.json", HASH, 1L,
                List.of(payload(0, "world/shared.bin")), List.of());
        assertThrows(IllegalArgumentException.class,
                () -> new DurableBatchManifest(
                        ProtocolConstants.PROTOCOL_VERSION,
                        BATCH, WORLD, "shard-1", SNAPSHOT,
                        1L, 3L, 0L, 2L, HASH,
                        List.of(a, b), NOW, HASH));
    }

    @Test
    void rejectsMetadataPathCollidingWithPayload() {
        DurableFrameRef a = new DurableFrameRef(
                UUID.randomUUID(), 2L, new TickRange(0L, 1L), HASH,
                "data/x.json", HASH, 1L,
                List.of(payload(0, "data/x.json")),
                List.of());
        assertThrows(IllegalArgumentException.class,
                () -> new DurableBatchManifest(
                        ProtocolConstants.PROTOCOL_VERSION,
                        BATCH, WORLD, "shard-1", SNAPSHOT,
                        1L, 2L, 0L, 1L, HASH,
                        List.of(a), NOW, HASH));
    }

    @Test
    void rejectsBadPreviousBatchHash() {
        assertThrows(IllegalArgumentException.class,
                () -> new DurableBatchManifest(
                        ProtocolConstants.PROTOCOL_VERSION,
                        BATCH, WORLD, "shard-1", SNAPSHOT,
                        1L, 2L, 0L, 1L, "not-a-hash",
                        List.of(frame(0, 1L, 0L)), NOW, HASH));
    }

    @Test
    void rejectsBadManifestHash() {
        assertThrows(IllegalArgumentException.class,
                () -> new DurableBatchManifest(
                        ProtocolConstants.PROTOCOL_VERSION,
                        BATCH, WORLD, "shard-1", SNAPSHOT,
                        1L, 2L, 0L, 1L, HASH,
                        List.of(frame(0, 1L, 0L)), NOW, "not-a-hash"));
    }

    @Test
    void rejectsNullFrames() {
        assertThrows(NullPointerException.class,
                () -> new DurableBatchManifest(
                        ProtocolConstants.PROTOCOL_VERSION,
                        BATCH, WORLD, "shard-1", SNAPSHOT,
                        1L, 2L, 0L, 1L, HASH,
                        null, NOW, HASH));
    }

    @Test
    void payloadBytesSumsAcrossFrames() {
        DurableFrameRef f0 = new DurableFrameRef(
                UUID.randomUUID(), 2L, new TickRange(0L, 1L), HASH,
                "frames/frame-0.json", HASH, 1L,
                List.of(new DurablePayloadRef("world/w0.bin", HASH, 100L, 0)),
                List.of(new DurablePayloadRef("players/p0.bin", HASH, 50L, 1)));
        DurableFrameRef f1 = new DurableFrameRef(
                UUID.randomUUID(), 3L, new TickRange(1L, 2L), HASH,
                "frames/frame-1.json", HASH, 1L,
                List.of(new DurablePayloadRef("world/w1.bin", HASH, 200L, 0)),
                List.of());
        DurableBatchManifest m = new DurableBatchManifest(
                ProtocolConstants.PROTOCOL_VERSION,
                BATCH, WORLD, "shard-1", SNAPSHOT,
                1L, 3L, 0L, 2L, HASH,
                List.of(f0, f1), NOW, HASH);
        assertEquals(350L, m.payloadBytes());
    }

    @Test
    void constantsHaveExpectedValues() {
        assertEquals(10, ProtocolConstants.JOURNAL_BATCH_TICKS);
        assertEquals(4L * 1024L * 1024L, ProtocolConstants.JOURNAL_BATCH_BYTES);
        assertEquals(12000, ProtocolConstants.SNAPSHOT_FRAME_INTERVAL);
    }
}