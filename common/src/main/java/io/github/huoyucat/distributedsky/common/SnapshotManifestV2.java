package io.github.huoyucat.distributedsky.common;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

public record SnapshotManifestV2(
        int protocolVersion,
        UUID snapshotId,
        long snapshotGeneration,
        ShardDefinition shard,
        long stateRevision,
        long committedTick,
        String headFrameHash,
        String haloHash,
        String buildFingerprint,
        String datapackFingerprint,
        Instant createdAt,
        List<SnapshotComponent> components,
        List<BootstrapFile> bootstrapFiles
) {
    public SnapshotManifestV2 {
        Objects.requireNonNull(snapshotId, "snapshotId");
        Objects.requireNonNull(shard, "shard");
        Objects.requireNonNull(createdAt, "createdAt");
        requireHash(headFrameHash, "headFrameHash");
        requireHash(haloHash, "haloHash");
        requireHash(buildFingerprint, "buildFingerprint");
        requireHash(datapackFingerprint, "datapackFingerprint");
        components = List.copyOf(Objects.requireNonNull(components, "components"));
        bootstrapFiles = List.copyOf(Objects.requireNonNull(bootstrapFiles, "bootstrapFiles"));
        if (protocolVersion != ProtocolConstants.PROTOCOL_VERSION) {
            throw new IllegalArgumentException("Unsupported protocolVersion: " + protocolVersion);
        }
        if (snapshotGeneration < 1 || stateRevision < 1 || committedTick < 0) {
            throw new IllegalArgumentException("Snapshot counters are invalid");
        }
        List<SnapshotComponent> sorted = components.stream().sorted().toList();
        if (!components.equals(sorted)) {
            throw new IllegalArgumentException("Snapshot components must be sorted");
        }
        Set<ComponentKey> keys = new HashSet<>();
        for (SnapshotComponent component : components) {
            if (!keys.add(component.key())) {
                throw new IllegalArgumentException("Duplicate component: " + component.key());
            }
            if (!shard.containsHalo(component.key().chunk().x(), component.key().chunk().z())) {
                throw new IllegalArgumentException("Component is outside the halo: " + component.key());
            }
        }
        int required = (shard.haloRadius() * 2 + 1);
        required = required * required * ComponentKind.values().length;
        if (components.size() != required) {
            throw new IllegalArgumentException("Snapshot must represent all " + required
                    + " chunk/entity/POI halo components");
        }
        if (!bootstrapFiles.equals(bootstrapFiles.stream().sorted().toList())) {
            throw new IllegalArgumentException("Bootstrap files must be sorted");
        }
        Set<String> paths = new HashSet<>();
        boolean levelDat = false;
        boolean worldGenSettings = false;
        for (BootstrapFile file : bootstrapFiles) {
            if (!paths.add(file.relativePath())) {
                throw new IllegalArgumentException(
                        "Duplicate bootstrap file: " + file.relativePath());
            }
            levelDat |= file.relativePath().equals("level.dat");
            worldGenSettings |= file.relativePath().equals(
                    ProtocolConstants.WORLD_GEN_SETTINGS);
        }
        if (!levelDat || !worldGenSettings) {
            throw new IllegalArgumentException(
                    "Snapshot requires level.dat and world_gen_settings.dat");
        }
    }

    private static void requireHash(String value, String field) {
        if (!SnapshotHash.isSha256(value)) {
            throw new IllegalArgumentException(field + " is not a lowercase SHA-256");
        }
    }
}
