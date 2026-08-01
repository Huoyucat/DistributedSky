package io.github.huoyucat.distributedsky.central;

import io.github.huoyucat.distributedsky.common.AtomicFiles;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.UUID;

/**
 * Removes journals whose acknowledged frames are already captured by a newer
 * Snapshot. Unknown entries and symbolic links are retained for audit rather
 * than being treated as recursive-delete targets.
 */
public final class DeltaJournalRetention {
    private DeltaJournalRetention() {
    }

    public static void retainCurrent(Path journalRoot, UUID currentSnapshotId)
            throws IOException {
        if (!Files.exists(journalRoot, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        if (!Files.isDirectory(journalRoot, LinkOption.NOFOLLOW_LINKS)
                || Files.isSymbolicLink(journalRoot)) {
            throw new IOException(
                    "Delta journal root is not a safe directory: "
                            + journalRoot);
        }
        try (var entries = Files.list(journalRoot)) {
            for (Path entry : entries.toList()) {
                if (Files.isSymbolicLink(entry)
                        || !Files.isDirectory(
                        entry, LinkOption.NOFOLLOW_LINKS)) {
                    continue;
                }
                UUID snapshotId;
                try {
                    snapshotId = UUID.fromString(
                            entry.getFileName().toString());
                } catch (IllegalArgumentException ignored) {
                    continue;
                }
                if (!snapshotId.equals(currentSnapshotId)) {
                    AtomicFiles.deleteTree(entry);
                }
            }
        }
    }
}
