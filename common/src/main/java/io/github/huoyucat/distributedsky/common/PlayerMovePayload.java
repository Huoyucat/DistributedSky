package io.github.huoyucat.distributedsky.common;

/**
 * Stable, Minecraft-independent form of the vanilla movement packet family.
 */
public record PlayerMovePayload(
        boolean hasPosition,
        boolean hasRotation,
        double x,
        double y,
        double z,
        float yaw,
        float pitch,
        boolean onGround,
        boolean horizontalCollision
) {
    private static final double MAX_COORDINATE = 30_000_000.0;

    public PlayerMovePayload {
        /*
         * Vanilla also sends StatusOnly movement packets. They carry only the
         * on-ground and horizontal-collision flags, and are gameplay-relevant
         * for fall damage and movement validation on the Worker.
         */
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
                || !Float.isFinite(yaw) || !Float.isFinite(pitch)) {
            throw new IllegalArgumentException("Movement contains a non-finite value");
        }
        if (hasPosition
                && (Math.abs(x) > MAX_COORDINATE
                || Math.abs(z) > MAX_COORDINATE
                || Math.abs(y) > MAX_COORDINATE)) {
            throw new IllegalArgumentException("Movement coordinate is outside world bounds");
        }
    }
}
