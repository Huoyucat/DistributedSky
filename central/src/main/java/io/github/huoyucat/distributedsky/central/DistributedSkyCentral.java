package io.github.huoyucat.distributedsky.central;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.AttackBlockCallback;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.networking.v1.ServerLoginConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class DistributedSkyCentral implements ModInitializer {
    public static final Logger LOGGER = LoggerFactory.getLogger("DistributedSky Central");
    private static volatile CentralController controller;

    @Override
    public void onInitialize() {
        CommandRegistrationCallback.EVENT.register((dispatcher, context, selection) ->
                CentralCommands.register(dispatcher));
        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            try {
                controller = CentralController.start(server);
            } catch (Exception exception) {
                LOGGER.error("[DistributedSky Central] Failed to initialize Central controller", exception);
                server.halt(false);
            }
        });
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
            CentralController current = controller;
            controller = null;
            if (current != null) {
                current.close();
            }
        });
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            CentralController current = controller;
            if (current != null) {
                current.tick();
            }
        });
        ServerLoginConnectionEvents.QUERY_START.register(
                (listener, server, sender, synchronizer) -> {
                    java.util.concurrent.CompletableFuture<Void> gate =
                            new java.util.concurrent.CompletableFuture<>();
                    CentralController current = controller;
                    if (current == null) {
                        listener.disconnect(Component.literal(
                                "DistributedSky Central 尚未就绪。"));
                        gate.complete(null);
                    } else {
                        com.mojang.authlib.GameProfile profile =
                                ((io.github.huoyucat.distributedsky.central.mixin
                                        .ServerLoginPacketListenerAccessor)
                                        listener)
                                        .distributedSky$getAuthenticatedProfile();
                        current.beginLogin(profile, listener, gate);
                    }
                    synchronizer.waitFor(gate);
                });
        ServerLoginConnectionEvents.DISCONNECT.register(
                (listener, server) -> {
                    CentralController current = controller;
                    if (current != null) {
                        current.cancelLogin(listener);
                    }
                });
        ServerPlayConnectionEvents.JOIN.register(
                (handler, sender, server) -> {
                    CentralController current = controller;
                    if (current != null) {
                        current.completeLogin(handler.player);
                    }
                });
        ServerPlayConnectionEvents.DISCONNECT.register(
                (handler, server) -> {
                    CentralController current = controller;
                    if (current != null) {
                        current.detachVisitPlayer(handler.player);
                    }
                });

        AttackBlockCallback.EVENT.register((player, level, hand, position, direction) -> {
            if (!level.isClientSide()
                    && FreezeGuard.blocksBlock(level.dimension(), position)) {
                player.sendSystemMessage(Component.literal(FreezeGuard.PLAYER_MESSAGE));
                return InteractionResult.FAIL;
            }
            return InteractionResult.PASS;
        });
        UseBlockCallback.EVENT.register((player, level, hand, hit) -> {
            if (!level.isClientSide()
                    && FreezeGuard.blocksBlock(level.dimension(), hit.getBlockPos())) {
                player.sendSystemMessage(Component.literal(FreezeGuard.PLAYER_MESSAGE));
                return InteractionResult.FAIL;
            }
            return InteractionResult.PASS;
        });

        LOGGER.info("[DistributedSky Central] Mod {} initialized",
                io.github.huoyucat.distributedsky.common.ProtocolConstants.VERSION);
    }

    public static CentralController controller() {
        return controller;
    }
}
