package io.github.huoyucat.distributedsky.worker.mixin;

import io.github.huoyucat.distributedsky.worker.WorkerGuard;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.material.Fluid;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.function.BooleanSupplier;

/**
 * Only the owned 16x16 chunk may tick or receive writes. The 5x5 halo remains
 * loaded for vanilla reads but is never advanced by random, scheduled, entity,
 * block-event, or spawn processing.
 */
@Mixin(ServerLevel.class)
public abstract class ServerLevelMixin {
    @Inject(method = "tick", at = @At("HEAD"), cancellable = true)
    private void distributedSky$pauseOutsideFrame(
            BooleanSupplier hasTimeLeft, CallbackInfo callback) {
        ServerLevel level = (ServerLevel) (Object) this;
        if (level.dimension() == Level.OVERWORLD && WorkerGuard.pausesOverworld()) {
            callback.cancel();
        }
    }

    @Inject(method = "tickChunk", at = @At("HEAD"), cancellable = true)
    private void distributedSky$tickOnlyOwned(
            LevelChunk chunk, int randomTickSpeed, CallbackInfo callback) {
        if (!WorkerGuard.simulationActive()
                || !WorkerGuard.allowsOwnedChunk(chunk.getPos().x(), chunk.getPos().z())) {
            callback.cancel();
        }
    }

    @Inject(method = "tickBlock", at = @At("HEAD"), cancellable = true)
    private void distributedSky$blockScheduledBlockTick(
            BlockPos position, Block block, CallbackInfo callback) {
        if (!WorkerGuard.simulationActive()
                || !WorkerGuard.allowsBlock(position.getX(), position.getZ())) {
            callback.cancel();
        }
    }

    @Inject(method = "tickFluid", at = @At("HEAD"), cancellable = true)
    private void distributedSky$blockScheduledFluidTick(
            BlockPos position, Fluid fluid, CallbackInfo callback) {
        if (!WorkerGuard.simulationActive()
                || !WorkerGuard.allowsBlock(position.getX(), position.getZ())) {
            callback.cancel();
        }
    }

    @Inject(method = "blockEvent", at = @At("HEAD"), cancellable = true)
    private void distributedSky$blockHaloEvent(
            BlockPos position, Block block, int type, int data, CallbackInfo callback) {
        if (!WorkerGuard.simulationActive()
                || !WorkerGuard.allowsBlock(position.getX(), position.getZ())) {
            callback.cancel();
        }
    }

    @Inject(method = "addFreshEntity", at = @At("HEAD"), cancellable = true)
    private void distributedSky$blockHaloSpawn(
            Entity entity, CallbackInfoReturnable<Boolean> callback) {
        if (WorkerGuard.phase() != WorkerGuard.Phase.LOADING
                && (!WorkerGuard.simulationActive()
                || !WorkerGuard.allowsPosition(entity.getX(), entity.getZ()))) {
            callback.setReturnValue(false);
        }
    }

    @Inject(method = "tickNonPassenger", at = @At("HEAD"), cancellable = true)
    private void distributedSky$tickOnlyOwnedEntities(Entity entity, CallbackInfo callback) {
        if (!WorkerGuard.simulationActive()
                || !WorkerGuard.allowsPosition(entity.getX(), entity.getZ())) {
            callback.cancel();
        }
    }
}
