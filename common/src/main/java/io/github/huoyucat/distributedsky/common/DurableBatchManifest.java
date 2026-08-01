package io.github.huoyucat.distributedsky.common;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

public record DurableBatchManifest(
        int protocolVersion,
        UUID batchId,
        UUID worldId,
        String shardId,
        UUID baseSnapshotId,
        long baseRevision,
        long endRevision,
        long startTick,
        long endTick,
        String previousBatchHash,
        List<DurableFrameRef> frames,
        Instant createdAt,
        String manifestHash
) {

    public DurableBatchManifest {
        Objects.requireNonNull(batchId, "batchId");
        Objects.requireNonNull(worldId, "worldId");
        Objects.requireNonNull(baseSnapshotId, "baseSnapshotId");
        Objects.requireNonNull(previousBatchHash, "previousBatchHash");
        Objects.requireNonNull(frames, "frames");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(manifestHash, "manifestHash");

        if (protocolVersion != ProtocolConstants.PROTOCOL_VERSION) {
            throw new IllegalArgumentException(
                    "protocolVersion must be " + ProtocolConstants.PROTOCOL_VERSION
                            + " but was " + protocolVersion);
        }
        ShardDefinition.requireId(shardId, "shardId");
        if (baseRevision < 1) {
            throw new IllegalArgumentException(
                    "baseRevision must be >= 1 but was " + baseRevision);
        }
        frames = List.copyOf(frames);
        int frameCount = frames.size();
        if (frameCount < 1 || frameCount > ProtocolConstants.JOURNAL_BATCH_TICKS) {
            throw new IllegalArgumentException(
                    "frames count must be within 1.." + ProtocolConstants.JOURNAL_BATCH_TICKS
                            + " but was " + frameCount);
        }
        long expectedEndRevision;
        long expectedEndTick;
        try {
            expectedEndRevision = Math.addExact(baseRevision, frameCount);
            expectedEndTick = Math.addExact(startTick, frameCount);
        } catch (ArithmeticException overflow) {
            throw new IllegalArgumentException(
                    "endRevision/endTick computation overflows long", overflow);
        }
        if (endRevision != expectedEndRevision) {
            throw new IllegalArgumentException(
                    "endRevision must equal baseRevision + frames.size but was " + endRevision);
        }
        if (startTick < 0) {
            throw new IllegalArgumentException(
                    "startTick must be >= 0 but was " + startTick);
        }
        if (endTick != expectedEndTick) {
            throw new IllegalArgumentException(
                    "endTick must equal startTick + frames.size but was " + endTick);
        }
        if (!SnapshotHash.isSha256(previousBatchHash)) {
            throw new IllegalArgumentException(
                    "previousBatchHash must be a lowercase SHA-256 hex string: "
                            + previousBatchHash);
        }
        if (!SnapshotHash.isSha256(manifestHash)) {
            throw new IllegalArgumentException(
                    "manifestHash must be a lowercase SHA-256 hex string: " + manifestHash);
        }

        Set<UUID> frameIds = new HashSet<>();
        Set<String> allPaths = new HashSet<>();
        for (int i = 0; i < frameCount; i++) {
            DurableFrameRef frame = frames.get(i);
            if (!frameIds.add(frame.frameId())) {
                throw new IllegalArgumentException(
                        "duplicate frameId: " + frame.frameId());
            }
            long expectedRevision;
            long expectedFrom;
            long expectedTo;
            try {
                expectedRevision = Math.addExact(Math.addExact(baseRevision, i), 1L);
                expectedFrom = Math.addExact(startTick, i);
                expectedTo = Math.addExact(expectedFrom, 1L);
            } catch (ArithmeticException overflow) {
                throw new IllegalArgumentException(
                        "frame " + i + " revision/tick computation overflows long", overflow);
            }
            if (frame.stateRevision() != expectedRevision) {
                throw new IllegalArgumentException(
                        "frame " + i + " stateRevision must be " + expectedRevision
                                + " but was " + frame.stateRevision());
            }
            if (frame.tickRange().fromInclusive() != expectedFrom
                    || frame.tickRange().toExclusive() != expectedTo) {
                throw new IllegalArgumentException(
                        "frame " + i + " tickRange must be [" + expectedFrom + ","
                                + expectedTo + ") but was ["
                                + frame.tickRange().fromInclusive() + ","
                                + frame.tickRange().toExclusive() + ")");
            }
            if (!allPaths.add(frame.metadataPath())) {
                throw new IllegalArgumentException(
                        "duplicate path across batch: " + frame.metadataPath());
            }
            collectPayloadPaths(frame.worldPayloads(), allPaths);
            collectPayloadPaths(frame.playerPayloads(), allPaths);
        }
    }

    private static void collectPayloadPaths(List<DurablePayloadRef> payloads,
                                            Set<String> allPaths) {
        for (DurablePayloadRef ref : payloads) {
            if (!allPaths.add(ref.relativePath())) {
                throw new IllegalArgumentException(
                        "duplicate path across batch: " + ref.relativePath());
            }
        }
    }

    public long payloadBytes() {
        long total = 0L;
        for (DurableFrameRef frame : frames) {
            for (DurablePayloadRef ref : frame.worldPayloads()) {
                total = Math.addExact(total, ref.payloadLength());
            }
            for (DurablePayloadRef ref : frame.playerPayloads()) {
                total = Math.addExact(total, ref.payloadLength());
            }
        }
        return total;
    }

    public DurableBatchManifest withComputedHash() {
        String computed = ProtocolHashes.durableBatchHash(this);
        return new DurableBatchManifest(
                protocolVersion,
                batchId,
                worldId,
                shardId,
                baseSnapshotId,
                baseRevision,
                endRevision,
                startTick,
                endTick,
                previousBatchHash,
                frames,
                createdAt,
                computed);
    }

    public void verifyHash() {
        String computed = ProtocolHashes.durableBatchHash(this);
        if (!manifestHash.equals(computed)) {
            throw new IllegalArgumentException(
                    "manifestHash mismatch: expected " + computed + " but was " + manifestHash);
        }
    }
}