package io.github.huoyucat.distributedsky.central;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import java.util.UUID;

public record CentralPaths(Path gameDirectory, Path worldDirectory, Path configFile, Path stateFile) {
    public static CentralPaths resolve(Path gameDirectory) throws IOException {
        Path game = gameDirectory.toAbsolutePath().normalize();
        Properties properties = new Properties();
        Path serverProperties = game.resolve("server.properties");
        if (Files.exists(serverProperties)) {
            try (Reader reader = Files.newBufferedReader(serverProperties, StandardCharsets.UTF_8)) {
                properties.load(reader);
            }
        }
        String levelName = properties.getProperty("level-name", "world").strip();
        if (levelName.isEmpty() || Path.of(levelName).isAbsolute() || levelName.contains("..")) {
            throw new IOException("Unsafe level-name in " + serverProperties + ": " + levelName);
        }
        Path world = game.resolve(levelName).normalize();
        if (!world.startsWith(game)) {
            throw new IOException("level-name escapes game directory: " + levelName);
        }
        return new CentralPaths(
                game,
                world,
                game.resolve("config/distributed-sky-central.json"),
                world.resolve("data/distributed-sky/central-state.json")
        );
    }

    public Path distributedSkyDirectory() {
        return stateFile.getParent();
    }

    public Path shardDirectory(String shardId) {
        return distributedSkyDirectory().resolve("shards").resolve(shardId);
    }

    public Path snapshotsDirectory(String shardId) {
        return shardDirectory(shardId).resolve("snapshots");
    }

    public Path walDirectory(String shardId) {
        return shardDirectory(shardId).resolve("wal");
    }

    public Path journalDirectory(String shardId, UUID baseSnapshotId) {
        return shardDirectory(shardId)
                .resolve("delta-journal")
                .resolve(baseSnapshotId.toString());
    }

    public Path playerTransfersDirectory() {
        return distributedSkyDirectory().resolve("player-transfers");
    }
}
