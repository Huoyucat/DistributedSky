package io.github.huoyucat.distributedsky.common;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;

class Minecraft26StorageTest {
    @TempDir
    Path world;

    @Test
    void mapsCanonicalRegionPayloadToNamespacedOverworldStorage() throws Exception {
        assertEquals(
                world.resolve(
                        "dimensions/minecraft/overworld/region/r.0.0.mca")
                        .toAbsolutePath().normalize(),
                Minecraft26Storage.resolveWorldPayload(
                        world, "region/r.0.0.mca"));
    }

    @Test
    void keepsLevelAndWorldGenFilesAtWorldRoot() throws Exception {
        assertEquals(
                world.resolve("level.dat").toAbsolutePath().normalize(),
                Minecraft26Storage.resolveWorldPayload(world, "level.dat"));
        assertEquals(
                world.resolve(ProtocolConstants.WORLD_GEN_SETTINGS)
                        .toAbsolutePath().normalize(),
                Minecraft26Storage.resolveWorldPayload(
                        world, ProtocolConstants.WORLD_GEN_SETTINGS));
    }
}
