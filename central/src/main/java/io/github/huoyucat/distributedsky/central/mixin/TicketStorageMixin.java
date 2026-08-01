package io.github.huoyucat.distributedsky.central.mixin;

import io.github.huoyucat.distributedsky.central.FreezeGuard;
import net.minecraft.server.level.Ticket;
import net.minecraft.world.level.TicketStorage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * A frozen Region must not acquire any new loading or simulation ticket.
 * Blocking the canonical long-key overload also covers radius and object APIs.
 */
@Mixin(TicketStorage.class)
public abstract class TicketStorageMixin {
    @Inject(
            method = "addTicket(JLnet/minecraft/server/level/Ticket;)Z",
            at = @At("HEAD"),
            cancellable = true
    )
    private void distributedSky$blockFrozenTicket(long packed,
                                                   Ticket ticket,
                                                   CallbackInfoReturnable<Boolean> callback) {
        if (FreezeGuard.blocksPackedChunk(packed)) {
            callback.setReturnValue(false);
        }
    }
}
