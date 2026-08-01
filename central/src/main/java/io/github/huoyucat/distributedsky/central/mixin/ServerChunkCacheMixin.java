package io.github.huoyucat.distributedsky.central.mixin;

import io.github.huoyucat.distributedsky.central.FreezeGuard;
import net.minecraft.server.level.ChunkResult;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.level.NaturalSpawner;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * Ticket filtering alone can leave synchronous callers waiting forever.
 * Complete frozen Region requests immediately with an explicit load failure.
 */
@Mixin(ServerChunkCache.class)
public abstract class ServerChunkCacheMixin {
    /**
     * Vanilla increments inhabited time before it calls ServerLevel.tickChunk.
     * Frozen mirror chunks are read-only, so stop that earlier mutation path as
     * well as the downstream gameplay Tick guarded by ServerLevelMixin.
     */
    @Inject(method = "tickSpawningChunk", at = @At("HEAD"), cancellable = true)
    private void distributedSky$skipMirrorSpawningChunkTick(
            LevelChunk chunk,
            long inhabitedTimeDelta,
            List<MobCategory> categories,
            NaturalSpawner.SpawnState spawnState,
            CallbackInfo callback) {
        if (FreezeGuard.blocksChunk(
                chunk.getPos().x(), chunk.getPos().z())) {
            callback.cancel();
        }
    }

    @Inject(method = "getChunkFuture", at = @At("HEAD"), cancellable = true)
    private void distributedSky$rejectFrozenFuture(int x,
                                                    int z,
                                                    ChunkStatus status,
                                                    boolean load,
                                                    CallbackInfoReturnable<CompletableFuture<ChunkResult<ChunkAccess>>> callback) {
        if (FreezeGuard.blocksChunk(x, z)) {
            callback.setReturnValue(CompletableFuture.completedFuture(
                    ChunkResult.error("DistributedSky Region is frozen")));
        }
    }

    @Inject(method = "getChunkNow", at = @At("HEAD"), cancellable = true)
    private void distributedSky$hideFrozenChunk(int x,
                                                int z,
                                                CallbackInfoReturnable<LevelChunk> callback) {
        if (FreezeGuard.blocksChunk(x, z)) {
            callback.setReturnValue(null);
        }
    }
}
