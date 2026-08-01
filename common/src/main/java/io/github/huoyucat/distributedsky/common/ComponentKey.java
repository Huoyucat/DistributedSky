package io.github.huoyucat.distributedsky.common;

import java.util.Objects;

public record ComponentKey(ComponentKind kind, ChunkCoordinate chunk)
        implements Comparable<ComponentKey> {
    public ComponentKey {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(chunk, "chunk");
    }

    @Override
    public int compareTo(ComponentKey other) {
        int kindOrder = kind.compareTo(other.kind);
        return kindOrder != 0 ? kindOrder : chunk.compareTo(other.chunk);
    }
}
