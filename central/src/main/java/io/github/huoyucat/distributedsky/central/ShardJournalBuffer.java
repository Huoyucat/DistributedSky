package io.github.huoyucat.distributedsky.central;

import io.github.huoyucat.distributedsky.common.ProtocolConstants;
import io.github.huoyucat.distributedsky.common.ProtocolException;
import io.github.huoyucat.distributedsky.common.SnapshotHash;
import io.github.huoyucat.distributedsky.common.TickFrameResult;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;
import java.util.function.Supplier;

/**
 * Bounded per-shard in-memory journal queue. Frames are acknowledged from
 * memory, grouped into durable batches, then published serially off the server
 * thread. The accepted head may lead the durable head, but never beyond the
 * fixed frame/byte bounds.
 */
public final class ShardJournalBuffer {
    public static final int MAX_BUFFERED_FRAMES =
            ProtocolConstants.JOURNAL_BATCH_TICKS * 2;
    public static final long MAX_BUFFERED_BYTES =
            ProtocolConstants.JOURNAL_BATCH_BYTES * 2L;

    private final DeltaJournalStore store;
    private final Executor executor;
    private final Supplier<UUID> batchIds;
    private final Supplier<Instant> clock;
    private final List<JournalBatchEncoder.AcceptedFrame> pending = new ArrayList<>();

    private volatile JournalHead durableHead;
    private volatile Throwable failure;
    private CompletableFuture<JournalHead> tail;
    private long acceptedRevision;
    private long acceptedTick;
    private String acceptedFrameHash;
    private long acceptedBytes;
    private long pendingBytes;

    public ShardJournalBuffer(
            DeltaJournalStore store,
            JournalHead durableHead,
            String durableFrameHash,
            Executor executor
    ) {
        this(store, durableHead, durableFrameHash, executor,
                UUID::randomUUID, Instant::now);
    }

    ShardJournalBuffer(
            DeltaJournalStore store,
            JournalHead durableHead,
            String durableFrameHash,
            Executor executor,
            Supplier<UUID> batchIds,
            Supplier<Instant> clock
    ) {
        this.store = Objects.requireNonNull(store, "store");
        this.durableHead = Objects.requireNonNull(durableHead, "durableHead");
        if (!SnapshotHash.isSha256(durableFrameHash)) {
            throw new IllegalArgumentException("durableFrameHash is not a SHA-256");
        }
        this.executor = Objects.requireNonNull(executor, "executor");
        this.batchIds = Objects.requireNonNull(batchIds, "batchIds");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.tail = CompletableFuture.completedFuture(durableHead);
        this.acceptedRevision = durableHead.durableRevision();
        this.acceptedTick = durableHead.durableTick();
        this.acceptedFrameHash = durableFrameHash;
    }

    public synchronized void append(TickFrameResult result, List<byte[]> payloads)
            throws ProtocolException {
        Objects.requireNonNull(result, "result");
        Objects.requireNonNull(payloads, "payloads");
        requireHealthy();
        if (!result.worldId().equals(durableHead.worldId())
                || !result.shardId().equals(durableHead.shardId())) {
            throw new ProtocolException("Frame does not belong to this journal");
        }
        if (result.baseRevision() != acceptedRevision) {
            throw new ProtocolException(
                    "Frame baseRevision must be " + acceptedRevision
                            + " but was " + result.baseRevision());
        }
        if (result.tickRange().fromInclusive() != acceptedTick
                || result.tickRange().toExclusive() != Math.addExact(acceptedTick, 1L)) {
            throw new ProtocolException(
                    "Frame tickRange must start at accepted tick " + acceptedTick);
        }
        if (!result.previousFrameHash().equals(acceptedFrameHash)) {
            throw new ProtocolException("Frame previousFrameHash differs from accepted head");
        }

        long frameBytes = payloadBytes(payloads);
        long bufferedFrames = acceptedRevision - durableHead.durableRevision();
        if (bufferedFrames >= MAX_BUFFERED_FRAMES
                || Math.addExact(acceptedBytes, frameBytes) > MAX_BUFFERED_BYTES) {
            throw new ProtocolException("Durable journal buffer is full");
        }

        pending.add(new JournalBatchEncoder.AcceptedFrame(result, payloads));
        pendingBytes = Math.addExact(pendingBytes, frameBytes);
        acceptedBytes = Math.addExact(acceptedBytes, frameBytes);
        acceptedRevision = Math.addExact(acceptedRevision, 1L);
        acceptedTick = result.tickRange().toExclusive();
        acceptedFrameHash = result.frameHash();

        if (pending.size() >= ProtocolConstants.JOURNAL_BATCH_TICKS
                || pendingBytes >= ProtocolConstants.JOURNAL_BATCH_BYTES) {
            schedulePending();
        }
    }

    public synchronized CompletableFuture<JournalHead> flushIfNeeded() {
        if (!pending.isEmpty()
                && (pending.size() >= ProtocolConstants.JOURNAL_BATCH_TICKS
                || pendingBytes >= ProtocolConstants.JOURNAL_BATCH_BYTES)) {
            schedulePending();
        }
        return tail;
    }

    public synchronized CompletableFuture<JournalHead> forceFlush() {
        if (!pending.isEmpty()) {
            schedulePending();
        }
        return tail;
    }

    public JournalHead durableHead() {
        return durableHead;
    }

    public Throwable failure() {
        return failure;
    }

    public synchronized boolean canAccept() {
        if (failure != null) {
            return false;
        }
        long bufferedFrames = acceptedRevision - durableHead.durableRevision();
        return bufferedFrames < MAX_BUFFERED_FRAMES
                && acceptedBytes < MAX_BUFFERED_BYTES;
    }

    public synchronized long bufferedFrames() {
        return acceptedRevision - durableHead.durableRevision();
    }

    public synchronized long bufferedBytes() {
        return acceptedBytes;
    }

    private void schedulePending() {
        List<JournalBatchEncoder.AcceptedFrame> batch = List.copyOf(pending);
        long batchBytes = pendingBytes;
        pending.clear();
        pendingBytes = 0L;
        UUID batchId = Objects.requireNonNull(batchIds.get(), "batchId");
        Instant createdAt = Objects.requireNonNull(clock.get(), "createdAt");

        tail = tail.thenApplyAsync(expected -> {
            try {
                JournalBatchEncoder.EncodedBatch encoded =
                        JournalBatchEncoder.encode(expected, batch, batchId, createdAt);
                JournalHead published = store.publish(
                        expected, encoded.manifest(), encoded.files(), clock.get());
                durableHead = published;
                synchronized (this) {
                    acceptedBytes = Math.subtractExact(acceptedBytes, batchBytes);
                }
                return published;
            } catch (Throwable exception) {
                failure = exception;
                throw new CompletionException(exception);
            }
        }, executor);
    }

    private void requireHealthy() throws ProtocolException {
        if (failure != null) {
            throw new ProtocolException("Durable journal publication failed", failure);
        }
    }

    private static long payloadBytes(List<byte[]> payloads) throws ProtocolException {
        long total = 0L;
        for (byte[] payload : payloads) {
            if (payload == null) {
                throw new ProtocolException("Null payload in accepted frame");
            }
            total = Math.addExact(total, payload.length);
        }
        return total;
    }
}
