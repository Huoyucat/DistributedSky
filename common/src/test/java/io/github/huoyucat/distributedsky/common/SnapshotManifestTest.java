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
import static org.junit.jupiter.api.Assertions.assertThrows;

class SnapshotManifestTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void roundTripsStrictJson() throws Exception {
        Path level = temporaryDirectory.resolve("level.dat");
        Files.writeString(level, "level");
        SnapshotManifest expected = ready(Map.of("level.dat", SnapshotHash.sha256(level)));
        Path manifestPath = temporaryDirectory.resolve("manifest.json");
        JsonCodec.write(manifestPath, expected);

        SnapshotManifest actual = SnapshotValidator.read(manifestPath);
        assertEquals(expected, actual);
    }

    @Test
    void rejectsUnknownFields() throws Exception {
        Path path = temporaryDirectory.resolve("manifest.json");
        Files.writeString(path, """
                {
                  "protocolVersion": 1,
                  "unexpected": true
                }
                """);
        assertThrows(ProtocolException.class, () -> SnapshotValidator.read(path));
    }

    @Test
    void rejectsMissingRegionSlot() {
        SnapshotManifest invalid = new SnapshotManifest(
                1, UUID.randomUUID(), UUID.randomUUID(), ProtocolConstants.DIMENSION,
                0, 0, 1, 200, Instant.now(), SnapshotState.READY,
                Map.of(
                        "level.dat", "0".repeat(64),
                        ProtocolConstants.WORLD_GEN_SETTINGS, "1".repeat(64)),
                List.of("entities/r.0.0.mca", "poi/r.0.0.mca"),
                null
        );
        assertThrows(ProtocolException.class, () -> SnapshotValidator.validateBaseline(invalid));
    }

    private static SnapshotManifest ready(Map<String, String> hashes) {
        var completeHashes = new java.util.TreeMap<>(hashes);
        completeHashes.putIfAbsent(
                ProtocolConstants.WORLD_GEN_SETTINGS, "2".repeat(64));
        return new SnapshotManifest(
                1,
                UUID.fromString("11111111-1111-1111-1111-111111111111"),
                UUID.fromString("22222222-2222-2222-2222-222222222222"),
                ProtocolConstants.DIMENSION,
                0,
                0,
                1,
                200,
                Instant.parse("2026-07-30T00:00:00Z"),
                SnapshotState.READY,
                completeHashes,
                List.copyOf(ProtocolConstants.REGION_FILES),
                null
        );
    }
}
