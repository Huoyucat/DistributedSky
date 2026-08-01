package io.github.huoyucat.distributedsky.common;

/**
 * Current movement-key state from ServerboundPlayerInputPacket.
 */
public record PlayerControlsPayload(
        boolean forward,
        boolean backward,
        boolean left,
        boolean right,
        boolean jump,
        boolean shift,
        boolean sprint
) {
}
