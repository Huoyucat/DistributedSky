package io.github.huoyucat.distributedsky.common;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Vanilla-compatible effects a Worker computed during one TickFrame and wants
 * Central to mirror to the real visit-player client. Every reference MUST use
 * UUIDs (entity UUID, container token) imported/exported by Central; the
 * Worker is forbidden from putting its own internal integer entity/menu ids in
 * here. The Central adapter validates this by checking the effect verb and
 * reconstructing vanilla packets with its own allocated ids. Null on无人
 * TickFrames or when no effects happened.
 */
public record ClientEffectBatch(
        List<ClientEffect> effects
) {
    public static final String PLAYER_POSITION = "PLAYER_POSITION";
    public static final String POSITIONAL_SOUND = "POSITIONAL_SOUND";
    public static final String ENTITY_SOUND = "ENTITY_SOUND";
    public static final String ENTITY_ANIMATION = "ENTITY_ANIMATION";
    public static final String BLOCK_EVENT = "BLOCK_EVENT";
    public static final String LEVEL_EVENT = "LEVEL_EVENT";
    public static final String BLOCK_UPDATE = "BLOCK_UPDATE";
    public static final String BLOCK_ENTITY_UPDATE = "BLOCK_ENTITY_UPDATE";

    public ClientEffectBatch {
        if (effects == null) {
            effects = List.of();
        } else {
            effects = List.copyOf(effects);
        }
    }

    public record ClientEffect(
            String kind,
            UUID entityUuid,
            long posX,
            long posY,
            long posZ,
            String dataHash,
            int payloadIndex,
            long payloadLength
    ) {
        public ClientEffect {
            Objects.requireNonNull(kind, "kind");
            if (kind.isBlank() || kind.length() > 64) {
                throw new IllegalArgumentException("kind is blank or too long");
            }
            if (dataHash != null && !SnapshotHash.isSha256(dataHash)) {
                throw new IllegalArgumentException("dataHash is not a SHA-256");
            }
            if (dataHash == null) {
                dataHash = ProtocolConstants.ABSENT_HASH;
            }
        }
    }
}
