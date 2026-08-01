package io.github.huoyucat.distributedsky.common;

import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

public record ShardDefinition(
        UUID worldId,
        String shardId,
        String dimension,
        BlockCoordinate markerPos,
        ChunkCoordinate ownedChunk,
        String workerId,
        int haloRadius
) {
    private static final Pattern ID = Pattern.compile("[a-z0-9][a-z0-9_-]{0,31}");

    public ShardDefinition {
        Objects.requireNonNull(worldId, "worldId");
        requireId(shardId, "shardId");
        Objects.requireNonNull(dimension, "dimension");
        Objects.requireNonNull(markerPos, "markerPos");
        Objects.requireNonNull(ownedChunk, "ownedChunk");
        requireId(workerId, "workerId");
        if (!ProtocolConstants.DIMENSION.equals(dimension)) {
            throw new IllegalArgumentException("Only minecraft:overworld is supported");
        }
        if (haloRadius != ProtocolConstants.HALO_RADIUS) {
            throw new IllegalArgumentException("haloRadius must be exactly "
                    + ProtocolConstants.HALO_RADIUS);
        }
        if (!markerPos.chunk().equals(ownedChunk)) {
            throw new IllegalArgumentException("The marker must be inside the owned chunk");
        }
    }

    public boolean owns(int chunkX, int chunkZ) {
        return ownedChunk.x() == chunkX && ownedChunk.z() == chunkZ;
    }

    public boolean containsHalo(int chunkX, int chunkZ) {
        return new ChunkCoordinate(chunkX, chunkZ).insideHalo(ownedChunk, haloRadius);
    }

    public boolean haloOverlaps(ShardDefinition other) {
        return ownedChunk.chebyshevDistance(other.ownedChunk)
                <= haloRadius + other.haloRadius;
    }

    public static void requireId(String value, String field) {
        Objects.requireNonNull(value, field);
        if (!ID.matcher(value).matches()) {
            throw new IllegalArgumentException(field
                    + " must match [a-z0-9][a-z0-9_-]{0,31}");
        }
    }
}
