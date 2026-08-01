package io.github.huoyucat.distributedsky.common;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

public final class SnapshotValidator {
    public static final Set<String> MANIFEST_FIELDS = Set.of(
            "protocolVersion", "jobId", "worldId", "dimension", "regionX", "regionZ",
            "baseRevision", "requestedTicks", "createdAt", "state", "files",
            "absentFiles", "workerResult"
    );

    private SnapshotValidator() {
    }

    public static SnapshotManifest read(Path path) throws IOException, ProtocolException {
        SnapshotManifest manifest = JsonCodec.readStrict(path, SnapshotManifest.class, MANIFEST_FIELDS);
        validateBaseline(manifest);
        return manifest;
    }

    public static void validateBaseline(SnapshotManifest manifest) throws ProtocolException {
        if (manifest.protocolVersion() != ProtocolConstants.PROTOCOL_VERSION_LEGACY_V1) {
            throw new ProtocolException("Unsupported protocol version: " + manifest.protocolVersion());
        }
        if (!ProtocolConstants.DIMENSION.equals(manifest.dimension())) {
            throw new ProtocolException("Only minecraft:overworld is supported");
        }
        if (manifest.regionX() != ProtocolConstants.REGION_X
                || manifest.regionZ() != ProtocolConstants.REGION_Z) {
            throw new ProtocolException("Only Region (0,0) is supported");
        }
        if (manifest.requestedTicks() != ProtocolConstants.REQUESTED_TICKS) {
            throw new ProtocolException("requestedTicks must be exactly 200");
        }
        if (manifest.baseRevision() < 1) {
            throw new ProtocolException("baseRevision must be positive");
        }
        if (manifest.state() != SnapshotState.READY && manifest.state() != SnapshotState.COMPLETE) {
            throw new ProtocolException("Manifest state must be READY or COMPLETE, got " + manifest.state());
        }
        if (manifest.state() == SnapshotState.COMPLETE) {
            WorkerResult result = manifest.workerResult();
            if (result == null || !result.success()
                    || result.completedTicks() != manifest.requestedTicks()) {
                throw new ProtocolException("COMPLETE manifest does not prove exactly 200 ticks");
            }
            if (result.workerCompletedAt().isBefore(result.workerStartedAt())) {
                throw new ProtocolException("Worker completion time precedes start time");
            }
        } else if (manifest.workerResult() != null) {
            throw new ProtocolException("READY manifest must not contain workerResult");
        }

        Set<String> overlap = new HashSet<>(manifest.files().keySet());
        overlap.retainAll(manifest.absentFiles());
        if (!overlap.isEmpty()) {
            throw new ProtocolException("Files cannot be both present and absent: " + overlap);
        }
        for (String hash : manifest.files().values()) {
            if (!hash.matches("[0-9a-f]{64}")) {
                throw new ProtocolException("Invalid SHA-256 value: " + hash);
            }
        }
        for (String regionFile : ProtocolConstants.REGION_FILES) {
            if (!manifest.files().containsKey(regionFile)
                    && !manifest.absentFiles().contains(regionFile)) {
                throw new ProtocolException("Region slot is not represented: " + regionFile);
            }
        }
        if (manifest.state() == SnapshotState.READY && !manifest.files().containsKey("level.dat")) {
            throw new ProtocolException("READY snapshot is missing level.dat");
        }
        if (manifest.state() == SnapshotState.READY
                && !manifest.files().containsKey(ProtocolConstants.WORLD_GEN_SETTINGS)) {
            throw new ProtocolException(
                    "READY snapshot is missing Minecraft 26.2 world_gen_settings.dat");
        }
    }

    public static void validateIdentity(SnapshotManifest manifest,
                                        UUID jobId,
                                        UUID worldId,
                                        long revision) throws ProtocolException {
        if (!manifest.jobId().equals(jobId)) {
            throw new ProtocolException("Wrong jobId: expected " + jobId + ", got " + manifest.jobId());
        }
        if (!manifest.worldId().equals(worldId)) {
            throw new ProtocolException("Wrong worldId: expected " + worldId + ", got " + manifest.worldId());
        }
        if (manifest.baseRevision() != revision) {
            throw new ProtocolException("Stale revision: expected " + revision
                    + ", got " + manifest.baseRevision());
        }
    }

    public static void validatePayload(Path root, SnapshotManifest manifest)
            throws IOException, ProtocolException {
        boolean input = manifest.state() == SnapshotState.READY;
        Set<Path> represented = new HashSet<>();
        for (var entry : manifest.files().entrySet()) {
            String relative = normalizeRelative(entry.getKey());
            validateAllowed(relative, input);
            Path file = SnapshotLayout.resolvePayload(root, relative);
            SnapshotLayout.requireNoSymbolicLinks(root, file);
            if (!Files.isRegularFile(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                throw new ProtocolException("Snapshot file is missing: " + file);
            }
            String actual = SnapshotHash.sha256(file);
            if (!actual.equals(entry.getValue())) {
                throw new ProtocolException("SHA-256 mismatch for " + relative
                        + ": expected " + entry.getValue() + ", got " + actual);
            }
            represented.add(file.toAbsolutePath().normalize());
        }
        for (String absent : manifest.absentFiles()) {
            String relative = normalizeRelative(absent);
            if (!ProtocolConstants.REGION_FILES.contains(relative)) {
                throw new ProtocolException("Only Region slots may be absent: " + relative);
            }
            Path file = SnapshotLayout.resolvePayload(root, relative);
            SnapshotLayout.requireNoSymbolicLinks(root, file);
            if (Files.exists(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                throw new ProtocolException("File declared absent exists: " + file);
            }
        }

        try (var paths = Files.walk(root)) {
            for (Path file : paths.filter(path -> Files.isRegularFile(path,
                    java.nio.file.LinkOption.NOFOLLOW_LINKS)).toList()) {
                if (file.getFileName().toString().equals("manifest.json")) {
                    continue;
                }
                SnapshotLayout.requireNoSymbolicLinks(root, file);
                if (!represented.contains(file.toAbsolutePath().normalize())) {
                    throw new ProtocolException("Unmanifested payload file: " + file);
                }
            }
        }
    }

    private static String normalizeRelative(String value) throws ProtocolException {
        Path path = Path.of(value).normalize();
        String normalized = path.toString().replace('\\', '/');
        if (!normalized.equals(value) || normalized.startsWith("../") || normalized.equals("..")) {
            throw new ProtocolException("Non-canonical snapshot path: " + value);
        }
        return normalized;
    }

    private static void validateAllowed(String relative, boolean input) throws ProtocolException {
        if (ProtocolConstants.REGION_FILES.contains(relative)) {
            return;
        }
        if (input && (relative.equals("level.dat")
                || relative.equals(ProtocolConstants.WORLD_GEN_SETTINGS)
                || relative.startsWith("datapacks/"))) {
            return;
        }
        throw new ProtocolException("File is not allowed in this snapshot: "
                + relative.toLowerCase(Locale.ROOT));
    }
}
