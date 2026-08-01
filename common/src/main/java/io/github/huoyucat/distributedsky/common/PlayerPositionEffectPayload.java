package io.github.huoyucat.distributedsky.common;

import java.util.List;

/**
 * Position correction without the Worker-local teleport acknowledgement id.
 * Central allocates that id when reconstructing the vanilla packet.
 */
public record PlayerPositionEffectPayload(
        double x,
        double y,
        double z,
        double velocityX,
        double velocityY,
        double velocityZ,
        float yaw,
        float pitch,
        List<String> relatives
) {
    public PlayerPositionEffectPayload {
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
                || !Double.isFinite(velocityX)
                || !Double.isFinite(velocityY)
                || !Double.isFinite(velocityZ)
                || !Float.isFinite(yaw) || !Float.isFinite(pitch)) {
            throw new IllegalArgumentException(
                    "Position correction contains a non-finite value");
        }
        relatives = relatives == null ? List.of() : List.copyOf(relatives);
    }
}
