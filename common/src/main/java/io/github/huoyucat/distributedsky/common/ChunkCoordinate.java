package io.github.huoyucat.distributedsky.common;

public record ChunkCoordinate(int x, int z) implements Comparable<ChunkCoordinate> {
    public static ChunkCoordinate fromBlock(int blockX, int blockZ) {
        return new ChunkCoordinate(Math.floorDiv(blockX, 16), Math.floorDiv(blockZ, 16));
    }

    public int chebyshevDistance(ChunkCoordinate other) {
        long dx = Math.abs((long) x - other.x);
        long dz = Math.abs((long) z - other.z);
        return Math.toIntExact(Math.max(dx, dz));
    }

    public boolean insideHalo(ChunkCoordinate center, int radius) {
        return chebyshevDistance(center) <= radius;
    }

    @Override
    public int compareTo(ChunkCoordinate other) {
        int xOrder = Integer.compare(x, other.x);
        return xOrder != 0 ? xOrder : Integer.compare(z, other.z);
    }
}
