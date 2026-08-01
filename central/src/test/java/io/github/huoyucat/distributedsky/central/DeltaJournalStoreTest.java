package io.github.huoyucat.distributedsky.central;

import io.github.huoyucat.distributedsky.common.DurableBatchManifest;
import io.github.huoyucat.distributedsky.common.DurableFrameRef;
import io.github.huoyucat.distributedsky.common.DurablePayloadRef;
import io.github.huoyucat.distributedsky.common.JsonCodec;
import io.github.huoyucat.distributedsky.common.ProtocolConstants;
import io.github.huoyucat.distributedsky.common.ProtocolException;
import io.github.huoyucat.distributedsky.common.SnapshotHash;
import io.github.huoyucat.distributedsky.common.TickRange;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class DeltaJournalStoreTest {

    private static final UUID WORLD = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID WORLD2 = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final UUID BASE = UUID.fromString("00000000-0000-0000-0000-000000000003");
    private static final UUID BASE2 = UUID.fromString("00000000-0000-0000-0000-000000000004");
    private static final String SHARD = "shard_a";
    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
    private static final Instant NOW2 = Instant.parse("2026-01-02T00:00:00Z");
    private static final String ABSENT = ProtocolConstants.ABSENT_HASH;

    private record Batch(DurableBatchManifest manifest, Map<String, byte[]> files) {
    }

    private static JournalHead genesis() {
        return JournalHead.genesis(WORLD, SHARD, BASE, 1L, 0L, NOW);
    }

    private static DurablePayloadRef payloadRef(String relativePath, byte[] bytes, int index) {
        return new DurablePayloadRef(relativePath, SnapshotHash.sha256(bytes),
                bytes.length, index);
    }

    private static Batch makeBatch(UUID batchId, long baseRevision, long startTick,
                                   String previousBatchHash) {
        byte[] metadata = "{\"frame\":0}".getBytes(StandardCharsets.UTF_8);
        byte[] worldBytes = ("world-" + batchId).getBytes(StandardCharsets.UTF_8);
        byte[] playerBytes = ("player-" + batchId).getBytes(StandardCharsets.UTF_8);

        DurablePayloadRef worldRef = payloadRef(
                "world/" + batchId + "/w0.bin", worldBytes, 0);
        DurablePayloadRef playerRef = payloadRef(
                "players/" + batchId + "/p0.bin", playerBytes, 1);
        String metadataPath = "frames/" + batchId + "/f0.json";

        DurableFrameRef frame = new DurableFrameRef(
                UUID.randomUUID(),
                Math.addExact(baseRevision, 1L),
                new TickRange(startTick, Math.addExact(startTick, 1L)),
                SnapshotHash.sha256("framehash-" + batchId),
                metadataPath,
                SnapshotHash.sha256(metadata),
                metadata.length,
                List.of(worldRef),
                List.of(playerRef));

        DurableBatchManifest raw = new DurableBatchManifest(
                ProtocolConstants.PROTOCOL_VERSION, batchId, WORLD, SHARD, BASE,
                baseRevision, baseRevision + 1L, startTick, startTick + 1L,
                previousBatchHash, List.of(frame), NOW, ABSENT);
        DurableBatchManifest manifest = raw.withComputedHash();

        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put(metadataPath, metadata);
        files.put(worldRef.relativePath(), worldBytes);
        files.put(playerRef.relativePath(), playerBytes);
        return new Batch(manifest, files);
    }

    private static long directoryBytes(Path directory) throws IOException {
        long total = 0L;
        try (var stream = Files.walk(directory)) {
            for (Path entry : stream.toList()) {
                if (Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)) {
                    total += Files.size(entry);
                }
            }
        }
        return total;
    }

    private static void materialize(Path journalRoot, Batch batch) throws IOException {
        Path dir = journalRoot.resolve("batches").resolve(batch.manifest().batchId().toString());
        Files.createDirectories(dir);
        for (var entry : batch.files().entrySet()) {
            Path target = dir;
            for (String segment : entry.getKey().split("/")) {
                target = target.resolve(segment);
            }
            Files.createDirectories(target.getParent());
            Files.write(target, entry.getValue());
        }
        JsonCodec.write(dir.resolve("manifest.json"), batch.manifest());
    }

    @Test
    void initializesGenesisHeadAndIsIdempotent(@TempDir Path root) throws Exception {
        DeltaJournalStore store = new DeltaJournalStore(root);
        JournalHead created = store.initialize(genesis());
        assertEquals(genesis(), created);
        assertEquals(genesis(), store.loadHead());

        assertTrue(Files.isDirectory(root.resolve("batches")));
        assertTrue(Files.isDirectory(root.resolve(".tmp")));

        JournalHead reloaded = store.initialize(genesis());
        assertEquals(genesis(), reloaded);

        JournalHead other = JournalHead.genesis(WORLD2, SHARD, BASE, 1L, 0L, NOW);
        assertThrows(ProtocolException.class, () -> new DeltaJournalStore(root).initialize(other));
    }

    @Test
    void publishWritesBatchAndAdvancesHead(@TempDir Path root) throws Exception {
        DeltaJournalStore store = new DeltaJournalStore(root);
        JournalHead head = store.initialize(genesis());
        UUID batchId = UUID.fromString("00000000-0000-0000-0000-000000000010");
        Batch batch = makeBatch(batchId, 1L, 0L, ABSENT);

        JournalHead next = store.publish(head, batch.manifest(), batch.files(), NOW2);

        assertEquals(1L, next.batchCount());
        assertEquals(batchId, next.lastBatchId());
        assertEquals(batch.manifest().manifestHash(), next.lastBatchHash());
        assertEquals(2L, next.durableRevision());
        assertEquals(1L, next.durableTick());

        Path batchDir = root.resolve("batches").resolve(batchId.toString());
        long expectedBytes = directoryBytes(batchDir);
        assertEquals(expectedBytes, next.journalBytes());

        List<DeltaJournalStore.LoadedBatch> chain = store.loadChain(next);
        assertEquals(1, chain.size());
        assertEquals(batch.manifest(), chain.get(0).manifest());

        JournalHead reloaded = store.loadHead();
        assertEquals(next, reloaded);
    }

    @Test
    void twoBatchesAreChainedAndJournalBytesAccumulate(@TempDir Path root) throws Exception {
        DeltaJournalStore store = new DeltaJournalStore(root);
        JournalHead head = store.initialize(genesis());
        UUID first = UUID.fromString("00000000-0000-0000-0000-000000000020");
        UUID second = UUID.fromString("00000000-0000-0000-0000-000000000021");
        Batch b1 = makeBatch(first, 1L, 0L, ABSENT);
        JournalHead h1 = store.publish(head, b1.manifest(), b1.files(), NOW);
        Batch b2 = makeBatch(second, 2L, 1L, b1.manifest().manifestHash());
        JournalHead h2 = store.publish(h1, b2.manifest(), b2.files(), NOW2);

        assertEquals(2L, h2.batchCount());
        assertEquals(second, h2.lastBatchId());
        assertEquals(3L, h2.durableRevision());
        assertEquals(2L, h2.durableTick());

        long sum = directoryBytes(root.resolve("batches").resolve(first.toString()))
                + directoryBytes(root.resolve("batches").resolve(second.toString()));
        assertEquals(sum, h2.journalBytes());

        List<DeltaJournalStore.LoadedBatch> chain = store.loadChain(h2);
        assertEquals(2, chain.size());
        assertEquals(b1.manifest(), chain.get(0).manifest());
        assertEquals(b2.manifest(), chain.get(1).manifest());
    }

    @Test
    void loadChainForGenesisReturnsEmpty(@TempDir Path root) throws Exception {
        DeltaJournalStore store = new DeltaJournalStore(root);
        JournalHead head = store.initialize(genesis());
        assertTrue(store.loadChain(head).isEmpty());
    }

    @Test
    void rejectsPayloadTampering(@TempDir Path root) throws Exception {
        DeltaJournalStore store = new DeltaJournalStore(root);
        JournalHead head = store.initialize(genesis());
        UUID batchId = UUID.fromString("00000000-0000-0000-0000-000000000030");
        Batch batch = makeBatch(batchId, 1L, 0L, ABSENT);
        JournalHead next = store.publish(head, batch.manifest(), batch.files(), NOW);

        Path payload = root.resolve("batches").resolve(batchId.toString())
                .resolve("world").resolve(batchId.toString()).resolve("w0.bin");
        Files.write(payload, "tampered".getBytes(StandardCharsets.UTF_8));

        assertThrows(ProtocolException.class, () -> store.loadChain(next));
        assertThrows(ProtocolException.class,
                () -> store.publish(head, batch.manifest(), batch.files(), NOW2));
    }

    @Test
    void rejectsMetadataTampering(@TempDir Path root) throws Exception {
        DeltaJournalStore store = new DeltaJournalStore(root);
        JournalHead head = store.initialize(genesis());
        UUID batchId = UUID.fromString("00000000-0000-0000-0000-000000000031");
        Batch batch = makeBatch(batchId, 1L, 0L, ABSENT);
        JournalHead next = store.publish(head, batch.manifest(), batch.files(), NOW);

        Path metadata = root.resolve("batches").resolve(batchId.toString())
                .resolve("frames").resolve(batchId.toString()).resolve("f0.json");
        Files.write(metadata, "{\"x\":9}".getBytes(StandardCharsets.UTF_8));

        assertThrows(ProtocolException.class, () -> store.loadChain(next));
    }

    @Test
    void rejectsUnknownFileInBatch(@TempDir Path root) throws Exception {
        DeltaJournalStore store = new DeltaJournalStore(root);
        JournalHead head = store.initialize(genesis());
        UUID batchId = UUID.fromString("00000000-0000-0000-0000-000000000032");
        Batch batch = makeBatch(batchId, 1L, 0L, ABSENT);
        JournalHead next = store.publish(head, batch.manifest(), batch.files(), NOW);

        Files.write(root.resolve("batches").resolve(batchId.toString()).resolve("stranger.bin"),
                new byte[]{9});

        assertThrows(ProtocolException.class, () -> store.loadChain(next));
    }

    @Test
    void rejectsMissingFileInBatch(@TempDir Path root) throws Exception {
        DeltaJournalStore store = new DeltaJournalStore(root);
        JournalHead head = store.initialize(genesis());
        UUID batchId = UUID.fromString("00000000-0000-0000-0000-000000000033");
        Batch batch = makeBatch(batchId, 1L, 0L, ABSENT);
        JournalHead next = store.publish(head, batch.manifest(), batch.files(), NOW);

        Path payload = root.resolve("batches").resolve(batchId.toString())
                .resolve("players").resolve(batchId.toString()).resolve("p0.bin");
        Files.delete(payload);

        assertThrows(ProtocolException.class, () -> store.loadChain(next));
    }

    @Test
    void rejectsSymbolicLinksInBatch(@TempDir Path root) throws Exception {
        DeltaJournalStore store = new DeltaJournalStore(root);
        JournalHead head = store.initialize(genesis());
        UUID batchId = UUID.fromString("00000000-0000-0000-0000-000000000034");
        Batch batch = makeBatch(batchId, 1L, 0L, ABSENT);
        JournalHead next = store.publish(head, batch.manifest(), batch.files(), NOW);

        Path payload = root.resolve("batches").resolve(batchId.toString())
                .resolve("world").resolve(batchId.toString()).resolve("w0.bin");
        byte[] original = Files.readAllBytes(payload);
        Files.delete(payload);
        Path outside = root.resolve("outside.bin");
        Files.write(outside, original);
        try {
            Files.createSymbolicLink(payload, outside);
        } catch (IOException unsupported) {
            assumeTrue(false, "symbolic links not supported");
        }

        assertThrows(ProtocolException.class, () -> store.loadChain(next));
    }

    @Test
    void rejectsWrongPreviousBatchHashOrBase(@TempDir Path root) throws Exception {
        DeltaJournalStore store = new DeltaJournalStore(root);
        JournalHead head = store.initialize(genesis());
        UUID batchId = UUID.fromString("00000000-0000-0000-0000-000000000035");

        Batch wrongPrev = makeBatch(batchId, 1L, 0L, SnapshotHash.sha256("not-absent"));
        assertThrows(ProtocolException.class,
                () -> store.publish(head, wrongPrev.manifest(), wrongPrev.files(), NOW));

        Batch wrongBase = makeBatch(UUID.fromString("00000000-0000-0000-0000-000000000036"),
                5L, 0L, ABSENT);
        assertThrows(ProtocolException.class,
                () -> store.publish(head, wrongBase.manifest(), wrongBase.files(), NOW));
    }

    @Test
    void rejectsFileMapMismatches(@TempDir Path root) throws Exception {
        DeltaJournalStore store = new DeltaJournalStore(root);
        JournalHead head = store.initialize(genesis());
        UUID batchId = UUID.fromString("00000000-0000-0000-0000-000000000037");
        Batch batch = makeBatch(batchId, 1L, 0L, ABSENT);

        Map<String, byte[]> missing = new LinkedHashMap<>(batch.files());
        missing.remove(missing.keySet().iterator().next());
        assertThrows(ProtocolException.class,
                () -> store.publish(head, batch.manifest(), missing, NOW));

        Map<String, byte[]> extra = new LinkedHashMap<>(batch.files());
        extra.put("world/extra.bin", new byte[]{1});
        assertThrows(ProtocolException.class,
                () -> store.publish(head, batch.manifest(), extra, NOW));

        Map<String, byte[]> tampered = new LinkedHashMap<>(batch.files());
        String key = batch.files().keySet().iterator().next();
        tampered.put(key, new byte[]{1, 2, 3});
        assertThrows(ProtocolException.class,
                () -> store.publish(head, batch.manifest(), tampered, NOW));
    }

    @Test
    void retriesAfterBatchMoveCrash(@TempDir Path root) throws Exception {
        DeltaJournalStore crashing = new DeltaJournalStore(root,
                new DeltaJournalStore.FaultInjector(DeltaJournalStore.PublishPhase.AFTER_BATCH_MOVE));
        JournalHead head = crashing.initialize(genesis());
        UUID batchId = UUID.fromString("00000000-0000-0000-0000-000000000040");
        Batch batch = makeBatch(batchId, 1L, 0L, ABSENT);

        assertThrows(IOException.class,
                () -> crashing.publish(head, batch.manifest(), batch.files(), NOW));
        assertTrue(Files.isDirectory(root.resolve("batches").resolve(batchId.toString())));

        DeltaJournalStore recover = new DeltaJournalStore(root);
        assertEquals(genesis(), recover.loadHead(), "HEAD must still point at genesis");
        assertEquals(genesis(), recover.loadHead());
        JournalHead next = recover.publish(head, batch.manifest(), batch.files(), NOW2);
        assertEquals(1L, next.batchCount());
        assertEquals(batchId, next.lastBatchId());
        List<DeltaJournalStore.LoadedBatch> chain = recover.loadChain(next);
        assertEquals(1, chain.size());
    }

    @Test
    void retriesAfterHeadReplaceCrash(@TempDir Path root) throws Exception {
        DeltaJournalStore crashing = new DeltaJournalStore(root,
                new DeltaJournalStore.FaultInjector(DeltaJournalStore.PublishPhase.AFTER_HEAD_REPLACE));
        JournalHead head = crashing.initialize(genesis());
        UUID batchId = UUID.fromString("00000000-0000-0000-0000-000000000041");
        Batch batch = makeBatch(batchId, 1L, 0L, ABSENT);

        assertThrows(IOException.class,
                () -> crashing.publish(head, batch.manifest(), batch.files(), NOW));
        assertTrue(Files.isDirectory(root.resolve("batches").resolve(batchId.toString())));

        DeltaJournalStore recover = new DeltaJournalStore(root);
        JournalHead current = recover.loadHead();
        assertEquals(1L, current.batchCount());
        assertEquals(batchId, current.lastBatchId());
        JournalHead idempotent = recover.publish(head, batch.manifest(), batch.files(), NOW2);
        assertEquals(current, idempotent);
        List<DeltaJournalStore.LoadedBatch> chain = recover.loadChain(current);
        assertEquals(1, chain.size());
    }

    @Test
    void abortsCleanlyBeforeBatchMoveCrash(@TempDir Path root) throws Exception {
        DeltaJournalStore crashing = new DeltaJournalStore(root,
                new DeltaJournalStore.FaultInjector(DeltaJournalStore.PublishPhase.BEFORE_BATCH_MOVE));
        crashing.initialize(genesis());
        JournalHead head = new DeltaJournalStore(root).loadHead();
        UUID batchId = UUID.fromString("00000000-0000-0000-0000-000000000042");
        Batch batch = makeBatch(batchId, 1L, 0L, ABSENT);

        assertThrows(IOException.class,
                () -> crashing.publish(head, batch.manifest(), batch.files(), NOW));
        assertTrue(Files.notExists(root.resolve("batches").resolve(batchId.toString())));

        DeltaJournalStore recover = new DeltaJournalStore(root);
        assertEquals(genesis(), recover.loadHead());
        JournalHead next = recover.publish(head, batch.manifest(), batch.files(), NOW2);
        assertEquals(1L, next.batchCount());
    }

    @Test
    void ignoresTmpDirectory(@TempDir Path root) throws Exception {
        DeltaJournalStore store = new DeltaJournalStore(root);
        JournalHead head = store.initialize(genesis());
        UUID batchId = UUID.fromString("00000000-0000-0000-0000-000000000050");
        Batch batch = makeBatch(batchId, 1L, 0L, ABSENT);
        JournalHead next = store.publish(head, batch.manifest(), batch.files(), NOW);

        Path fakeTmp = root.resolve(".tmp").resolve("leftover-staging");
        Files.createDirectories(fakeTmp.resolve("frames").resolve(batchId.toString()));
        Files.write(fakeTmp.resolve("manifest.json"), new byte[]{1});

        List<DeltaJournalStore.LoadedBatch> chain = assertDoesNotThrow(() -> store.loadChain(next));
        assertEquals(1, chain.size());
    }

    @Test
    void ignoresOrphanBatches(@TempDir Path root) throws Exception {
        DeltaJournalStore store = new DeltaJournalStore(root);
        JournalHead head = store.initialize(genesis());
        UUID batchId = UUID.fromString("00000000-0000-0000-0000-000000000051");
        Batch batch = makeBatch(batchId, 1L, 0L, ABSENT);
        JournalHead next = store.publish(head, batch.manifest(), batch.files(), NOW);

        UUID orphanId = UUID.fromString("00000000-0000-0000-0000-000000000099");
        Batch orphan = makeBatch(orphanId, 7L, 7L, SnapshotHash.sha256("orphan-prev"));
        materialize(root, orphan);

        List<DeltaJournalStore.LoadedBatch> chain = store.loadChain(next);
        assertEquals(1, chain.size());
        assertEquals(batch.manifest(), chain.get(0).manifest());
    }

    @Test
    void rejectsMissingChainBatch(@TempDir Path root) throws Exception {
        DeltaJournalStore store = new DeltaJournalStore(root);
        JournalHead head = store.initialize(genesis());
        UUID batchId = UUID.fromString("00000000-0000-0000-0000-000000000052");
        Batch batch = makeBatch(batchId, 1L, 0L, ABSENT);
        JournalHead next = store.publish(head, batch.manifest(), batch.files(), NOW);

        AtomicFiles_deleteTree(root.resolve("batches").resolve(batchId.toString()));

        assertThrows(ProtocolException.class, () -> store.loadChain(next));
    }

    @Test
    void rejectsCorruptHead(@TempDir Path root) throws Exception {
        DeltaJournalStore store = new DeltaJournalStore(root);
        store.initialize(genesis());
        Files.write(root.resolve("HEAD.json"), "{ not json".getBytes(StandardCharsets.UTF_8));
        assertThrows(ProtocolException.class, store::loadHead);
    }

    @Test
    void rejectsMissingHeadForPublish(@TempDir Path root) throws Exception {
        DeltaJournalStore store = new DeltaJournalStore(root);
        JournalHead head = genesis();
        UUID batchId = UUID.fromString("00000000-0000-0000-0000-000000000053");
        Batch batch = makeBatch(batchId, 1L, 0L, ABSENT);
        assertThrows(ProtocolException.class,
                () -> store.publish(head, batch.manifest(), batch.files(), NOW));
    }

    @Test
    void rejectsSameBatchIdWithDifferentContent(@TempDir Path root) throws Exception {
        DeltaJournalStore store = new DeltaJournalStore(root);
        JournalHead head = store.initialize(genesis());
        UUID batchId = UUID.fromString("00000000-0000-0000-0000-000000000054");
        Batch batch = makeBatch(batchId, 1L, 0L, ABSENT);
        store.publish(head, batch.manifest(), batch.files(), NOW);

        Batch different = makeBatch(UUID.fromString("00000000-0000-0000-0000-000000000055"),
                1L, 0L, ABSENT);
        DurableBatchManifest reusedId = new DurableBatchManifest(
                ProtocolConstants.PROTOCOL_VERSION, batchId, WORLD, SHARD, BASE,
                1L, 2L, 0L, 1L, ABSENT, different.manifest().frames(),
                NOW, ABSENT).withComputedHash();
        assertThrows(ProtocolException.class,
                () -> store.publish(head, reusedId, different.files(), NOW2));
    }

    @Test
    void rejectsStaleExpectedHead(@TempDir Path root) throws Exception {
        DeltaJournalStore store = new DeltaJournalStore(root);
        JournalHead head = store.initialize(genesis());
        UUID first = UUID.fromString("00000000-0000-0000-0000-000000000060");
        UUID second = UUID.fromString("00000000-0000-0000-0000-000000000061");
        Batch b1 = makeBatch(first, 1L, 0L, ABSENT);
        JournalHead h1 = store.publish(head, b1.manifest(), b1.files(), NOW);
        Batch b2 = makeBatch(second, 2L, 1L, b1.manifest().manifestHash());
        store.publish(h1, b2.manifest(), b2.files(), NOW2);

        UUID third = UUID.fromString("00000000-0000-0000-0000-000000000062");
        Batch b3 = makeBatch(third, 2L, 1L, b1.manifest().manifestHash());
        assertThrows(ProtocolException.class,
                () -> store.publish(h1, b3.manifest(), b3.files(), NOW2));
    }

    private static void AtomicFiles_deleteTree(Path path) throws IOException {
        io.github.huoyucat.distributedsky.common.AtomicFiles.deleteTree(path);
    }
}
