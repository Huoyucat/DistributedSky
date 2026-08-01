package io.github.huoyucat.distributedsky.common;

import java.util.Objects;
import java.util.UUID;

/**
 * Semantic container click. The menu session UUID is stable across processes;
 * the Worker-local numeric container id is deliberately not part of the wire
 * protocol.
 */
public record ContainerClickPayload(
        UUID menuSessionId,
        int stateId,
        int slot,
        int button,
        Input input
) {
    public ContainerClickPayload {
        Objects.requireNonNull(menuSessionId, "menuSessionId");
        Objects.requireNonNull(input, "input");
        if (stateId < 0) {
            throw new IllegalArgumentException("stateId cannot be negative");
        }
        if (slot < Short.MIN_VALUE || slot > Short.MAX_VALUE) {
            throw new IllegalArgumentException("slot does not fit the vanilla packet");
        }
        if (button < Byte.MIN_VALUE || button > Byte.MAX_VALUE) {
            throw new IllegalArgumentException("button does not fit the vanilla packet");
        }
    }

    public enum Input {
        PICKUP,
        QUICK_MOVE,
        SWAP,
        CLONE,
        THROW,
        QUICK_CRAFT,
        PICKUP_ALL
    }
}
