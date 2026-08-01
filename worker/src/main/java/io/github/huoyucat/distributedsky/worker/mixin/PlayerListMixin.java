package io.github.huoyucat.distributedsky.worker.mixin;

import io.github.huoyucat.distributedsky.worker.WorkerBootstrap;
import io.github.huoyucat.distributedsky.worker.VirtualPlayerRegistry;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.NameAndId;
import net.minecraft.server.players.PlayerList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.net.SocketAddress;

/**
 * Worker is a headless batch process. Rejecting every ordinary login avoids
 * player tickets and player-driven changes during the exactly-200-tick window.
 */
@Mixin(PlayerList.class)
public abstract class PlayerListMixin {
    /**
     * Central's PlayerStateDelta is authoritative. Writing this transient copy
     * to the Worker playerdata directory could resurrect state beyond the last
     * acknowledged frame after a restart.
     */
    @Inject(method = "save", at = @At("HEAD"), cancellable = true)
    private void distributedSky$skipVirtualPlayerSave(
            ServerPlayer player, CallbackInfo callback) {
        if (VirtualPlayerRegistry.isVirtual(player)) {
            callback.cancel();
        }
    }

    @Inject(method = "canPlayerLogin", at = @At("HEAD"), cancellable = true)
    private void distributedSky$rejectLogin(
            SocketAddress address,
            NameAndId profile,
            CallbackInfoReturnable<Component> callback) {
        if (WorkerBootstrap.context() == null
                || WorkerBootstrap.context().config().rejectPlayerLogins()) {
            callback.setReturnValue(Component.literal(
                    "DistributedSky Worker 不接受玩家连接。"));
        }
    }
}
