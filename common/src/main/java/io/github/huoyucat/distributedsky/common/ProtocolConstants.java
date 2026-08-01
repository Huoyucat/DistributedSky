package io.github.huoyucat.distributedsky.common;

import java.util.Set;

public final class ProtocolConstants {
    public static final int PROTOCOL_VERSION_LEGACY_V1 = 1;
    public static final int PROTOCOL_VERSION_LEGACY_V2 = 2;
    public static final int PROTOCOL_VERSION = 3;
    public static final int FRAME_TICKS = 1;
    public static final int HALO_RADIUS = 2;
    public static final int LEASE_TTL_SECONDS = 30;
    public static final int HEARTBEAT_SECONDS = 5;
    public static final int LEASE_RENEW_SECONDS = 10;
    public static final int LEASE_START_GUARD_SECONDS = 10;
    public static final int PLAYER_TRANSFER_DEADLINE_SECONDS = 60;
    public static final int SNAPSHOT_FRAME_INTERVAL = 12000;
    public static final long SNAPSHOT_DELTA_BYTES = 64L * 1024L * 1024L;
    public static final int MAX_WIRE_METADATA_BYTES = 1024 * 1024;
    public static final int MAX_WIRE_PAYLOADS = 128;
    public static final int MAX_WIRE_PAYLOAD_BYTES = 64 * 1024 * 1024;
    public static final int MAX_WIRE_FRAME_BYTES = 256 * 1024 * 1024;
    public static final int JOURNAL_BATCH_TICKS = 10;
    public static final long JOURNAL_BATCH_BYTES = 4L * 1024L * 1024L;
    public static final int REGION_X = 0;
    public static final int REGION_Z = 0;
    public static final int REQUESTED_TICKS = 200;
    public static final String DIMENSION = "minecraft:overworld";
    public static final String VERSION = "0.3.0";
    public static final String ABSENT_HASH = "cf45448965c7c9754ed5e1f74c79c4cd112ebee7d505673ea2bc3ca21953b905";
    public static final String WORLD_GEN_SETTINGS =
            "data/minecraft/world_gen_settings.dat";
    public static final Set<String> REGION_FILES = Set.of(
            "region/r.0.0.mca",
            "entities/r.0.0.mca",
            "poi/r.0.0.mca"
    );

    private ProtocolConstants() {
    }
}
