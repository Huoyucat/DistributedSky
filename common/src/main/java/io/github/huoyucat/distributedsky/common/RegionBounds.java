package io.github.huoyucat.distributedsky.common;

public record RegionBounds(int regionX, int regionZ) {
    public static final int REGION_CHUNKS = 32;
    public static final int CHUNK_BLOCKS = 16;

    public int minChunkX() {
        return Math.multiplyExact(regionX, REGION_CHUNKS);
    }

    public int maxChunkX() {
        return minChunkX() + REGION_CHUNKS - 1;
    }

    public int minChunkZ() {
        return Math.multiplyExact(regionZ, REGION_CHUNKS);
    }

    public int maxChunkZ() {
        return minChunkZ() + REGION_CHUNKS - 1;
    }

    public int minBlockX() {
        return Math.multiplyExact(minChunkX(), CHUNK_BLOCKS);
    }

    public int maxBlockX() {
        return Math.multiplyExact(maxChunkX() + 1, CHUNK_BLOCKS) - 1;
    }

    public int minBlockZ() {
        return Math.multiplyExact(minChunkZ(), CHUNK_BLOCKS);
    }

    public int maxBlockZ() {
        return Math.multiplyExact(maxChunkZ() + 1, CHUNK_BLOCKS) - 1;
    }

    public boolean containsChunk(int chunkX, int chunkZ) {
        return chunkX >= minChunkX() && chunkX <= maxChunkX()
                && chunkZ >= minChunkZ() && chunkZ <= maxChunkZ();
    }

    public boolean containsBlock(double blockX, double blockZ) {
        return blockX >= minBlockX() && blockX < maxBlockX() + 1.0
                && blockZ >= minBlockZ() && blockZ < maxBlockZ() + 1.0;
    }

    public boolean intersects(double minX, double minZ, double maxX, double maxZ) {
        return maxX > minBlockX() && minX < maxBlockX() + 1.0
                && maxZ > minBlockZ() && minZ < maxBlockZ() + 1.0;
    }

    public boolean fullyContains(double minX, double minZ, double maxX, double maxZ) {
        return minX >= minBlockX() && maxX <= maxBlockX() + 1.0
                && minZ >= minBlockZ() && maxZ <= maxBlockZ() + 1.0;
    }

    public String regionFileName() {
        return "r." + regionX + "." + regionZ + ".mca";
    }
}
