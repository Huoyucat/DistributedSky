package io.github.huoyucat.distributedsky.worker.mixin;

import io.github.huoyucat.distributedsky.worker.WorkerGuard;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.SectionStorage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * POI consistency checks during load can dirty sections. Suppress the backing
 * write outside the owned chunk so a read-only halo cannot acquire a new POI
 * representation merely by being opened by the Worker.
 */
@Mixin(SectionStorage.class)
public abstract class SectionStorageMixin {
    @Inject(method = "writeChunk", at = @At("HEAD"), cancellable = true)
    private void distributedSky$neverWriteHaloPoi(
            ChunkPos position, CallbackInfo callback) {
        if (WorkerGuard.shard() != null
                && !WorkerGuard.allowsOwnedChunk(position.x(), position.z())) {
            callback.cancel();
        }
    }
}
