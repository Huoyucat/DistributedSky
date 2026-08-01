package io.github.huoyucat.distributedsky.central;

import io.github.huoyucat.distributedsky.common.JsonCodec;
import io.github.huoyucat.distributedsky.common.ProtocolConstants;
import io.github.huoyucat.distributedsky.common.ProtocolException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

public record CentralConfig(
        boolean networkEnabled,
        String listenHost,
        int listenPort,
        String keyStorePath,
        String keyStorePasswordEnv,
        String trustStorePath,
        String trustStorePasswordEnv,
        int frameTicks,
        int haloRadius,
        int leaseTtlSeconds,
        int heartbeatSeconds,
        int leaseRenewSeconds,
        int leaseStartGuardSeconds,
        int snapshotEveryFrames,
        long snapshotMaxDeltaBytes,
        boolean blockPlayersFromFrozenHalo,
        boolean createWriteAheadLogs
) {
    private static final Set<String> FIELDS = Set.of(
            "networkEnabled", "listenHost", "listenPort",
            "keyStorePath", "keyStorePasswordEnv",
            "trustStorePath", "trustStorePasswordEnv",
            "frameTicks", "haloRadius", "leaseTtlSeconds", "heartbeatSeconds",
            "leaseRenewSeconds", "leaseStartGuardSeconds",
            "snapshotEveryFrames", "snapshotMaxDeltaBytes",
            "blockPlayersFromFrozenHalo", "createWriteAheadLogs"
    );

    public static CentralConfig defaults() {
        return new CentralConfig(
                false,
                "0.0.0.0",
                25570,
                "config/dsky-central-identity.p12",
                "DSKY_CENTRAL_KEYSTORE_PASSWORD",
                "config/dsky-worker-ca.p12",
                "DSKY_CENTRAL_TRUSTSTORE_PASSWORD",
                ProtocolConstants.FRAME_TICKS,
                ProtocolConstants.HALO_RADIUS,
                ProtocolConstants.LEASE_TTL_SECONDS,
                ProtocolConstants.HEARTBEAT_SECONDS,
                ProtocolConstants.LEASE_RENEW_SECONDS,
                ProtocolConstants.LEASE_START_GUARD_SECONDS,
                ProtocolConstants.SNAPSHOT_FRAME_INTERVAL,
                ProtocolConstants.SNAPSHOT_DELTA_BYTES,
                true,
                true
        );
    }

    public static CentralConfig loadOrCreate(Path path) throws IOException, ProtocolException {
        if (!Files.exists(path)) {
            CentralConfig defaults = defaults();
            JsonCodec.write(path, defaults);
            return defaults;
        }
        CentralConfig config = JsonCodec.readStrict(path, CentralConfig.class, FIELDS);
        if (config.frameTicks() == LEGACY_V2_FRAME_TICKS
                || config.snapshotEveryFrames() == LEGACY_SNAPSHOT_FRAMES) {
            CentralConfig migrated = new CentralConfig(
                    config.networkEnabled(),
                    config.listenHost(),
                    config.listenPort(),
                    config.keyStorePath(),
                    config.keyStorePasswordEnv(),
                    config.trustStorePath(),
                    config.trustStorePasswordEnv(),
                    ProtocolConstants.FRAME_TICKS,
                    config.haloRadius(),
                    config.leaseTtlSeconds(),
                    config.heartbeatSeconds(),
                    config.leaseRenewSeconds(),
                    config.leaseStartGuardSeconds(),
                    ProtocolConstants.SNAPSHOT_FRAME_INTERVAL,
                    ProtocolConstants.SNAPSHOT_DELTA_BYTES,
                    config.blockPlayersFromFrozenHalo(),
                    config.createWriteAheadLogs());
            JsonCodec.write(path, migrated);
            config = migrated;
        }
        config.validate();
        return config;
    }

    private static final int LEGACY_V2_FRAME_TICKS = 20;
    private static final int LEGACY_SNAPSHOT_FRAMES = 300;

    public void validate() throws ProtocolException {
        if (listenHost == null || listenHost.isBlank()
                || listenPort < 1 || listenPort > 65535) {
            throw new ProtocolException("Invalid Central listen address");
        }
        if (frameTicks != ProtocolConstants.FRAME_TICKS
                || haloRadius != ProtocolConstants.HALO_RADIUS
                || leaseTtlSeconds != ProtocolConstants.LEASE_TTL_SECONDS
                || heartbeatSeconds != ProtocolConstants.HEARTBEAT_SECONDS
                || leaseRenewSeconds != ProtocolConstants.LEASE_RENEW_SECONDS
                || leaseStartGuardSeconds != ProtocolConstants.LEASE_START_GUARD_SECONDS) {
            throw new ProtocolException("Safety-critical frame/halo/lease settings are fixed");
        }
        if (snapshotEveryFrames != ProtocolConstants.SNAPSHOT_FRAME_INTERVAL
                || snapshotMaxDeltaBytes != ProtocolConstants.SNAPSHOT_DELTA_BYTES) {
            throw new ProtocolException("Snapshot compaction thresholds are fixed");
        }
        if (!blockPlayersFromFrozenHalo || !createWriteAheadLogs) {
            throw new ProtocolException("Frozen-halo blocking and WAL must remain enabled");
        }
        if (networkEnabled) {
            requireText(keyStorePath, "keyStorePath");
            requireText(keyStorePasswordEnv, "keyStorePasswordEnv");
            requireText(trustStorePath, "trustStorePath");
            requireText(trustStorePasswordEnv, "trustStorePasswordEnv");
        }
    }

    public Path resolve(Path gameDirectory, String configured) throws ProtocolException {
        if (configured == null || configured.isBlank()) {
            throw new ProtocolException("TLS path is blank");
        }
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
