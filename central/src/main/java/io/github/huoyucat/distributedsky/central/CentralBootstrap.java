package io.github.huoyucat.distributedsky.central;

import io.github.huoyucat.distributedsky.common.JsonCodec;
import io.github.huoyucat.distributedsky.common.ProtocolException;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.entrypoint.PreLaunchEntrypoint;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.util.Set;

public final class CentralBootstrap implements PreLaunchEntrypoint {
    private static final Logger LOGGER = LoggerFactory.getLogger("DistributedSky Central");
    private static final Set<String> STATE_FIELDS = Set.of(
            "protocolVersion", "worldId", "registryRevision", "shards", "updatedAt");
    private static final Set<String> LEGACY_STATE_FIELDS = Set.of(
            "worldId", "state", "revision", "jobId", "lastError",
            "failureStage", "backupDirectory", "liveFilesChanged", "updatedAt");
    private static volatile CentralPaths paths;
    private static volatile CentralConfig config;
    private static volatile CentralRegistryState state;

    @Override
    public void onPreLaunch() {
        try {
            paths = CentralPaths.resolve(FabricLoader.getInstance().getGameDir());
            config = CentralConfig.loadOrCreate(paths.configFile());
            if (Files.exists(paths.stateFile())) {
                com.google.gson.JsonObject root = com.google.gson.JsonParser
                        .parseString(Files.readString(paths.stateFile()))
                        .getAsJsonObject();
                if (root.has("protocolVersion")) {
                int legacyProtocol = root.get("protocolVersion").getAsInt();
                if (legacyProtocol == io.github.huoyucat.distributedsky.common.ProtocolConstants
                        .PROTOCOL_VERSION_LEGACY_V2
                        && root.has("shards")
                        && root.get("shards").isJsonArray()
                        && root.get("shards").getAsJsonArray().isEmpty()) {
                    state = new CentralRegistryState(
                            io.github.huoyucat.distributedsky.common.ProtocolConstants
                                    .PROTOCOL_VERSION,
                            java.util.UUID.fromString(root.get("worldId").getAsString()),
                            Math.max(1L, root.get("registryRevision").getAsLong()),
                            java.util.List.of(),
                            java.time.Instant.now());
                    JsonCodec.write(paths.stateFile(), state);
                    LOGGER.warn("[DistributedSky Central] Migrated idle protocol v2 state to v3");
                } else {
                    state = JsonCodec.readStrict(
                            paths.stateFile(), CentralRegistryState.class, STATE_FIELDS);
                }
                } else {
                    CentralState legacy = JsonCodec.readStrict(
                            paths.stateFile(), CentralState.class, LEGACY_STATE_FIELDS);
                    if (legacy.state() != CentralRegionState.ACTIVE
                            || legacy.jobId() != null
                            || legacy.liveFilesChanged()) {
                        throw new ProtocolException(
                                "Protocol v1 state/jobs must be resolved before upgrading: "
                                        + legacy.state());
                    }
                    state = new CentralRegistryState(
                            io.github.huoyucat.distributedsky.common.ProtocolConstants
                                    .PROTOCOL_VERSION,
                            legacy.worldId(),
                            Math.max(1, legacy.revision()),
                            java.util.List.of(),
                            java.time.Instant.now());
                    JsonCodec.write(paths.stateFile(), state);
                    LOGGER.warn(
                            "[DistributedSky Central] Migrated idle protocol v1 state; retained worldId={}",
                            state.worldId());
                }
                state.validate();
                FreezeGuard.restore(state);
                if (!FreezeGuard.frozenShards().isEmpty()) {
                    LOGGER.warn(
                            "[DistributedSky Central] Restored {} frozen shard guards before world load",
                            FreezeGuard.frozenShards().size());
                }
            }
        } catch (IOException | ProtocolException | RuntimeException exception) {
            throw new IllegalStateException(
                    "[DistributedSky Central] Protocol v3 pre-launch safety initialization failed. "
                            + "v2 state/jobs must be resolved before upgrading.",
                    exception);
        }
    }

    public static CentralPaths paths() {
        return paths;
    }

    public static CentralConfig config() {
        return config;
    }

    public static CentralRegistryState state() {
        return state;
    }

    public static void setState(CentralRegistryState value) {
        state = value;
    }

    public static Set<String> stateFields() {
        return STATE_FIELDS;
    }
}
