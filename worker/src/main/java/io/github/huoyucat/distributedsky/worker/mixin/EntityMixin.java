package io.github.huoyucat.distributedsky.worker.mixin;

import io.github.huoyucat.distributedsky.worker.WorkerGuard;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Entity ownership cannot cross a shard boundary without a future Central
 * handoff protocol, so movement is stopped at the owned chunk edge.
 */
@Mixin(Entity.class)
public abstract class EntityMixin {
    @Inject(method = "move", at = @At("HEAD"), cancellable = true)
    private void distributedSky$blockOwnedBoundary(
            MoverType type, Vec3 movement, CallbackInfo callback) {
        Entity entity = (Entity) (Object) this;
        AABB before = entity.getBoundingBox();
        if (WorkerGuard.crossesOwnedBoundary(before, before.move(movement))) {
            entity.setDeltaMovement(Vec3.ZERO);
            callback.cancel();
        }
    }
}
