package io.github.huoyucat.distributedsky.common;

import java.io.IOException;
import java.nio.file.Path;
import java.util.UUID;

public record SnapshotLayout(Path exchangeDirectory) {
    public SnapshotLayout {
        exchangeDirectory = exchangeDirectory.toAbsolutePath().normalize();
    }

    public Path jobsDirectory() {
        return exchangeDirectory.resolve("jobs");
    }

    public Path job(UUID jobId) {
        return jobsDirectory().resolve(jobId.toString());
    }

    public Path input(UUID jobId) {
        return job(jobId).resolve("input");
    }

    public Path output(UUID jobId) {
        return job(jobId).resolve("output");
    }

    public Path marker(UUID jobId, SnapshotState state) {
        return job(jobId).resolve(state.name());
    }

    public static Path resolvePayload(Path root, String relative) throws ProtocolException {
        if (relative == null || relative.isBlank()) {
            throw new ProtocolException("Snapshot path is blank");
        }
        Path candidate = Path.of(relative);
        if (candidate.isAbsolute()) {
            throw new ProtocolException("Absolute snapshot path is forbidden: " + relative);
        }
        Path normalizedRoot = root.toAbsolutePath().normalize();
        Path resolved = normalizedRoot.resolve(candidate).normalize();
        if (!resolved.startsWith(normalizedRoot) || candidate.normalize().startsWith("..")) {
            throw new ProtocolException("Snapshot path escapes its root: " + relative);
        }
        return resolved;
    }

    public static void requireNoSymbolicLinks(Path root, Path file) throws IOException, ProtocolException {
        Path normalizedRoot = root.toAbsolutePath().normalize();
        Path cursor = file.toAbsolutePath().normalize();
        if (!cursor.startsWith(normalizedRoot)) {
            throw new ProtocolException("Path escapes snapshot root: " + file);
        }
        while (cursor != null && cursor.startsWith(normalizedRoot)) {
            if (java.nio.file.Files.isSymbolicLink(cursor)) {
                throw new ProtocolException("Symbolic links are forbidden in snapshots: " + cursor);
            }
            if (cursor.equals(normalizedRoot)) {
                break;
            }
            cursor = cursor.getParent();
        }
    }
}
