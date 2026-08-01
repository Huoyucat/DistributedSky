package io.github.huoyucat.distributedsky.common;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

public record TickFrameResult(
        UUID frameId,
        UUID requestId,
        UUID worldId,
        String shardId,
        String workerId,
        UUID leaseId,
        long fenceEpoch,
        long baseRevision,
        TickRange tickRange,
        String previousFrameHash,
        String requestHash,
        String haloBeforeHash,
        String haloAfterHash,
        List<ComponentDelta> components,
        PlayerStateDelta playerStateDelta,
        ClientEffectBatch clientEffects,
        String frameHash,
        String workerVersion,
        Instant completedAt,
        boolean success
) {
    public TickFrameResult {
        Objects.requireNonNull(frameId, "frameId");
        Objects.requireNonNull(requestId, "requestId");
        Objects.requireNonNull(worldId, "worldId");
        ShardDefinition.requireId(shardId, "shardId");
        ShardDefinition.requireId(workerId, "workerId");
        Objects.requireNonNull(leaseId, "leaseId");
        Objects.requireNonNull(tickRange, "tickRange");
        requireHash(previousFrameHash, "previousFrameHash");
        requireHash(requestHash, "requestHash");
        requireHash(haloBeforeHash, "haloBeforeHash");
        requireHash(haloAfterHash, "haloAfterHash");
        requireHash(frameHash, "frameHash");
        Objects.requireNonNull(workerVersion, "workerVersion");
        Objects.requireNonNull(completedAt, "completedAt");
        components = List.copyOf(Objects.requireNonNull(components, "components"));
        if (fenceEpoch < 1 || baseRevision < 1) {
            throw new IllegalArgumentException("Invalid frame counters");
        }
        if (!components.equals(components.stream().sorted().toList())) {
            throw new IllegalArgumentException("Component deltas must be sorted");
        }
        Set<ComponentKey> keys = new HashSet<>();
        for (ComponentDelta component : components) {
            if (!keys.add(component.key())) {
                throw new IllegalArgumentException("Duplicate component delta: " + component.key());
            }
        }
        if (components.size() != ComponentKind.values().length) {
            throw new IllegalArgumentException(
                    "Every frame must represent CHUNK, ENTITY and POI");
        }
    }

    public TickFrameResult withComputedHash() {
        return new TickFrameResult(
                frameId, requestId, worldId, shardId, workerId, leaseId,
                fenceEpoch, baseRevision, tickRange, previousFrameHash,
                requestHash, haloBeforeHash, haloAfterHash, components,
                playerStateDelta, clientEffects,
                ProtocolHashes.frameHash(this), workerVersion, completedAt, success);
    }

    public long payloadBytes() {
        return components.stream().mapToLong(ComponentDelta::payloadLength).sum();
    }

    private static void requireHash(String value, String field) {
        if (!SnapshotHash.isSha256(value)) {
            throw new IllegalArgumentException(field + " is not a lowercase SHA-256");
        }
    }
}
