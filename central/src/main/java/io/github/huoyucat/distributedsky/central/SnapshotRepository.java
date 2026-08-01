package io.github.huoyucat.distributedsky.central;

import io.github.huoyucat.distributedsky.common.AtomicFiles;
import io.github.huoyucat.distributedsky.common.JsonCodec;
import io.github.huoyucat.distributedsky.common.ProtocolException;
import io.github.huoyucat.distributedsky.common.SnapshotManifestV2;
import io.github.huoyucat.distributedsky.common.SnapshotV2Validator;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

public final class SnapshotRepository {
    private static final Set<String> MANIFEST_FIELDS = Set.of(
            "protocolVersion", "snapshotId", "snapshotGeneration", "shard",
            "stateRevision", "committedTick", "headFrameHash", "haloHash",
            "buildFingerprint", "datapackFingerprint", "createdAt",
            "components", "bootstrapFiles");
    private static final Set<String> PLAYER_FIELDS = Set.of(
            "protocolVersion", "snapshotId", "playerId", "ownershipEpoch",
            "lastAppliedSeq", "stateHash", "payloadHash", "payloadLength");

    private SnapshotRepository() {
    }

    public static Path publish(CentralPaths paths, SnapshotBundle bundle)
            throws IOException, ProtocolException {
        String shardId = bundle.manifest().shard().shardId();
        Path root = paths.snapshotsDirectory(shardId);
        Files.createDirectories(root);
        AtomicFiles.requireAtomicMove(root);
        String name = "%020d-%s".formatted(
                bundle.manifest().snapshotGeneration(), bundle.manifest().snapshotId());
        Path target = root.resolve(name);
        Path staging = root.resolve("." + name + ".tmp-" + UUID.randomUUID());
        Files.createDirectories(staging);
        try {
            List<byte[]> payloads = bundle.payloads();
            for (int index = 0; index < payloads.size(); index++) {
                AtomicFiles.writeBytes(
                        staging.resolve("payload-%03d.bin".formatted(index)),
                        payloads.get(index));
            }
            JsonCodec.write(staging.resolve("manifest.json"), bundle.manifest());
            if (bundle.playerState() != null) {
                bundle.playerState().validate(bundle.manifest().snapshotId());
                JsonCodec.write(
                        staging.resolve("player.json"),
                        bundle.playerState().metadata());
                AtomicFiles.writeBytes(
                        staging.resolve("player.bin"),
                        bundle.playerState().payload());
            }
            SnapshotV2Validator.validatePayloads(bundle.manifest(), payloads);
            AtomicFiles.moveDirectory(staging, target);
            AtomicFiles.writeString(
                    root.resolve("CURRENT"), name + System.lineSeparator());
            retainNewest(root, 2);
            return target;
        } finally {
            if (Files.exists(staging)) {
                AtomicFiles.deleteTree(staging);
            }
        }
    }

    public static SnapshotBundle load(
            CentralPaths paths,
            String shardId,
            long snapshotGeneration,
            UUID snapshotId
    ) throws IOException, ProtocolException {
        String name = "%020d-%s".formatted(snapshotGeneration, snapshotId);
        Path directory = paths.snapshotsDirectory(shardId).resolve(name)
                .toAbsolutePath().normalize();
        Path root = paths.snapshotsDirectory(shardId).toAbsolutePath().normalize();
        if (!directory.startsWith(root)
                || !Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)
                || Files.isSymbolicLink(directory)) {
            throw new ProtocolException("Snapshot directory is missing or unsafe: " + directory);
        }
        Path manifestFile = directory.resolve("manifest.json");
        if (!Files.isRegularFile(manifestFile, LinkOption.NOFOLLOW_LINKS)
                || Files.isSymbolicLink(manifestFile)) {
            throw new ProtocolException("Snapshot manifest is missing or unsafe: " + manifestFile);
        }
        SnapshotManifestV2 manifest = JsonCodec.readStrict(
                manifestFile, SnapshotManifestV2.class, MANIFEST_FIELDS);
        if (!manifest.snapshotId().equals(snapshotId)
                || manifest.snapshotGeneration() != snapshotGeneration
                || !manifest.shard().shardId().equals(shardId)) {
            throw new ProtocolException("Snapshot identity differs from registry state");
        }

        int payloadCount = manifest.components().stream()
                .filter(component -> !component.absent())
                .mapToInt(component -> component.payloadIndex() + 1)
                .max().orElse(0);
        payloadCount = Math.max(payloadCount, manifest.bootstrapFiles().stream()
                .mapToInt(file -> file.payloadIndex() + 1)
                .max().orElse(0));
        List<byte[]> payloads = new ArrayList<>(payloadCount);
        Set<String> expected = new HashSet<>();
        expected.add("manifest.json");
        for (int index = 0; index < payloadCount; index++) {
            String fileName = "payload-%03d.bin".formatted(index);
            Path payloadFile = directory.resolve(fileName);
            if (!Files.isRegularFile(payloadFile, LinkOption.NOFOLLOW_LINKS)
                    || Files.isSymbolicLink(payloadFile)) {
                throw new ProtocolException("Snapshot payload is missing or unsafe: " + fileName);
            }
            expected.add(fileName);
            payloads.add(Files.readAllBytes(payloadFile));
        }
        PlayerSnapshotState playerState = null;
        Path playerMetadata = directory.resolve("player.json");
        Path playerPayload = directory.resolve("player.bin");
        boolean hasPlayerMetadata = Files.exists(playerMetadata);
        boolean hasPlayerPayload = Files.exists(playerPayload);
        if (hasPlayerMetadata != hasPlayerPayload) {
            throw new ProtocolException(
                    "Snapshot has an incomplete player baseline");
        }
        if (hasPlayerMetadata) {
            if (!Files.isRegularFile(
                    playerMetadata, LinkOption.NOFOLLOW_LINKS)
                    || !Files.isRegularFile(
                    playerPayload, LinkOption.NOFOLLOW_LINKS)
                    || Files.isSymbolicLink(playerMetadata)
                    || Files.isSymbolicLink(playerPayload)) {
                throw new ProtocolException(
                        "Snapshot player baseline is unsafe");
            }
            PlayerSnapshotState.Metadata metadata = JsonCodec.readStrict(
                    playerMetadata,
                    PlayerSnapshotState.Metadata.class,
                    PLAYER_FIELDS);
            playerState = metadata.withPayload(
                    Files.readAllBytes(playerPayload));
            playerState.validate(snapshotId);
            expected.add("player.json");
            expected.add("player.bin");
        }
        try (var entries = Files.list(directory)) {
            for (Path entry : entries.toList()) {
                if (Files.isSymbolicLink(entry)
                        || !Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)
                        || !expected.contains(entry.getFileName().toString())) {
                    throw new ProtocolException("Unknown or unsafe Snapshot entry: " + entry);
                }
            }
        }
        SnapshotV2Validator.validatePayloads(manifest, payloads);
        return new SnapshotBundle(manifest, payloads, playerState);
    }

    private static void retainNewest(Path root, int count) throws IOException {
        try (var entries = Files.list(root)) {
            List<Path> snapshots = entries
                    .filter(Files::isDirectory)
                    .filter(path -> !path.getFileName().toString().startsWith("."))
                    .sorted(Comparator.comparing(
                            (Path path) -> path.getFileName().toString()).reversed())
                    .toList();
            for (int index = count; index < snapshots.size(); index++) {
                AtomicFiles.deleteTree(snapshots.get(index));
            }
        }
    }
}
