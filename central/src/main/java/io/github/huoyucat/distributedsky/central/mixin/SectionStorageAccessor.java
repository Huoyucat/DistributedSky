package io.github.huoyucat.distributedsky.central.mixin;

import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.world.level.chunk.storage.SectionStorage;
import net.minecraft.world.level.chunk.storage.SimpleRegionStorage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.Optional;
import java.util.concurrent.CompletableFuture;

@Mixin(SectionStorage.class)
public interface SectionStorageAccessor {
    @Accessor("simpleRegionStorage")
    SimpleRegionStorage distributedSky$getSimpleRegionStorage();

    @Accessor("storage")
    Long2ObjectMap<Optional<?>> distributedSky$getStorage();

    @Accessor("dirtyChunks")
    LongLinkedOpenHashSet distributedSky$getDirtyChunks();

    @Accessor("loadedChunks")
    LongSet distributedSky$getLoadedChunks();

    @Accessor("pendingLoads")
    Long2ObjectMap<CompletableFuture<?>> distributedSky$getPendingLoads();

    @Accessor("loadLock")
    Object distributedSky$getLoadLock();
}
