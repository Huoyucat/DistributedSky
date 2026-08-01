package io.github.huoyucat.distributedsky.common;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

public record TickFrameRequest(
        UUID requestId,
        UUID worldId,
        String shardId,
        String workerId,
        UUID leaseId,
        long fenceEpoch,
        long baseRevision,
        TickRange tickRange,
        String previousFrameHash,
        String haloHash,
        List<GlobalTickContext> tickContexts,
        PlayerIdentity playerIdentity,
        List<PlayerInput> inputs,
        long minSeqExpected,
        String requestHash
) {
    public TickFrameRequest {
        Objects.requireNonNull(requestId, "requestId");
        Objects.requireNonNull(worldId, "worldId");
        ShardDefinition.requireId(shardId, "shardId");
        ShardDefinition.requireId(workerId, "workerId");
        Objects.requireNonNull(leaseId, "leaseId");
        Objects.requireNonNull(tickRange, "tickRange");
        requireHash(previousFrameHash, "previousFrameHash");
        requireHash(haloHash, "haloHash");
        requireHash(requestHash, "requestHash");
        tickContexts = List.copyOf(Objects.requireNonNull(tickContexts, "tickContexts"));
        inputs = inputs == null ? List.of() : List.copyOf(inputs);
        if (fenceEpoch < 1 || baseRevision < 1) {
            throw new IllegalArgumentException("Invalid request counters");
        }
        if (tickRange.length() != ProtocolConstants.FRAME_TICKS
                || tickContexts.size() != ProtocolConstants.FRAME_TICKS) {
            throw new IllegalArgumentException("Tick request must contain exactly "
                    + ProtocolConstants.FRAME_TICKS + " contexts");
        }
        for (int index = 0; index < tickContexts.size(); index++) {
            long expected = tickRange.fromInclusive() + index;
            if (tickContexts.get(index).shardTick() != expected) {
                throw new IllegalArgumentException("Non-contiguous tick context at " + expected);
            }
        }
        if (playerIdentity == null) {
            if (!inputs.isEmpty()) {
                throw new IllegalArgumentException(
                        "Inputs cannot be present without a player identity");
            }
            if (minSeqExpected != 0L) {
                throw new IllegalArgumentException(
                        "Unoccupied frame must use minSeqExpected=0");
            }
        } else {
            if (minSeqExpected < 1L) {
                throw new IllegalArgumentException(
                        "Occupied frame requires a positive minSeqExpected");
            }
            long expected = minSeqExpected;
            for (PlayerInput input : inputs) {
                if (input.seq() != expected) {
                    throw new IllegalArgumentException(
                            "Inputs are not contiguous from minSeqExpected");
                }
                expected = Math.addExact(expected, 1L);
            }
        }
    }

    public TickFrameRequest withComputedHash() {
        return new TickFrameRequest(
                requestId, worldId, shardId, workerId, leaseId, fenceEpoch,
                baseRevision, tickRange, previousFrameHash, haloHash, tickContexts,
                playerIdentity, inputs, minSeqExpected,
                ProtocolHashes.requestHash(this));
    }

    private static void requireHash(String value, String field) {
        if (!SnapshotHash.isSha256(value)) {
            throw new IllegalArgumentException(field + " is not a lowercase SHA-256");
        }
    }
}
