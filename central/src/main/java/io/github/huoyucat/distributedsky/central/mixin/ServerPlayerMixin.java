package io.github.huoyucat.distributedsky.central.mixin;

import io.github.huoyucat.distributedsky.central.CentralPlayerInputRouter;
import io.github.huoyucat.distributedsky.central.FreezeGuard;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Relative;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Set;

/**
 * Covers commands, portals and other server-side teleports which bypass player
 * movement packets.
 */
@Mixin(ServerPlayer.class)
public abstract class ServerPlayerMixin {
    /**
     * ServerPlayer.doTick contains movement, collision, food, effects and
     * inventory ticking. The Worker already ran those rules for visit players;
     * Central applies only the acknowledged mirror state.
     */
    @Inject(method = "doTick", at = @At("HEAD"), cancellable = true)
    private void distributedSky$skipVisitGameplayTick(CallbackInfo callback) {
        ServerPlayer self = (ServerPlayer) (Object) this;
        /*
         * A route is deliberately inactive while /island visit drains the
         * source and prepares the target.  The physical Central player is
         * still only a network mirror during that gap, and the source viewer
         * ticket may already be gone.  Keep suppressing vanilla gameplay for
         * every managed player, including transfer-pending players.
         */
        if (CentralPlayerInputRouter.isManaged(self)) {
            callback.cancel();
        }
    }

    @Inject(
            method = "teleportTo(Lnet/minecraft/server/level/ServerLevel;DDDLjava/util/Set;FFZ)Z",
            at = @At("HEAD"),
            cancellable = true
    )
    private void distributedSky$blockTeleport(ServerLevel level,
                                               double x,
                                               double y,
                                               double z,
                                               Set<Relative> relatives,
                                               float yaw,
                                               float pitch,
                                               boolean resetCamera,
                                               CallbackInfoReturnable<Boolean> callback) {
        if (FreezeGuard.blocksPosition(level.dimension(), x, z)) {
            callback.setReturnValue(false);
        }
    }
}
