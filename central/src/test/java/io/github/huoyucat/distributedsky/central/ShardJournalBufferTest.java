package io.github.huoyucat.distributedsky.central;

import io.github.huoyucat.distributedsky.common.ChunkCoordinate;
import io.github.huoyucat.distributedsky.common.ComponentDelta;
import io.github.huoyucat.distributedsky.common.ComponentKey;
import io.github.huoyucat.distributedsky.common.ComponentKind;
import io.github.huoyucat.distributedsky.common.ProtocolConstants;
import io.github.huoyucat.distributedsky.common.ProtocolException;
import io.github.huoyucat.distributedsky.common.ProtocolHashes;
import io.github.huoyucat.distributedsky.common.SnapshotHash;
import io.github.huoyucat.distributedsky.common.TickFrameResult;
import io.github.huoyucat.distributedsky.common.TickRange;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.Executor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ShardJournalBufferTest {
    private static final UUID WORLD =
            UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID SNAPSHOT =
            UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final UUID LEASE =
            UUID.fromString("00000000-0000-0000-0000-000000000003");
    private static final String SHARD = "shard_a";
    private static final String WORKER = "worker_a";
    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
    private static final ChunkCoordinate OWNED = new ChunkCoordinate(0, 0);
    private static final String CHUNK_HASH = SnapshotHash.sha256("chunk");
    private static final String ENTITY_HASH = SnapshotHash.sha256("entity");
    private static final String POI_HASH = SnapshotHash.sha256("poi");
    private static final String HALO_HASH = SnapshotHash.sha256("halo");

    @TempDir
    Path temporary;

    @Test
    void forceFlushPublishesPendingFrames() throws Exception {
        Fixture fixture = fixture(Runnable::run);
        String headHash = fixture.genesisFrameHash();
        fixture.buffer().append(frame(0, headHash), List.of());

        JournalHead published = fixture.buffer().forceFlush().join();

        assertEquals(2L, published.durableRevision());
        assertEquals(1L, published.durableTick());
        assertEquals(1L, published.batchCount());
        assertEquals(0L, fixture.buffer().bufferedFrames());
        assertEquals(0L, fixture.buffer().bufferedBytes());
        assertTrue(fixture.buffer().canAccept());
        assertEquals(published, fixture.store().loadHead());
    }

    @Test
    void tenFramesAutomaticallyPublishOneBatch() throws Exception {
        Fixture fixture = fixture(Runnable::run);
        String previous = fixture.genesisFrameHash();
        for (int i = 0; i < ProtocolConstants.JOURNAL_BATCH_TICKS; i++) {
            TickFrameResult frame = frame(i, previous);
            previous = frame.frameHash();
            fixture.buffer().append(frame, List.of());
        }

        assertEquals(11L, fixture.buffer().durableHead().durableRevision());
        assertEquals(10L, fixture.buffer().durableHead().durableTick());
        assertEquals(1L, fixture.buffer().durableHead().batchCount());
    }

    @Test
    void boundedQueueBackpressuresAtTwentyFrames() throws Exception {
        ControlledExecutor executor = new ControlledExecutor();
        Fixture fixture = fixture(executor);
        String previous = fixture.genesisFrameHash();
        for (int i = 0; i < ShardJournalBuffer.MAX_BUFFERED_FRAMES; i++) {
            TickFrameResult frame = frame(i, previous);
            previous = frame.frameHash();
            fixture.buffer().append(frame, List.of());
        }

        assertFalse(fixture.buffer().canAccept());
        assertEquals(20L, fixture.buffer().bufferedFrames());
        String twentiethHash = previous;
        assertThrows(ProtocolException.class,
                () -> fixture.buffer().append(frame(20, twentiethHash), List.of()));

        executor.runAll();

        assertTrue(fixture.buffer().canAccept());
        assertEquals(21L, fixture.buffer().durableHead().durableRevision());
        assertEquals(2L, fixture.buffer().durableHead().batchCount());
    }

    @Test
    void rejectsRevisionTickAndHashDiscontinuity() throws Exception {
        Fixture fixture = fixture(Runnable::run);
        String genesis = fixture.genesisFrameHash();

        assertThrows(ProtocolException.class,
                () -> fixture.buffer().append(frame(1, genesis), List.of()));
        assertThrows(ProtocolException.class,
                () -> fixture.buffer().append(frame(0, SnapshotHash.sha256("wrong")), List.of()));
    }

    @Test
    void publicationFailureStopsAcceptance() throws Exception {
        ControlledExecutor executor = new ControlledExecutor();
        Fixture fixture = fixture(executor);
        fixture.buffer().append(frame(0, fixture.genesisFrameHash()), List.of());
        var flush = fixture.buffer().forceFlush();
        Files.delete(temporary.resolve("HEAD.json"));

        executor.runAll();

        assertTrue(flush.isCompletedExceptionally());
        assertNotNull(fixture.buffer().failure());
        assertFalse(fixture.buffer().canAccept());
        assertThrows(ProtocolException.class,
                () -> fixture.buffer().append(frame(1, frame(0,
                        fixture.genesisFrameHash()).frameHash()), List.of()));
    }

    private Fixture fixture(Executor executor) throws Exception {
        DeltaJournalStore store = new DeltaJournalStore(temporary);
        JournalHead genesis = JournalHead.genesis(
                WORLD, SHARD, SNAPSHOT, 1L, 0L, NOW);
        store.initialize(genesis);
        String frameHash = ProtocolHashes.genesisFrameHash(WORLD, SHARD);
        ShardJournalBuffer buffer = new ShardJournalBuffer(
                store, genesis, frameHash, executor,
                new SequentialUuidSupplier(), () -> NOW);
        return new Fixture(store, buffer, frameHash);
    }

    private static TickFrameResult frame(int index, String previousFrameHash) {
        List<ComponentDelta> components = List.of(
                unchanged(ComponentKind.CHUNK, CHUNK_HASH),
                unchanged(ComponentKind.ENTITY, ENTITY_HASH),
                unchanged(ComponentKind.POI, POI_HASH));
        TickFrameResult unsigned = new TickFrameResult(
                uuid(100 + index),
                uuid(200 + index),
                WORLD,
                SHARD,
                WORKER,
                LEASE,
                1L,
                1L + index,
                new TickRange(index, index + 1L),
                previousFrameHash,
                SnapshotHash.sha256("request-" + index),
                HALO_HASH,
                HALO_HASH,
                components,
                null,
                null,
                ProtocolConstants.ABSENT_HASH,
                ProtocolConstants.VERSION,
                NOW.plusSeconds(index),
                true);
        return unsigned.withComputedHash();
    }

    private static ComponentDelta unchanged(ComponentKind kind, String hash) {
        return new ComponentDelta(
                new ComponentKey(kind, OWNED),
                hash,
                hash,
                ProtocolConstants.ABSENT_HASH,
                0L,
                -1,
                false);
    }

    private static UUID uuid(int suffix) {
        return UUID.fromString("00000000-0000-0000-0000-%012x".formatted(suffix));
    }

    private record Fixture(
            DeltaJournalStore store,
            ShardJournalBuffer buffer,
            String genesisFrameHash
    ) {
    }

    private static final class SequentialUuidSupplier implements java.util.function.Supplier<UUID> {
        private int next = 1;

        @Override
        public UUID get() {
            return uuid(1_000 + next++);
        }
    }

    private static final class ControlledExecutor implements Executor {
        private final Queue<Runnable> tasks = new ArrayDeque<>();

        @Override
        public void execute(Runnable command) {
            tasks.add(command);
        }

        private void runAll() {
            while (!tasks.isEmpty()) {
                tasks.remove().run();
            }
        }
    }
}
