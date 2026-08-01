package io.github.huoyucat.distributedsky.common;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RegionBoundsTest {
    @Test
    void computesPositiveRegionBounds() {
        RegionBounds bounds = new RegionBounds(0, 0);
        assertEquals(0, bounds.minChunkX());
        assertEquals(31, bounds.maxChunkX());
        assertEquals(0, bounds.minBlockX());
        assertEquals(511, bounds.maxBlockX());
        assertTrue(bounds.containsChunk(31, 31));
        assertFalse(bounds.containsChunk(32, 31));
        assertTrue(bounds.containsBlock(511.999, 511.999));
        assertFalse(bounds.containsBlock(512, 0));
    }

    @Test
    void computesNegativeRegionBoundsWithFloorCompatibleCoordinates() {
        RegionBounds bounds = new RegionBounds(-1, -2);
        assertEquals(-32, bounds.minChunkX());
        assertEquals(-1, bounds.maxChunkX());
        assertEquals(-512, bounds.minBlockX());
        assertEquals(-1, bounds.maxBlockX());
        assertEquals(-64, bounds.minChunkZ());
        assertEquals(-33, bounds.maxChunkZ());
    }

    @Test
    void detectsCrossBoundaryBoxes() {
        RegionBounds bounds = new RegionBounds(0, 0);
        assertTrue(bounds.intersects(-1, 100, 1, 101));
        assertFalse(bounds.fullyContains(-1, 100, 1, 101));
        assertTrue(bounds.fullyContains(0, 0, 512, 512));
    }
}
