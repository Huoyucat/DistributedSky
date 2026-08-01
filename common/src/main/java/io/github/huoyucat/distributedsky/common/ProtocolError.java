package io.github.huoyucat.distributedsky.common;

import java.time.Instant;
import java.util.Objects;

public record ProtocolError(String code, String message, boolean fatal, Instant occurredAt) {
    public ProtocolError {
        Objects.requireNonNull(code, "code");
        Objects.requireNonNull(message, "message");
        Objects.requireNonNull(occurredAt, "occurredAt");
    }
}
