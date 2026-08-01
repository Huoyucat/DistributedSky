package io.github.huoyucat.distributedsky.central;

import java.time.Instant;
import java.util.UUID;

public record CentralState(
        UUID worldId,
        CentralRegionState state,
        long revision,
        UUID jobId,
        String lastError,
        String failureStage,
        String backupDirectory,
        boolean liveFilesChanged,
        Instant updatedAt
) {
    public static CentralState fresh() {
        return new CentralState(
                UUID.randomUUID(),
                CentralRegionState.ACTIVE,
                1,
                null,
                null,
                null,
                null,
                false,
                Instant.now()
        );
    }

    public CentralState transition(CentralRegionState next, UUID nextJobId) {
        return new CentralState(
                worldId, next, revision, nextJobId, null, null,
                backupDirectory, liveFilesChanged, Instant.now()
        );
    }

    public CentralState fail(String stage, Throwable error, boolean changed, String backup) {
        return new CentralState(
                worldId, CentralRegionState.FAILED, revision, jobId,
                error.getClass().getSimpleName() + ": " + error.getMessage(),
                stage, backup, changed, Instant.now()
        );
    }

    public CentralState activateAndAdvance() {
        return new CentralState(
                worldId, CentralRegionState.ACTIVE, revision + 1, null,
                null, null, null, false, Instant.now()
        );
    }

    public CentralState importing(String backup) {
        return new CentralState(
                worldId, CentralRegionState.IMPORTING, revision, jobId,
                null, null, backup, false, Instant.now()
        );
    }

    public CentralState markLiveFilesChanged() {
        return new CentralState(
                worldId, state, revision, jobId, lastError, failureStage,
                backupDirectory, true, Instant.now()
        );
    }
}
