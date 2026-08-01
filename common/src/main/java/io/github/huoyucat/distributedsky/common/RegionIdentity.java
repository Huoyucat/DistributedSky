package io.github.huoyucat.distributedsky.common;

import java.util.Objects;
import java.util.UUID;

public record RegionIdentity(
        UUID worldId,
        String dimension,
        int regionX,
        int regionZ
) {
    public RegionIdentity {
        Objects.requireNonNull(worldId, "worldId");
        Objects.requireNonNull(dimension, "dimension");
    }

    public RegionBounds bounds() {
        return new RegionBounds(regionX, regionZ);
    }
}
