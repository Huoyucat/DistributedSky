package io.github.huoyucat.distributedsky.worker.mixin;

import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import net.minecraft.world.level.chunk.storage.SectionStorage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.Optional;

/**
 * Exposes the already-loaded POI sections for in-memory TickFrame harvesting.
 * The map is read only on the Worker server thread.
 */
@Mixin(SectionStorage.class)
public interface WorkerSectionStorageStateAccessor {
    @Accessor("storage")
    Long2ObjectMap<Optional<?>> distributedSky$getLoadedSections();
}
