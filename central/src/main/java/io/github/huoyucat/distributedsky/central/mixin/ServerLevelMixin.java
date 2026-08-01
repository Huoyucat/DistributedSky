package io.github.huoyucat.distributedsky.central.mixin;

import io.github.huoyucat.distributedsky.central.FreezeGuard;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.material.Fluid;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Last-line guard for entity spawning and server-side interactions that do not
 * pass through Fabric's player callbacks.
 */
@Mixin(ServerLevel.class)
public abstract class ServerLevelMixin {
    /**
     * Viewer-loaded mirror chunks must remain visible without executing random
     * ticks, block entities, raids, weather or other Central game logic.
     */
    @Inject(method = "tickChunk", at = @At("HEAD"), cancellable = true)
    private void distributedSky$skipMirrorChunkTick(
            LevelChunk chunk, int randomTickSpeed, CallbackInfo callback) {
        if (FreezeGuard.blocksChunk(
                chunk.getPos().x(), chunk.getPos().z())) {
            callback.cancel();
        }
    }

    @Inject(method = "tickBlock", at = @At("HEAD"), cancellable = true)
    private void distributedSky$skipMirrorScheduledBlockTick(
            BlockPos position, Block block, CallbackInfo callback) {
        ServerLevel self = (ServerLevel) (Object) this;
        if (FreezeGuard.blocksBlock(self.dimension(), position)) {
            callback.cancel();
        }
    }

    @Inject(method = "tickFluid", at = @At("HEAD"), cancellable = true)
    private void distributedSky$skipMirrorScheduledFluidTick(
            BlockPos position, Fluid fluid, CallbackInfo callback) {
        ServerLevel self = (ServerLevel) (Object) this;
        if (FreezeGuard.blocksBlock(self.dimension(), position)) {
            callback.cancel();
        }
    }

    @Inject(method = "tickNonPassenger", at = @At("HEAD"), cancellable = true)
    private void distributedSky$skipMirrorEntityTick(
            Entity entity, CallbackInfo callback) {
        ServerLevel self = (ServerLevel) (Object) this;
        if (FreezeGuard.blocksPosition(
                self.dimension(), entity.getX(), entity.getZ())) {
            callback.cancel();
        }
    }

    @Inject(method = "addFreshEntity", at = @At("HEAD"), cancellable = true)
    private void distributedSky$blockEntitySpawn(Entity entity,
                                                  CallbackInfoReturnable<Boolean> callback) {
        ServerLevel self = (ServerLevel) (Object) this;
        if (FreezeGuard.blocksPosition(self.dimension(), entity.getX(), entity.getZ())) {
            callback.setReturnValue(false);
        }
    }

    @Inject(method = "mayInteract", at = @At("HEAD"), cancellable = true)
    private void distributedSky$blockInteraction(Entity entity,
                                                  BlockPos position,
                                                  CallbackInfoReturnable<Boolean> callback) {
        ServerLevel self = (ServerLevel) (Object) this;
        if (FreezeGuard.blocksBlock(self.dimension(), position)) {
            callback.setReturnValue(false);
        }
    }
}
