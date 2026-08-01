package io.github.huoyucat.distributedsky.central;

import io.github.huoyucat.distributedsky.common.DurableBatchManifest;
import io.github.huoyucat.distributedsky.common.DurableFrameRef;
import io.github.huoyucat.distributedsky.common.ProtocolConstants;
import io.github.huoyucat.distributedsky.common.SnapshotHash;
import io.github.huoyucat.distributedsky.common.TickRange;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class JournalHeadTest {

    private static final UUID WORLD = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID WORLD2 = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final UUID BASE = UUID.fromString("00000000-0000-0000-0000-000000000003");
    private static final UUID BASE2 = UUID.fromString("00000000-0000-0000-0000-000000000004");
    private static final UUID BATCH = UUID.fromString("00000000-0000-0000-0000-000000000005");
    private static final String SHARD = "shard_a";
    private static final String SHARD2 = "shard_b";
    private static final String ABSENT = ProtocolConstants.ABSENT_HASH;
    private static final String HASH = SnapshotHash.sha256("journal-head-present-hash");
    private static final String HASH2 = SnapshotHash.sha256("journal-head-other-hash");
    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
    private static final Instant NOW2 = Instant.parse("2026-01-02T00:00:00Z");

    @Test
    void genesisProducesEmptyHead() {
        JournalHead g = JournalHead.genesis(WORLD, SHARD, BASE, 1L, 0L, NOW);
        assertEquals(ProtocolConstants.PROTOCOL_VERSION, g.protocolVersion());
        assertEquals(WORLD, g.worldId());
        assertEquals(SHARD, g.shardId());
        assertEquals(BASE, g.baseSnapshotId());
        assertEquals(1L, g.durableRevision());
        assertEquals(0L, g.durableTick());
        assertNull(g.lastBatchId());
        assertEquals(ABSENT, g.lastBatchHash());
        assertEquals(0L, g.batchCount());
        assertEquals(0L, g.journalBytes());
        assertEquals(NOW, g.updatedAt());
    }

    @Test
    void advanceProducesNextHead() throws Exception {
        JournalHead g = JournalHead.genesis(WORLD, SHARD, BASE, 1L, 0L, NOW);
        DurableBatchManifest m = oneFrameManifest(WORLD, SHARD, BASE, 1L, 0L, ABSENT, BATCH);
        JournalHead next = g.advance(m, 100L, NOW2);
        assertEquals(ProtocolConstants.PROTOCOL_VERSION, next.protocolVersion());
        assertEquals(WORLD, next.worldId());
        assertEquals(SHARD, next.shardId());
        assertEquals(BASE, next.baseSnapshotId());
        assertEquals(2L, next.durableRevision());
        assertEquals(1L, next.durableTick());
        assertEquals(BATCH, next.lastBatchId());
        assertEquals(m.manifestHash(), next.lastBatchHash());
        assertEquals(1L, next.batchCount());
        assertEquals(100L, next.journalBytes());
        assertEquals(NOW2, next.updatedAt());
    }

    @Test
    void advanceAccumulatesAcrossBatches() throws Exception {
        JournalHead g = JournalHead.genesis(WORLD, SHARD, BASE, 1L, 0L, NOW);
        DurableBatchManifest m1 = oneFrameManifest(WORLD, SHARD, BASE, 1L, 0L, ABSENT, BATCH);
        JournalHead h1 = g.advance(m1, 100L, NOW);
        DurableBatchManifest m2 = oneFrameManifest(WORLD, SHARD, BASE, 2L, 1L, m1.manifestHash(),
                UUID.fromString("00000000-0000-0000-0000-000000000006"));
        JournalHead h2 = h1.advance(m2, 64L, NOW2);
        assertEquals(3L, h2.durableRevision());
        assertEquals(2L, h2.durableTick());
        assertEquals(2L, h2.batchCount());
        assertEquals(164L, h2.journalBytes());
        assertEquals(m2.manifestHash(), h2.lastBatchHash());
    }

    @Test
    void advanceRejectsWorldMismatch() throws Exception {
        JournalHead g = JournalHead.genesis(WORLD, SHARD, BASE, 1L, 0L, NOW);
        DurableBatchManifest m = oneFrameManifest(WORLD2, SHARD, BASE, 1L, 0L, ABSENT, BATCH);
        assertThrows(IllegalArgumentException.class, () -> g.advance(m, 100L, NOW2));
    }

    @Test
    void advanceRejectsShardMismatch() throws Exception {
        JournalHead g = JournalHead.genesis(WORLD, SHARD, BASE, 1L, 0L, NOW);
        DurableBatchManifest m = oneFrameManifest(WORLD, SHARD2, BASE, 1L, 0L, ABSENT, BATCH);
        assertThrows(IllegalArgumentException.class, () -> g.advance(m, 100L, NOW2));
    }

    @Test
    void advanceRejectsBaseSnapshotMismatch() throws Exception {
        JournalHead g = JournalHead.genesis(WORLD, SHARD, BASE, 1L, 0L, NOW);
        DurableBatchManifest m = oneFrameManifest(WORLD, SHARD, BASE2, 1L, 0L, ABSENT, BATCH);
        assertThrows(IllegalArgumentException.class, () -> g.advance(m, 100L, NOW2));
    }

    @Test
    void advanceRejectsBaseRevisionMismatch() throws Exception {
        JournalHead g = JournalHead.genesis(WORLD, SHARD, BASE, 1L, 0L, NOW);
        DurableBatchManifest m = oneFrameManifest(WORLD, SHARD, BASE, 2L, 0L, ABSENT, BATCH);
        assertThrows(IllegalArgumentException.class, () -> g.advance(m, 100L, NOW2));
    }

    @Test
    void advanceRejectsStartTickMismatch() throws Exception {
        JournalHead g = JournalHead.genesis(WORLD, SHARD, BASE, 1L, 0L, NOW);
        DurableBatchManifest m = oneFrameManifest(WORLD, SHARD, BASE, 1L, 5L, ABSENT, BATCH);
        assertThrows(IllegalArgumentException.class, () -> g.advance(m, 100L, NOW2));
    }

    @Test
    void advanceRejectsPreviousBatchHashMismatch() throws Exception {
        JournalHead g = JournalHead.genesis(WORLD, SHARD, BASE, 1L, 0L, NOW);
        DurableBatchManifest m = oneFrameManifest(WORLD, SHARD, BASE, 1L, 0L, HASH2, BATCH);
        assertThrows(IllegalArgumentException.class, () -> g.advance(m, 100L, NOW2));
    }

    @Test
    void advanceRejectsUnverifiedManifestHash() throws Exception {
        JournalHead g = JournalHead.genesis(WORLD, SHARD, BASE, 1L, 0L, NOW);
        DurableFrameRef frame = oneFrame(WORLD, 1L, 0L);
        DurableBatchManifest raw = new DurableBatchManifest(
                ProtocolConstants.PROTOCOL_VERSION, BATCH, WORLD, SHARD, BASE,
                1L, 2L, 0L, 1L, ABSENT, List.of(frame), NOW, HASH2);
        assertThrows(IllegalArgumentException.class, () -> g.advance(raw, 100L, NOW2));
    }

    @Test
    void advanceRejectsZeroOrNegativePublishedBytes() throws Exception {
        JournalHead g = JournalHead.genesis(WORLD, SHARD, BASE, 1L, 0L, NOW);
        DurableBatchManifest m = oneFrameManifest(WORLD, SHARD, BASE, 1L, 0L, ABSENT, BATCH);
        assertThrows(IllegalArgumentException.class, () -> g.advance(m, 0L, NOW2));
        assertThrows(IllegalArgumentException.class, () -> g.advance(m, -1L, NOW2));
    }

    @Test
    void advanceRejectsBatchCountOverflow() throws Exception {
        JournalHead big = new JournalHead(
                ProtocolConstants.PROTOCOL_VERSION, WORLD, SHARD, BASE, 1L, 0L,
                BATCH, HASH, Long.MAX_VALUE, 0L, NOW);
        DurableBatchManifest m = oneFrameManifest(WORLD, SHARD, BASE, 1L, 0L, HASH, BATCH);
        assertThrows(ArithmeticException.class, () -> big.advance(m, 1L, NOW2));
    }

    @Test
    void advanceRejectsJournalBytesOverflow() throws Exception {
        JournalHead big = new JournalHead(
                ProtocolConstants.PROTOCOL_VERSION, WORLD, SHARD, BASE, 1L, 0L,
                BATCH, HASH, 1L, Long.MAX_VALUE - 10L, NOW);
        DurableBatchManifest m = oneFrameManifest(WORLD, SHARD, BASE, 1L, 0L, HASH, BATCH);
        assertThrows(ArithmeticException.class, () -> big.advance(m, 100L, NOW2));
    }

    @Test
    void rejectsWrongProtocolVersion() {
        assertThrows(IllegalArgumentException.class, () ->
                new JournalHead(2, WORLD, SHARD, BASE, 1L, 0L, null, ABSENT, 0L, 0L, NOW));
    }

    @Test
    void rejectsNullWorldId() {
        assertThrows(NullPointerException.class, () ->
                new JournalHead(ProtocolConstants.PROTOCOL_VERSION, null, SHARD, BASE, 1L, 0L,
                        null, ABSENT, 0L, 0L, NOW));
    }

    @Test
    void rejectsNullBaseSnapshotId() {
        assertThrows(NullPointerException.class, () ->
                new JournalHead(ProtocolConstants.PROTOCOL_VERSION, WORLD, SHARD, null, 1L, 0L,
                        null, ABSENT, 0L, 0L, NOW));
    }

    @Test
    void rejectsNullLastBatchHash() {
        assertThrows(NullPointerException.class, () ->
                new JournalHead(ProtocolConstants.PROTOCOL_VERSION, WORLD, SHARD, BASE, 1L, 0L,
                        null, null, 0L, 0L, NOW));
    }

    @Test
    void rejectsNullUpdatedAt() {
        assertThrows(NullPointerException.class, () ->
                new JournalHead(ProtocolConstants.PROTOCOL_VERSION, WORLD, SHARD, BASE, 1L, 0L,
                        null, ABSENT, 0L, 0L, null));
    }

    @Test
    void rejectsInvalidShardId() {
        assertThrows(IllegalArgumentException.class, () ->
                new JournalHead(ProtocolConstants.PROTOCOL_VERSION, WORLD, "Bad!", BASE, 1L, 0L,
                        null, ABSENT, 0L, 0L, NOW));
    }

    @Test
    void rejectsRevisionBelowOne() {
        assertThrows(IllegalArgumentException.class, () ->
                new JournalHead(ProtocolConstants.PROTOCOL_VERSION, WORLD, SHARD, BASE, 0L, 0L,
                        null, ABSENT, 0L, 0L, NOW));
    }

    @Test
    void rejectsNegativeTick() {
        assertThrows(IllegalArgumentException.class, () ->
                new JournalHead(ProtocolConstants.PROTOCOL_VERSION, WORLD, SHARD, BASE, 1L, -1L,
                        null, ABSENT, 0L, 0L, NOW));
    }

    @Test
    void rejectsNegativeBatchCount() {
        assertThrows(IllegalArgumentException.class, () ->
                new JournalHead(ProtocolConstants.PROTOCOL_VERSION, WORLD, SHARD, BASE, 1L, 0L,
                        null, ABSENT, -1L, 0L, NOW));
    }

    @Test
    void rejectsNegativeJournalBytes() {
        assertThrows(IllegalArgumentException.class, () ->
                new JournalHead(ProtocolConstants.PROTOCOL_VERSION, WORLD, SHARD, BASE, 1L, 0L,
                        null, ABSENT, 0L, -1L, NOW));
    }

    @Test
    void rejectsNonSha256LastBatchHash() {
        assertThrows(IllegalArgumentException.class, () ->
                new JournalHead(ProtocolConstants.PROTOCOL_VERSION, WORLD, SHARD, BASE, 1L, 0L,
                        null, "not-a-hash", 0L, 0L, NOW));
    }

    @Test
    void rejectsZeroBatchCountWithNonNullLastBatchId() {
        assertThrows(IllegalArgumentException.class, () ->
                new JournalHead(ProtocolConstants.PROTOCOL_VERSION, WORLD, SHARD, BASE, 1L, 0L,
                        BATCH, ABSENT, 0L, 0L, NOW));
    }

    @Test
    void rejectsZeroBatchCountWithNonAbsentHash() {
        assertThrows(IllegalArgumentException.class, () ->
                new JournalHead(ProtocolConstants.PROTOCOL_VERSION, WORLD, SHARD, BASE, 1L, 0L,
                        null, HASH, 0L, 0L, NOW));
    }

    @Test
    void rejectsZeroBatchCountWithNonZeroJournalBytes() {
        assertThrows(IllegalArgumentException.class, () ->
                new JournalHead(ProtocolConstants.PROTOCOL_VERSION, WORLD, SHARD, BASE, 1L, 0L,
                        null, ABSENT, 0L, 5L, NOW));
    }

    @Test
    void rejectsPositiveBatchCountWithNullLastBatchId() {
        assertThrows(NullPointerException.class, () ->
                new JournalHead(ProtocolConstants.PROTOCOL_VERSION, WORLD, SHARD, BASE, 1L, 0L,
                        null, HASH, 1L, 10L, NOW));
    }

    @Test
    void rejectsPositiveBatchCountWithAbsentHash() {
        assertThrows(IllegalArgumentException.class, () ->
                new JournalHead(ProtocolConstants.PROTOCOL_VERSION, WORLD, SHARD, BASE, 1L, 0L,
                        BATCH, ABSENT, 1L, 10L, NOW));
    }

    private static DurableBatchManifest oneFrameManifest(UUID worldId, String shardId,
                                                        UUID baseSnapshotId, long baseRevision,
                                                        long startTick, String previousBatchHash,
                                                        UUID batchId) throws Exception {
        DurableFrameRef frame = oneFrame(worldId, baseRevision, startTick);
        DurableBatchManifest raw = new DurableBatchManifest(
                ProtocolConstants.PROTOCOL_VERSION, batchId, worldId, shardId, baseSnapshotId,
                baseRevision, baseRevision + 1L, startTick, startTick + 1L,
                previousBatchHash, List.of(frame), NOW, ABSENT);
        return raw.withComputedHash();
    }

    private static DurableFrameRef oneFrame(
            UUID worldId, long baseRevision, long startTick) {
        return new DurableFrameRef(
                UUID.randomUUID(),
                Math.addExact(baseRevision, 1L),
                new TickRange(startTick, Math.addExact(startTick, 1L)),
                HASH,
                "frames/" + worldId + "/f0.json",
                HASH,
                1L,
                List.of(),
                List.of());
    }
}
