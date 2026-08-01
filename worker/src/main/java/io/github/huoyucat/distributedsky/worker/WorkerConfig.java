package io.github.huoyucat.distributedsky.worker;

import io.github.huoyucat.distributedsky.common.JsonCodec;
import io.github.huoyucat.distributedsky.common.ProtocolConstants;
import io.github.huoyucat.distributedsky.common.ProtocolException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

public record WorkerConfig(
        boolean networkEnabled,
        String workerId,
        String centralHost,
        int centralPort,
        String keyStorePath,
        String keyStorePasswordEnv,
        String trustStorePath,
        String trustStorePasswordEnv,
        int bootstrapWaitSeconds,
        boolean autoShutdown,
        int frameTicks,
        int haloRadius,
        boolean disableNether,
        boolean disableEnd,
        boolean rejectPlayerLogins
) {
    private static final Set<String> FIELDS = Set.of(
            "networkEnabled", "workerId", "centralHost", "centralPort",
            "keyStorePath", "keyStorePasswordEnv",
            "trustStorePath", "trustStorePasswordEnv",
            "bootstrapWaitSeconds", "autoShutdown", "frameTicks", "haloRadius",
            "disableNether", "disableEnd", "rejectPlayerLogins"
    );

    public static WorkerConfig defaults() {
        return new WorkerConfig(
                false,
                "worker-a",
                "127.0.0.1",
                25570,
                "config/dsky-worker-identity.p12",
                "DSKY_WORKER_KEYSTORE_PASSWORD",
                "config/dsky-central-ca.p12",
                "DSKY_WORKER_TRUSTSTORE_PASSWORD",
                120,
                true,
                ProtocolConstants.FRAME_TICKS,
                ProtocolConstants.HALO_RADIUS,
                true,
                true,
                true
        );
    }

    public static WorkerConfig loadOrCreate(Path path) throws IOException, ProtocolException {
        if (!Files.exists(path)) {
            WorkerConfig defaults = defaults();
            JsonCodec.write(path, defaults);
            return defaults;
        }
        WorkerConfig config = JsonCodec.readStrict(path, WorkerConfig.class, FIELDS);
        if (config.frameTicks() == LEGACY_V2_FRAME_TICKS) {
            WorkerConfig migrated = new WorkerConfig(
                    config.networkEnabled(),
                    config.workerId(),
                    config.centralHost(),
                    config.centralPort(),
                    config.keyStorePath(),
                    config.keyStorePasswordEnv(),
                    config.trustStorePath(),
                    config.trustStorePasswordEnv(),
                    config.bootstrapWaitSeconds(),
                    config.autoShutdown(),
                    ProtocolConstants.FRAME_TICKS,
                    config.haloRadius(),
                    config.disableNether(),
                    config.disableEnd(),
                    config.rejectPlayerLogins());
            JsonCodec.write(path, migrated);
            config = migrated;
        }
        config.validate();
        return config;
    }

    private static final int LEGACY_V2_FRAME_TICKS = 20;

    public void validate() throws ProtocolException {
        try {
            io.github.huoyucat.distributedsky.common.ShardDefinition.requireId(
                    workerId, "workerId");
        } catch (IllegalArgumentException exception) {
            throw new ProtocolException(exception.getMessage(), exception);
        }
        if (centralHost == null || centralHost.isBlank()
                || centralPort < 1 || centralPort > 65535
                || bootstrapWaitSeconds < 10 || bootstrapWaitSeconds > 3600) {
            throw new ProtocolException("Invalid Central endpoint/bootstrap timeout");
        }
        if (frameTicks != ProtocolConstants.FRAME_TICKS
                || haloRadius != ProtocolConstants.HALO_RADIUS) {
            throw new ProtocolException("Worker frameTicks/haloRadius are fixed");
        }
        if (!disableNether || !disableEnd || !rejectPlayerLogins) {
            throw new ProtocolException(
                    "Worker dimension and player safety options must remain enabled");
        }
        if (networkEnabled) {
            requireText(keyStorePath, "keyStorePath");
            requireText(keyStorePasswordEnv, "keyStorePasswordEnv");
            requireText(trustStorePath, "trustStorePath");
            requireText(trustStorePasswordEnv, "trustStorePasswordEnv");
        }
    }

    public Path resolve(Path gameDirectory, String configured) throws ProtocolException {
        Path candidate = Path.of(configured);
        Path resolved = candidate.isAbsolute()
                ? candidate.normalize()
                : gameDirectory.resolve(candidate).toAbsolutePath().normalize();
        if (!Files.isRegularFile(resolved)) {
            throw new ProtocolException("TLS file does not exist: " + resolved);
        }
        return resolved;
    }

    private static void requireText(String value, String field) throws ProtocolException {
        if (value == null || value.isBlank()) {
            throw new ProtocolException(field + " is blank");
        }
    }
}
