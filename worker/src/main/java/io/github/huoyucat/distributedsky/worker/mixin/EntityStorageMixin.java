package io.github.huoyucat.distributedsky.worker.mixin;

import io.github.huoyucat.distributedsky.worker.WorkerGuard;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.ChunkEntities;
import net.minecraft.world.level.chunk.storage.EntityStorage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Entity loading may normalize serialized records. Halo entities are read-only,
 * so their original component is retained instead of being rewritten.
 */
@Mixin(EntityStorage.class)
public abstract class EntityStorageMixin {
    @Inject(method = "storeEntities", at = @At("HEAD"), cancellable = true)
    private void distributedSky$neverStoreHaloEntities(
            ChunkEntities<Entity> entities, CallbackInfo callback) {
        if (WorkerGuard.shard() != null
                && !WorkerGuard.allowsOwnedChunk(
                entities.getPos().x(), entities.getPos().z())) {
            callback.cancel();
        }
    }
}
