package io.github.huoyucat.distributedsky.worker;

import io.github.huoyucat.distributedsky.common.LeaseGrant;
import io.github.huoyucat.distributedsky.common.SnapshotManifestV2;

import java.nio.file.Path;
import java.time.Instant;

public record WorkerBootstrapContext(
        Path gameDirectory,
        WorkerConfig config,
        WorkerNetworkClient network,
        SnapshotManifestV2 snapshot,
        LeaseGrant lease,
        Path worldDirectory,
        Instant claimedAt
) {
    public boolean hasAssignment() {
        return snapshot != null && lease != null && worldDirectory != null && network != null;
    }
}
