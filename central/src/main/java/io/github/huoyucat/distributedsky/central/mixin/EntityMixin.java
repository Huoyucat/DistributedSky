package io.github.huoyucat.distributedsky.central.mixin;

import io.github.huoyucat.distributedsky.central.FreezeGuard;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Prevents naturally moving entities from crossing the Region boundary while
 * Central no longer owns that Region.
 */
@Mixin(Entity.class)
public abstract class EntityMixin {
    @Inject(method = "move", at = @At("HEAD"), cancellable = true)
    private void distributedSky$blockBoundaryCrossing(MoverType type,
                                                      Vec3 movement,
                                                      CallbackInfo callback) {
        Entity self = (Entity) (Object) this;
        AABB before = self.getBoundingBox();
        if (FreezeGuard.crossesInto(
                self.level().dimension(), before, before.move(movement))) {
            self.setDeltaMovement(Vec3.ZERO);
            callback.cancel();
        }
    }
}
