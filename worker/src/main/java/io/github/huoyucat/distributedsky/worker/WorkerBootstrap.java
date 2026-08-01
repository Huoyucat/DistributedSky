package io.github.huoyucat.distributedsky.worker;

import io.github.huoyucat.distributedsky.common.AtomicFiles;
import io.github.huoyucat.distributedsky.common.BootstrapFile;
import io.github.huoyucat.distributedsky.common.ComponentKind;
import io.github.huoyucat.distributedsky.common.Minecraft26Storage;
import io.github.huoyucat.distributedsky.common.ProtocolException;
import io.github.huoyucat.distributedsky.common.SnapshotComponent;
import io.github.huoyucat.distributedsky.minecraft.CanonicalNbt;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.entrypoint.PreLaunchEntrypoint;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.storage.RegionFileStorage;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.Reader;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Properties;
import java.util.UUID;

/**
 * Connects to Central and materializes a shard before DedicatedServer reads
 * server.properties. Existing Worker worlds are never overwritten.
 */
public final class WorkerBootstrap implements PreLaunchEntrypoint {
    private static final Logger LOGGER = LoggerFactory.getLogger("DistributedSky Worker");
    /*
     * Do not reference Level.OVERWORLD here. preLaunch runs before Minecraft's
     * Bootstrap and initializing Level would initialize built-in registries too early.
     */
    private static final ResourceKey<Level> OVERWORLD_KEY = ResourceKey.create(
            Registries.DIMENSION,
            Identifier.withDefaultNamespace("overworld"));
    private static volatile WorkerBootstrapContext context;

    @Override
    public void onPreLaunch() {
        Path gameDirectory = FabricLoader.getInstance().getGameDir()
                .toAbsolutePath().normalize();
        WorkerNetworkClient network = null;
        try {
            WorkerConfig config = WorkerConfig.loadOrCreate(
                    gameDirectory.resolve("config/distributed-sky-worker.json"));
            if (!config.networkEnabled()) {
                context = new WorkerBootstrapContext(
                        gameDirectory, config, null, null, null, null, null);
                LOGGER.warn("[DistributedSky Worker] networkEnabled=false; Worker is idle");
                return;
            }
            network = WorkerNetworkClient.connect(gameDirectory, config);
            WorkerNetworkClient.Assignment assignment = network.awaitAssignment();
            String worldName = "dsky-worker-" + config.workerId()
                    + "-" + assignment.snapshot().snapshotId();
            Path world = gameDirectory.resolve(worldName);
            if (Files.exists(world, LinkOption.NOFOLLOW_LINKS)) {
                throw new ProtocolException(
                        "Refusing to reuse existing Worker world: " + world);
            }
            AtomicFiles.requireAtomicMove(gameDirectory);
            materializeWorld(
                    gameDirectory, world, assignment.snapshot(), assignment.payloads());
            updateServerProperties(gameDirectory, worldName);
            WorkerGuard.configure(assignment.snapshot().shard());
            context = new WorkerBootstrapContext(
                    gameDirectory,
                    config,
                    network,
                    assignment.snapshot(),
                    assignment.lease(),
                    world,
                    Instant.now());
            LOGGER.info("[DistributedSky Worker] Assigned shard={} revision={} tick={} world={}",
                    assignment.snapshot().shard().shardId(),
                    assignment.snapshot().stateRevision(),
                    assignment.snapshot().committedTick(),
                    world);
        } catch (Exception exception) {
            if (network != null) {
                try {
                    network.close();
                } catch (IOException closeError) {
                    exception.addSuppressed(closeError);
                }
            }
            throw new IllegalStateException(
                    "[DistributedSky Worker] Protocol v2 pre-launch assignment failed; "
                            + "no existing world was overwritten",
                    exception);
        }
    }

    public static WorkerBootstrapContext context() {
        return context;
    }

    private static void materializeWorld(
            Path gameDirectory,
            Path world,
            io.github.huoyucat.distributedsky.common.SnapshotManifestV2 snapshot,
            java.util.List<byte[]> payloads
    ) throws IOException, ProtocolException {
        Path staging = gameDirectory.resolve(
                "." + world.getFileName() + ".tmp-" + UUID.randomUUID());
        Files.createDirectories(staging);
        try {
            for (BootstrapFile file : snapshot.bootstrapFiles()) {
                Path target = io.github.huoyucat.distributedsky.common.SnapshotLayout
                        .resolvePayload(staging, file.relativePath());
                AtomicFiles.writeBytes(target, payloads.get(file.payloadIndex()));
            }
            for (ComponentKind kind : ComponentKind.values()) {
                Path folder = Minecraft26Storage.overworldDirectory(staging)
                        .resolve(kind.storageDirectory());
                Files.createDirectories(folder);
                RegionStorageInfo info = new RegionStorageInfo(
                        world.getFileName().toString(), OVERWORLD_KEY,
                        "distributed_sky_" + kind.name().toLowerCase());
                try (RegionFileStorage storage =
                             new RegionFileStorage(info, folder, true)) {
                    for (SnapshotComponent component : snapshot.components()) {
                        if (component.key().kind() != kind || component.absent()) {
                            continue;
                        }
                        storage.write(
                                new ChunkPos(
                                        component.key().chunk().x(),
                                        component.key().chunk().z()),
                                CanonicalNbt.decodePayload(
                                        payloads.get(component.payloadIndex())));
                    }
                    storage.flush();
                }
            }
            AtomicFiles.moveDirectory(staging, world);
        } finally {
            if (Files.exists(staging, LinkOption.NOFOLLOW_LINKS)) {
                AtomicFiles.deleteTree(staging);
            }
        }
    }

    private static void updateServerProperties(Path gameDirectory, String levelName)
            throws IOException {
        Path path = gameDirectory.resolve("server.properties");
        Properties properties = new Properties();
        if (Files.exists(path)) {
            try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
                properties.load(reader);
            }
        }
        properties.setProperty("level-name", levelName);
        properties.setProperty("server-ip", "127.0.0.1");
        properties.setProperty("server-port", "0");
        properties.setProperty("online-mode", "false");
        properties.setProperty("allow-nether", "false");
        properties.setProperty("pause-when-empty-seconds", "0");
        properties.setProperty("max-players", "1");
        properties.setProperty("sync-chunk-writes", "true");
        properties.setProperty("spawn-protection", "0");
        properties.setProperty("view-distance", "2");
        properties.setProperty("simulation-distance", "2");
        try (StringWriter writer = new StringWriter()) {
            properties.store(writer, "DistributedSky Worker v2 - managed atomically");
            AtomicFiles.writeString(path, writer.toString());
        }
    }
}
