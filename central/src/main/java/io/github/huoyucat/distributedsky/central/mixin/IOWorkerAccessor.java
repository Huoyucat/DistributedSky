package io.github.huoyucat.distributedsky.central.mixin;

import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import net.minecraft.world.level.chunk.storage.IOWorker;
import net.minecraft.world.level.chunk.storage.RegionFileStorage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.BitSet;
import java.util.concurrent.CompletableFuture;

@Mixin(IOWorker.class)
public interface IOWorkerAccessor {
    @Accessor("storage")
    RegionFileStorage distributedSky$getStorage();

    @Accessor("regionCacheForBlender")
    Long2ObjectLinkedOpenHashMap<CompletableFuture<BitSet>>
    distributedSky$getRegionCacheForBlender();
}
