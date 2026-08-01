package io.github.huoyucat.distributedsky.worker.mixin;

import io.github.huoyucat.distributedsky.worker.WorkerGuard;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.world.level.NaturalSpawner;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

/**
 * Vanilla increments a spawning chunk's inhabited time before delegating to
 * {@code ServerLevel.tickChunk}. The latter is already guarded, but guarding
 * only there lets read-only halo metadata drift and later fail its hash after
 * an autosave. Stop the entire spawning-chunk path at its actual mutation
 * boundary so only the owned chunk advances.
 */
@Mixin(ServerChunkCache.class)
public abstract class ServerChunkCacheMixin {
    @Inject(method = "tickSpawningChunk", at = @At("HEAD"), cancellable = true)
    private void distributedSky$tickSpawningOnlyOwned(
            LevelChunk chunk,
            long inhabitedTimeDelta,
            List<MobCategory> categories,
            NaturalSpawner.SpawnState spawnState,
            CallbackInfo callback) {
        if (!WorkerGuard.simulationActive()
                || !WorkerGuard.allowsOwnedChunk(
                chunk.getPos().x(), chunk.getPos().z())) {
            callback.cancel();
        }
    }
}
