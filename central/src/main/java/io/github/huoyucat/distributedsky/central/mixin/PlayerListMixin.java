package io.github.huoyucat.distributedsky.central.mixin;

import io.github.huoyucat.distributedsky.central.CentralPlayerInputRouter;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * The acknowledged Delta Journal is the player authority. Vanilla playerdata
 * would otherwise race that journal during disconnect or shutdown and could
 * resurrect an older inventory on the next login.
 */
@Mixin(PlayerList.class)
public abstract class PlayerListMixin {
    @Inject(method = "save", at = @At("HEAD"), cancellable = true)
    private void distributedSky$skipManagedPlayerSave(
            ServerPlayer player, CallbackInfo callback) {
        if (CentralPlayerInputRouter.isManaged(player)) {
            callback.cancel();
        }
    }
}
