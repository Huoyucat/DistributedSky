package io.github.huoyucat.distributedsky.central;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DeltaJournalRetentionTest {
    @Test
    void removesRetiredJournalsAndKeepsCurrentAndUnknownEntries(
            @TempDir Path root) throws Exception {
        UUID current = UUID.fromString(
                "00000000-0000-0000-0000-000000000001");
        UUID retired = UUID.fromString(
                "00000000-0000-0000-0000-000000000002");
        Path currentDirectory = Files.createDirectories(
                root.resolve(current.toString()));
        Path retiredDirectory = Files.createDirectories(
                root.resolve(retired.toString()));
        Files.writeString(currentDirectory.resolve("HEAD.json"), "current");
        Files.writeString(retiredDirectory.resolve("HEAD.json"), "retired");
        Path unknown = Files.createDirectories(root.resolve("manual-audit"));
        Files.writeString(unknown.resolve("note.txt"), "retain");
        Path unknownFile = root.resolve("README.txt");
        Files.writeString(unknownFile, "retain");

        DeltaJournalRetention.retainCurrent(root, current);

        assertTrue(Files.exists(currentDirectory));
        assertFalse(Files.exists(retiredDirectory));
        assertTrue(Files.exists(unknown));
        assertTrue(Files.exists(unknownFile));
    }

    @Test
    void missingRootIsAnIdempotentNoOp(@TempDir Path root) throws Exception {
        DeltaJournalRetention.retainCurrent(
                root.resolve("missing"), UUID.randomUUID());
        assertFalse(Files.exists(root.resolve("missing")));
    }
}
