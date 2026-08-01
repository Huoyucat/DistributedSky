package io.github.huoyucat.distributedsky.common;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Worker authoritative computation of one visit player's state after a 1-Tick
 * frame. beforePlayerHash/afterPlayerHash form a per-shard chain with the
 * WorldMutationBatch hash; appliedSeqs and rejectedSeqs are the inputs the
 * Worker actually applied or rejected this tick. payloadIndex points into the
 * TickFrameResult payloads list when the state changes or when the first frame
 * of a newly acquired ownership session durably anchors its baseline. Null on
 * playerless TickFrames.
 */
public record PlayerStateDelta(
        UUID playerId,
        long ownershipEpoch,
        long lastAppliedSeq,
        long[] appliedSeqs,
        long[] rejectedSeqs,
        String beforePlayerHash,
        String afterPlayerHash,
        String beforePlayerPayloadHash,
        String afterPlayerPayloadHash,
        int playerPayloadIndex
) {
    public PlayerStateDelta {
        Objects.requireNonNull(playerId, "playerId");
        if (ownershipEpoch < 0) {
            throw new IllegalArgumentException("ownershipEpoch cannot be negative");
        }
        if (lastAppliedSeq < 0) {
            throw new IllegalArgumentException("lastAppliedSeq cannot be negative");
        }
        appliedSeqs = appliedSeqs == null ? new long[0] : appliedSeqs.clone();
        rejectedSeqs = rejectedSeqs == null ? new long[0] : rejectedSeqs.clone();
        requireHash(beforePlayerHash, "beforePlayerHash");
        requireHash(afterPlayerHash, "afterPlayerHash");
        requireHash(beforePlayerPayloadHash, "beforePlayerPayloadHash");
        requireHash(afterPlayerPayloadHash, "afterPlayerPayloadHash");
        boolean changed = !beforePlayerHash.equals(afterPlayerHash);
        if (changed) {
            if (playerPayloadIndex < 0) {
                throw new IllegalArgumentException(
                        "changed PlayerStateDelta requires a payload index");
            }
        } else if (!beforePlayerPayloadHash.equals(afterPlayerPayloadHash)) {
            throw new IllegalArgumentException(
                    "unchanged PlayerStateDelta payload hashes must match");
        } else if (playerPayloadIndex < -1) {
            throw new IllegalArgumentException(
                    "playerPayloadIndex must be -1 or non-negative");
        }
    }

    public boolean changed() {
        return !beforePlayerHash.equals(afterPlayerHash);
    }

    public boolean carriesPayload() {
        return playerPayloadIndex >= 0;
    }

    public List<Long> appliedSeqList() {
        return Arrays.stream(appliedSeqs).boxed().toList();
    }

    public List<Long> rejectedSeqList() {
        return Arrays.stream(rejectedSeqs).boxed().toList();
    }

    private static void requireHash(String value, String field) {
        if (!SnapshotHash.isSha256(value)) {
            throw new IllegalArgumentException(field + " is not a lowercase SHA-256");
        }
    }
}
