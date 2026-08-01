package io.github.huoyucat.distributedsky.common;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

public record ShardStateRecord(
        ShardDefinition shard,
        ShardLifecycleState state,
        long stateRevision,
        long committedTick,
        long fenceEpoch,
        UUID activeLeaseId,
        UUID currentSnapshotId,
        long snapshotGeneration,
        String headFrameHash,
        int framesSinceSnapshot,
        long deltaBytesSinceSnapshot,
        String lastError,
        Instant updatedAt
) {
    public ShardStateRecord {
        Objects.requireNonNull(shard, "shard");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(updatedAt, "updatedAt");
        if (stateRevision < 1 || committedTick < 0 || fenceEpoch < 0
                || snapshotGeneration < 0 || framesSinceSnapshot < 0
                || deltaBytesSinceSnapshot < 0) {
            throw new IllegalArgumentException("Negative or zero shard state counter");
        }
        if (!SnapshotHash.isSha256(headFrameHash)) {
            throw new IllegalArgumentException("Invalid headFrameHash");
        }
        if ((state == ShardLifecycleState.LEASED || state == ShardLifecycleState.COMMITTING)
                && activeLeaseId == null) {
            throw new IllegalArgumentException("Leased state requires activeLeaseId");
        }
    }

    public static ShardStateRecord registered(ShardDefinition shard) {
        return new ShardStateRecord(
                shard,
                ShardLifecycleState.REGISTERED,
                1,
                0,
                0,
                null,
                null,
                0,
                ProtocolHashes.genesisFrameHash(shard.worldId(), shard.shardId()),
                0,
                0,
                null,
                Instant.now()
        );
    }

    public ShardStateRecord transition(ShardLifecycleState next, UUID leaseId) {
        return new ShardStateRecord(
                shard, next, stateRevision, committedTick, fenceEpoch, leaseId,
                currentSnapshotId, snapshotGeneration, headFrameHash,
                framesSinceSnapshot, deltaBytesSinceSnapshot, null, Instant.now());
    }

    public ShardStateRecord frozenAndFenced() {
        return new ShardStateRecord(
                shard, ShardLifecycleState.FROZEN, stateRevision, committedTick,
                fenceEpoch + 1, null, currentSnapshotId, snapshotGeneration,
                headFrameHash, framesSinceSnapshot, deltaBytesSinceSnapshot,
                null, Instant.now());
    }

    /**
     * Re-enters snapshot preparation from the last Central-confirmed durable
     * head. The failed Worker frame is deliberately not adopted.
     */
    public ShardStateRecord recoverFromFailure() {
        if (state != ShardLifecycleState.FAILED) {
            throw new IllegalStateException(
                    "Only a FAILED shard can enter failure recovery");
        }
        return frozenAndFenced();
    }

    public ShardStateRecord leased(LeaseGrant lease, SnapshotManifestV2 snapshot) {
        return new ShardStateRecord(
                shard, ShardLifecycleState.LEASED, stateRevision, committedTick,
                lease.fenceEpoch(), lease.leaseId(), snapshot.snapshotId(),
                snapshot.snapshotGeneration(), headFrameHash,
                framesSinceSnapshot, deltaBytesSinceSnapshot, null, Instant.now());
    }

    public ShardStateRecord committing() {
        return transition(ShardLifecycleState.COMMITTING, activeLeaseId);
    }

    public ShardStateRecord committed(TickFrameResult frame) {
        return new ShardStateRecord(
                shard, ShardLifecycleState.LEASED, stateRevision + 1,
                frame.tickRange().toExclusive(), fenceEpoch, activeLeaseId,
                currentSnapshotId, snapshotGeneration, frame.frameHash(),
                framesSinceSnapshot + 1,
                Math.addExact(deltaBytesSinceSnapshot, frame.payloadBytes()),
                null, Instant.now());
    }

    public ShardStateRecord pausedAndFenced() {
        return new ShardStateRecord(
                shard, ShardLifecycleState.PAUSED, stateRevision, committedTick,
                fenceEpoch + 1, null, currentSnapshotId, snapshotGeneration,
                headFrameHash, framesSinceSnapshot, deltaBytesSinceSnapshot,
                null, Instant.now());
    }

    public ShardStateRecord snapshotted(SnapshotManifestV2 snapshot) {
        if (snapshot.stateRevision() != stateRevision
                || snapshot.committedTick() != committedTick
                || !snapshot.headFrameHash().equals(headFrameHash)) {
            throw new IllegalArgumentException("Snapshot does not capture current shard head");
        }
        return new ShardStateRecord(
                shard, state, stateRevision, committedTick, fenceEpoch,
                activeLeaseId, snapshot.snapshotId(), snapshot.snapshotGeneration(),
                headFrameHash, 0, 0, lastError, Instant.now());
    }

    public ShardStateRecord fail(Throwable error) {
        return new ShardStateRecord(
                shard, ShardLifecycleState.FAILED, stateRevision, committedTick,
                fenceEpoch + 1, null, currentSnapshotId, snapshotGeneration,
                headFrameHash, framesSinceSnapshot, deltaBytesSinceSnapshot,
                error.getClass().getSimpleName() + ": " + error.getMessage(), Instant.now());
    }
}
