package io.github.huoyucat.distributedsky.worker.mixin;

import io.github.huoyucat.distributedsky.worker.WorkerGuard;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.world.level.chunk.ChunkAccess;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Loading a chunk can mark it dirty even when simulation never touched it.
 * Never serialize those bookkeeping changes for halo chunks: their Region NBT
 * must remain byte-for-state equivalent to Central's read-only snapshot.
 */
@Mixin(ChunkMap.class)
public abstract class ChunkMapMixin {
    @Inject(method = "save", at = @At("HEAD"), cancellable = true)
    private void distributedSky$neverSaveHalo(
            ChunkAccess chunk, CallbackInfoReturnable<Boolean> callback) {
        if (WorkerGuard.shard() != null
                && !WorkerGuard.allowsOwnedChunk(
                chunk.getPos().x(), chunk.getPos().z())) {
            /*
             * Match vanilla save's progress contract: the outer save-all loop
             * repeats while this returns true. Returning true unconditionally
             * would spin forever once every halo chunk is already clean.
             */
            callback.setReturnValue(chunk.tryMarkSaved());
        }
    }
}
