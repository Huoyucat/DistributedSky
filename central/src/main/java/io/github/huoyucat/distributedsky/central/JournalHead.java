package io.github.huoyucat.distributedsky.central;

import io.github.huoyucat.distributedsky.common.DurableBatchManifest;
import io.github.huoyucat.distributedsky.common.ProtocolConstants;
import io.github.huoyucat.distributedsky.common.ShardDefinition;
import io.github.huoyucat.distributedsky.common.SnapshotHash;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

public record JournalHead(
        int protocolVersion,
        UUID worldId,
        String shardId,
        UUID baseSnapshotId,
        long durableRevision,
        long durableTick,
        UUID lastBatchId,
        String lastBatchHash,
        long batchCount,
        long journalBytes,
        Instant updatedAt
) {

    public JournalHead {
        if (protocolVersion != ProtocolConstants.PROTOCOL_VERSION) {
            throw new IllegalArgumentException(
                    "protocolVersion must be " + ProtocolConstants.PROTOCOL_VERSION
                            + " but was " + protocolVersion);
        }
        Objects.requireNonNull(worldId, "worldId");
        Objects.requireNonNull(baseSnapshotId, "baseSnapshotId");
        Objects.requireNonNull(lastBatchHash, "lastBatchHash");
        Objects.requireNonNull(updatedAt, "updatedAt");
        ShardDefinition.requireId(shardId, "shardId");
        if (durableRevision < 1) {
            throw new IllegalArgumentException(
                    "durableRevision must be >= 1 but was " + durableRevision);
        }
        if (durableTick < 0) {
            throw new IllegalArgumentException(
                    "durableTick must be >= 0 but was " + durableTick);
        }
        if (batchCount < 0) {
            throw new IllegalArgumentException(
                    "batchCount must be >= 0 but was " + batchCount);
        }
        if (journalBytes < 0) {
            throw new IllegalArgumentException(
                    "journalBytes must be >= 0 but was " + journalBytes);
        }
        if (!SnapshotHash.isSha256(lastBatchHash)) {
            throw new IllegalArgumentException(
                    "lastBatchHash must be a lowercase SHA-256 hex string: " + lastBatchHash);
        }
        if (batchCount == 0L) {
            if (lastBatchId != null) {
                throw new IllegalArgumentException(
                        "lastBatchId must be null when batchCount == 0");
            }
            if (!ProtocolConstants.ABSENT_HASH.equals(lastBatchHash)) {
                throw new IllegalArgumentException(
                        "lastBatchHash must be ABSENT_HASH when batchCount == 0");
            }
            if (journalBytes != 0L) {
                throw new IllegalArgumentException(
                        "journalBytes must be 0 when batchCount == 0");
            }
        } else {
            Objects.requireNonNull(lastBatchId, "lastBatchId");
            if (ProtocolConstants.ABSENT_HASH.equals(lastBatchHash)) {
                throw new IllegalArgumentException(
                        "lastBatchHash must not be ABSENT_HASH when batchCount > 0");
            }
        }
    }

    public static JournalHead genesis(UUID worldId, String shardId, UUID baseSnapshotId,
                                      long durableRevision, long durableTick, Instant now) {
        return new JournalHead(
                ProtocolConstants.PROTOCOL_VERSION,
                worldId,
                shardId,
                baseSnapshotId,
                durableRevision,
                durableTick,
                null,
                ProtocolConstants.ABSENT_HASH,
                0L,
                0L,
                now
        );
    }

    public JournalHead advance(DurableBatchManifest manifest, long publishedBytes, Instant now) {
        manifest.verifyHash();
        if (protocolVersion != manifest.protocolVersion()) {
            throw new IllegalArgumentException(
                    "protocolVersion mismatch: " + protocolVersion
                            + " vs " + manifest.protocolVersion());
        }
        if (!worldId.equals(manifest.worldId())) {
            throw new IllegalArgumentException("worldId mismatch");
        }
        if (!shardId.equals(manifest.shardId())) {
            throw new IllegalArgumentException("shardId mismatch");
        }
        if (!baseSnapshotId.equals(manifest.baseSnapshotId())) {
            throw new IllegalArgumentException("baseSnapshotId mismatch");
        }
        if (manifest.baseRevision() != this.durableRevision) {
            throw new IllegalArgumentException(
                    "baseRevision mismatch: " + manifest.baseRevision()
                            + " vs " + this.durableRevision);
        }
        if (manifest.startTick() != this.durableTick) {
            throw new IllegalArgumentException(
                    "startTick mismatch: " + manifest.startTick()
                            + " vs " + this.durableTick);
        }
        if (!manifest.previousBatchHash().equals(this.lastBatchHash)) {
            throw new IllegalArgumentException("previousBatchHash mismatch");
        }
        if (publishedBytes <= 0L) {
            throw new IllegalArgumentException(
                    "publishedBytes must be > 0 but was " + publishedBytes);
        }
        long newBatchCount = Math.addExact(this.batchCount, 1L);
        long newJournalBytes = Math.addExact(this.journalBytes, publishedBytes);
        return new JournalHead(
                this.protocolVersion,
                this.worldId,
                this.shardId,
                this.baseSnapshotId,
                manifest.endRevision(),
                manifest.endTick(),
                manifest.batchId(),
                manifest.manifestHash(),
                newBatchCount,
                newJournalBytes,
                now
        );
    }
}