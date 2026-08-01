package io.github.huoyucat.distributedsky.worker.mixin;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.PersistentEntitySectionManager;
import net.minecraft.world.level.storage.ServerLevelData;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(ServerLevel.class)
public interface WorkerServerLevelAccessor {
    @Accessor("entityManager")
    PersistentEntitySectionManager<Entity> distributedSky$getEntityManager();

    @Accessor("serverLevelData")
    ServerLevelData distributedSky$getServerLevelData();
}
