package io.github.huoyucat.distributedsky.common;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FileSafetyTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void hashesKnownContent() throws Exception {
        Path file = temporaryDirectory.resolve("hello.txt");
        Files.writeString(file, "hello\n");
        assertEquals("5891b5b522d5df086d0ff0b110fbd9d21bb4fc7163af34d08286a2e846f6be03",
                SnapshotHash.sha256(file));
    }

    @Test
    void atomicallyReplacesFileAndCreatesExclusiveMarker() throws Exception {
        Path file = temporaryDirectory.resolve("state.json");
        AtomicFiles.writeString(file, "first");
        AtomicFiles.writeString(file, "second");
        assertEquals("second", Files.readString(file));

        Path marker = temporaryDirectory.resolve("READY");
        AtomicFiles.createMarker(marker, "ready\n");
        assertTrue(Files.exists(marker));
        assertThrows(java.io.IOException.class, () -> AtomicFiles.createMarker(marker, "again"));
    }

    @Test
    void rejectsPathEscape() {
        assertThrows(ProtocolException.class,
                () -> SnapshotLayout.resolvePayload(temporaryDirectory, "../outside"));
        assertThrows(ProtocolException.class,
                () -> SnapshotLayout.resolvePayload(temporaryDirectory, "/absolute"));
    }

    @Test
    void detectsMissingAndMismatchedPayload() throws Exception {
        Files.writeString(temporaryDirectory.resolve("level.dat"), "real");
        Path worldGen = temporaryDirectory.resolve(ProtocolConstants.WORLD_GEN_SETTINGS);
        Files.createDirectories(worldGen.getParent());
        Files.writeString(worldGen, "world-gen");
        String worldGenHash = SnapshotHash.sha256(worldGen);
        SnapshotManifest wrongHash = ready(Map.of(
                "level.dat", "0".repeat(64),
                ProtocolConstants.WORLD_GEN_SETTINGS, worldGenHash));
        assertThrows(ProtocolException.class,
                () -> SnapshotValidator.validatePayload(temporaryDirectory, wrongHash));

        Files.delete(temporaryDirectory.resolve("level.dat"));
        SnapshotManifest missing = ready(Map.of(
                "level.dat", "1".repeat(64),
                ProtocolConstants.WORLD_GEN_SETTINGS, worldGenHash));
        assertThrows(ProtocolException.class,
                () -> SnapshotValidator.validatePayload(temporaryDirectory, missing));
    }

    @Test
    void deletesOnlyNarrowTree() throws Exception {
        Path nested = temporaryDirectory.resolve("a/b/c");
        Files.createDirectories(nested);
        Files.writeString(nested.resolve("file"), "x");
        AtomicFiles.deleteTree(temporaryDirectory.resolve("a"));
        assertFalse(Files.exists(temporaryDirectory.resolve("a")));
    }

    private static SnapshotManifest ready(Map<String, String> hashes) {
        var completeHashes = new java.util.TreeMap<>(hashes);
        completeHashes.put(
                ProtocolConstants.WORLD_GEN_SETTINGS,
                hashes.getOrDefault(ProtocolConstants.WORLD_GEN_SETTINGS, "2".repeat(64)));
        return new SnapshotManifest(
                1, UUID.randomUUID(), UUID.randomUUID(), ProtocolConstants.DIMENSION,
                0, 0, 1, 200, Instant.now(), SnapshotState.READY,
                completeHashes, List.copyOf(ProtocolConstants.REGION_FILES), null
        );
    }
}
