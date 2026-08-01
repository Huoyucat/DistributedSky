package io.github.huoyucat.distributedsky.worker.mixin;

import io.github.huoyucat.distributedsky.worker.WorkerGuard;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Last-line protection against pistons, fluids, redstone, commands, and modded
 * code writing into the read-only halo.
 */
@Mixin(Level.class)
public abstract class LevelMixin {
    @Inject(
            method = "setBlock(Lnet/minecraft/core/BlockPos;"
                    + "Lnet/minecraft/world/level/block/state/BlockState;II)Z",
            at = @At("HEAD"),
            cancellable = true
    )
    private void distributedSky$blockHaloWrite(
            BlockPos position,
            BlockState state,
            int flags,
            int recursionLeft,
            CallbackInfoReturnable<Boolean> callback) {
        if (WorkerGuard.enforcesReadOnlyHalo()
                && !WorkerGuard.allowsBlock(position.getX(), position.getZ())) {
            callback.setReturnValue(false);
        }
    }

    @Inject(method = "setBlockEntity", at = @At("HEAD"), cancellable = true)
    private void distributedSky$blockHaloBlockEntity(
            BlockEntity entity, CallbackInfo callback) {
        BlockPos position = entity.getBlockPos();
        if (WorkerGuard.enforcesReadOnlyHalo()
                && !WorkerGuard.allowsBlock(position.getX(), position.getZ())) {
            callback.cancel();
        }
    }

    @Inject(method = "removeBlockEntity", at = @At("HEAD"), cancellable = true)
    private void distributedSky$blockHaloBlockEntityRemoval(
            BlockPos position, CallbackInfo callback) {
        if (WorkerGuard.enforcesReadOnlyHalo()
                && !WorkerGuard.allowsBlock(position.getX(), position.getZ())) {
            callback.cancel();
        }
    }
}
