package io.github.huoyucat.distributedsky.common;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.UUID;

public record SnapshotManifest(
        int protocolVersion,
        UUID jobId,
        UUID worldId,
        String dimension,
        int regionX,
        int regionZ,
        long baseRevision,
        int requestedTicks,
        Instant createdAt,
        SnapshotState state,
        Map<String, String> files,
        List<String> absentFiles,
        WorkerResult workerResult
) {
    public SnapshotManifest {
        Objects.requireNonNull(jobId, "jobId");
        Objects.requireNonNull(worldId, "worldId");
        Objects.requireNonNull(dimension, "dimension");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(state, "state");
        files = Map.copyOf(new TreeMap<>(Objects.requireNonNull(files, "files")));
        absentFiles = List.copyOf(Objects.requireNonNull(absentFiles, "absentFiles"));
    }

    public RegionIdentity identity() {
        return new RegionIdentity(worldId, dimension, regionX, regionZ);
    }

    public SnapshotManifest completed(Map<String, String> outputFiles,
                                      List<String> outputAbsentFiles,
                                      WorkerResult result) {
        return new SnapshotManifest(
                protocolVersion,
                jobId,
                worldId,
                dimension,
                regionX,
                regionZ,
                baseRevision,
                requestedTicks,
                createdAt,
                SnapshotState.COMPLETE,
                outputFiles,
                outputAbsentFiles,
                Objects.requireNonNull(result, "result")
        );
    }
}
