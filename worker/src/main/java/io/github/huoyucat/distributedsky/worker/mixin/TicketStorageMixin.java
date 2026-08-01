package io.github.huoyucat.distributedsky.worker.mixin;

import io.github.huoyucat.distributedsky.worker.WorkerGuard;
import net.minecraft.server.level.Ticket;
import net.minecraft.world.level.TicketStorage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * After Worker activation, reject every new ticket outside r.0.0.mca. This
 * keeps commands, portals, and vanilla systems from generating unrelated
 * chunks while the isolated batch is running.
 */
@Mixin(TicketStorage.class)
public abstract class TicketStorageMixin {
    @Inject(
            method = "addTicket(JLnet/minecraft/server/level/Ticket;)Z",
            at = @At("HEAD"),
            cancellable = true
    )
    private void distributedSky$blockOutsideRegion(
            long packed,
            Ticket ticket,
            CallbackInfoReturnable<Boolean> callback) {
        if (WorkerGuard.blocksTicket(packed)) {
            callback.setReturnValue(false);
        }
    }
}
