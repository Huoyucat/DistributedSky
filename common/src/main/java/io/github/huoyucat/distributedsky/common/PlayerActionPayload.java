package io.github.huoyucat.distributedsky.common;

import java.util.Objects;

public record PlayerActionPayload(
        Action action,
        int x,
        int y,
        int z,
        Face face,
        int sequence
) {
    public PlayerActionPayload {
        Objects.requireNonNull(action, "action");
        Objects.requireNonNull(face, "face");
        if (sequence < 0) {
            throw new IllegalArgumentException("Block action sequence cannot be negative");
        }
    }

    public enum Action {
        START_DESTROY_BLOCK,
        ABORT_DESTROY_BLOCK,
        STOP_DESTROY_BLOCK,
        DROP_ALL_ITEMS,
        DROP_ITEM,
        RELEASE_USE_ITEM,
        SWAP_ITEM_WITH_OFFHAND
    }

    public enum Face {
        DOWN,
        UP,
        NORTH,
        SOUTH,
        WEST,
        EAST
    }
}
