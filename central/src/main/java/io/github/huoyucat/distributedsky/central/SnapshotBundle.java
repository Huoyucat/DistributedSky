package io.github.huoyucat.distributedsky.central;

import io.github.huoyucat.distributedsky.common.SnapshotManifestV2;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;

public record SnapshotBundle(
        SnapshotManifestV2 manifest,
        List<byte[]> payloads,
        PlayerSnapshotState playerState
) {
    public SnapshotBundle(
            SnapshotManifestV2 manifest, List<byte[]> payloads) {
        this(manifest, payloads, null);
    }

    public SnapshotBundle {
        Objects.requireNonNull(manifest, "manifest");
        payloads = Objects.requireNonNull(payloads, "payloads").stream()
                .map(value -> Arrays.copyOf(value, value.length))
                .toList();
        if (playerState != null
                && !playerState.snapshotId().equals(manifest.snapshotId())) {
            throw new IllegalArgumentException(
                    "Player baseline belongs to a different Snapshot");
        }
    }

    @Override
    public List<byte[]> payloads() {
        return payloads.stream().map(value -> Arrays.copyOf(value, value.length)).toList();
    }
}
