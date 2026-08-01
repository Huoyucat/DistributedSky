package io.github.huoyucat.distributedsky.common;

import java.util.Objects;
import java.util.UUID;

/**
 * Closes the semantic menu session without exposing a Worker-local container
 * id to Central.
 */
public record ContainerClosePayload(UUID menuSessionId) {
    public ContainerClosePayload {
        Objects.requireNonNull(menuSessionId, "menuSessionId");
    }
}
