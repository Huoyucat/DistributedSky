package io.github.huoyucat.distributedsky.common;

public record BlockCoordinate(int x, int y, int z) {
    public ChunkCoordinate chunk() {
        return ChunkCoordinate.fromBlock(x, z);
    }
}
