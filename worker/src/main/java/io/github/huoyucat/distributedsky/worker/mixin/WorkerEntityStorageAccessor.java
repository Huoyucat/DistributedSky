package io.github.huoyucat.distributedsky.worker.mixin;

import net.minecraft.world.level.chunk.storage.EntityStorage;
import net.minecraft.world.level.chunk.storage.SimpleRegionStorage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(EntityStorage.class)
public interface WorkerEntityStorageAccessor {
    @Accessor("simpleRegionStorage")
    SimpleRegionStorage distributedSky$getSimpleRegionStorage();
}
