package io.github.huoyucat.distributedsky.central;

import io.github.huoyucat.distributedsky.common.ComponentKind;

import java.util.Objects;

public record WalComponent(
        ComponentKind kind,
        boolean beforeAbsent,
        String beforeStateHash,
        String beforePayloadHash,
        String beforeFile,
        boolean afterAbsent,
        String afterStateHash,
        String afterPayloadHash,
        String afterFile
) {
    public WalComponent {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(beforeStateHash, "beforeStateHash");
        Objects.requireNonNull(beforePayloadHash, "beforePayloadHash");
        Objects.requireNonNull(afterStateHash, "afterStateHash");
        Objects.requireNonNull(afterPayloadHash, "afterPayloadHash");
        if (beforeAbsent != (beforeFile == null)
                || afterAbsent != (afterFile == null)) {
            throw new IllegalArgumentException("WAL absent/file representation mismatch");
        }
    }
}
