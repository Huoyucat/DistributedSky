package io.github.huoyucat.distributedsky.central.mixin;

import io.github.huoyucat.distributedsky.central.CentralPlayerInputRouter;
import io.github.huoyucat.distributedsky.central.FreezeGuard;
import io.github.huoyucat.distributedsky.central.CentralRemoteMenuMirror;
import io.github.huoyucat.distributedsky.common.ContainerClickPayload;
import io.github.huoyucat.distributedsky.common.ContainerClosePayload;
import io.github.huoyucat.distributedsky.common.EntityInteractionPayload;
import io.github.huoyucat.distributedsky.common.PlayerAbilitiesPayload;
import io.github.huoyucat.distributedsky.common.PlayerActionPayload;
import io.github.huoyucat.distributedsky.common.PlayerControlsPayload;
import io.github.huoyucat.distributedsky.common.PlayerHotbarPayload;
import io.github.huoyucat.distributedsky.common.PlayerInput;
import io.github.huoyucat.distributedsky.common.PlayerMovePayload;
import io.github.huoyucat.distributedsky.common.UseItemOnPayload;
import io.github.huoyucat.distributedsky.common.UseItemPayload;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.*;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Input;
import net.minecraft.world.phys.BlockHitResult;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.io.IOException;
import java.util.UUID;

/**
 * Visit players remain connected to Central, but their gameplay packets are
 * converted to semantic PlayerInput after PacketUtils has moved execution to
 * the server thread. Cancelling here prevents Central from simulating the
 * island action a second time.
 */
@Mixin(ServerGamePacketListenerImpl.class)
public abstract class ServerGamePacketListenerImplMixin {
    private static final String ENSURE_SERVER_THREAD =
            "Lnet/minecraft/network/protocol/PacketUtils;"
                    + "ensureRunningOnSameThread("
                    + "Lnet/minecraft/network/protocol/Packet;"
                    + "Lnet/minecraft/network/PacketListener;"
                    + "Lnet/minecraft/server/level/ServerLevel;)V";

    @Shadow
    @Final
    public ServerPlayer player;

    @Inject(
            method = "handleMovePlayer",
            at = @At(
                    value = "INVOKE",
                    target = ENSURE_SERVER_THREAD,
                    shift = At.Shift.AFTER),
            cancellable = true)
    private void distributedSky$blockMovement(ServerboundMovePlayerPacket packet,
                                              CallbackInfo callback) {
        if (CentralPlayerInputRouter.offer(
                player,
                PlayerInput.PlayerInputType.MOVE,
                new PlayerMovePayload(
                        packet.hasPosition(),
                        packet.hasRotation(),
                        packet.getX(player.getX()),
                        packet.getY(player.getY()),
                        packet.getZ(player.getZ()),
                        packet.getYRot(player.getYRot()),
                        packet.getXRot(player.getXRot()),
                        packet.isOnGround(),
                        packet.horizontalCollision()))) {
            callback.cancel();
            return;
        }
        double x = packet.getX(player.getX());
        double z = packet.getZ(player.getZ());
        if (FreezeGuard.blocksPosition(player.level().dimension(), x, z)) {
            player.sendSystemMessage(Component.literal(FreezeGuard.PLAYER_MESSAGE));
            callback.cancel();
        }
    }

    @Inject(
            method = "handlePlayerInput",
            at = @At(
                    value = "INVOKE",
                    target = ENSURE_SERVER_THREAD,
                    shift = At.Shift.AFTER),
            cancellable = true)
    private void distributedSky$routeControls(
            ServerboundPlayerInputPacket packet, CallbackInfo callback) {
        Input input = packet.input();
        if (CentralPlayerInputRouter.offer(
                player,
                PlayerInput.PlayerInputType.PLAYER_CONTROLS,
                new PlayerControlsPayload(
                        input.forward(), input.backward(),
                        input.left(), input.right(),
                        input.jump(), input.shift(), input.sprint()))) {
            callback.cancel();
        }
    }

    @Inject(
            method = "handlePlayerAbilities",
            at = @At(
                    value = "INVOKE",
                    target = ENSURE_SERVER_THREAD,
                    shift = At.Shift.AFTER),
            cancellable = true)
    private void distributedSky$routeAbilities(
            ServerboundPlayerAbilitiesPacket packet, CallbackInfo callback) {
        if (CentralPlayerInputRouter.offer(
                player,
                PlayerInput.PlayerInputType.ABILITIES,
                new PlayerAbilitiesPayload(packet.isFlying()))) {
            callback.cancel();
        }
    }

    @Inject(
            method = "handleSetCarriedItem",
            at = @At(
                    value = "INVOKE",
                    target = ENSURE_SERVER_THREAD,
                    shift = At.Shift.AFTER),
            cancellable = true)
    private void distributedSky$routeHotbar(
            ServerboundSetCarriedItemPacket packet, CallbackInfo callback) {
        if (CentralPlayerInputRouter.offer(
                player,
                PlayerInput.PlayerInputType.SET_CARRIED_ITEM,
                new PlayerHotbarPayload(packet.getSlot()))) {
            callback.cancel();
        }
    }

    @Inject(
            method = "handlePlayerAction",
            at = @At(
                    value = "INVOKE",
                    target = ENSURE_SERVER_THREAD,
                    shift = At.Shift.AFTER),
            cancellable = true)
    private void distributedSky$routePlayerAction(
            ServerboundPlayerActionPacket packet, CallbackInfo callback) {
        if (CentralPlayerInputRouter.offer(
                player,
                PlayerInput.PlayerInputType.PLAYER_ACTION,
                new PlayerActionPayload(
                        PlayerActionPayload.Action.valueOf(
                                packet.getAction().name()),
                        packet.getPos().getX(),
                        packet.getPos().getY(),
                        packet.getPos().getZ(),
                        PlayerActionPayload.Face.valueOf(
                                packet.getDirection().name()),
                        packet.getSequence()))) {
            callback.cancel();
        }
    }

    @Inject(
            method = "handleUseItemOn",
            at = @At(
                    value = "INVOKE",
                    target = ENSURE_SERVER_THREAD,
                    shift = At.Shift.AFTER),
            cancellable = true)
    private void distributedSky$routeUseItemOn(
            ServerboundUseItemOnPacket packet, CallbackInfo callback) {
        BlockHitResult hit = packet.getHitResult();
        if (CentralPlayerInputRouter.offer(
                player,
                PlayerInput.PlayerInputType.USE_ITEM_ON,
                new UseItemOnPayload(
                        hand(packet.getHand()),
                        hit.getBlockPos().getX(),
                        hit.getBlockPos().getY(),
                        hit.getBlockPos().getZ(),
                        PlayerActionPayload.Face.valueOf(
                                hit.getDirection().name()),
                        hit.getLocation().x(),
                        hit.getLocation().y(),
                        hit.getLocation().z(),
                        hit.isInside(),
                        hit.isWorldBorderHit(),
                        packet.getSequence()))) {
            callback.cancel();
        }
    }

    @Inject(
            method = "handleUseItem",
            at = @At(
                    value = "INVOKE",
                    target = ENSURE_SERVER_THREAD,
                    shift = At.Shift.AFTER),
            cancellable = true)
    private void distributedSky$routeUseItem(
            ServerboundUseItemPacket packet, CallbackInfo callback) {
        if (CentralPlayerInputRouter.offer(
                player,
                PlayerInput.PlayerInputType.USE_ITEM,
                new UseItemPayload(
                        hand(packet.getHand()),
                        packet.getSequence(),
                        packet.getYRot(),
                        packet.getXRot()))) {
            callback.cancel();
        }
    }

    @Inject(
            method = "handleAttack",
            at = @At(
                    value = "INVOKE",
                    target = ENSURE_SERVER_THREAD,
                    shift = At.Shift.AFTER),
            cancellable = true)
    private void distributedSky$routeAttack(
            ServerboundAttackPacket packet, CallbackInfo callback) {
        if (!CentralPlayerInputRouter.isActive(player)) {
            return;
        }
        Entity entity = player.level().getEntity(packet.entityId());
        routeEntity(
                entity == null ? UUID.randomUUID() : entity.getUUID(),
                EntityInteractionPayload.Action.ATTACK,
                InteractionHand.MAIN_HAND,
                null,
                false);
        callback.cancel();
    }

    @Inject(
            method = "handleInteract",
            at = @At(
                    value = "INVOKE",
                    target = ENSURE_SERVER_THREAD,
                    shift = At.Shift.AFTER),
            cancellable = true)
    private void distributedSky$routeInteract(
            ServerboundInteractPacket packet, CallbackInfo callback) {
        if (!CentralPlayerInputRouter.isActive(player)) {
            return;
        }
        Entity entity = player.level().getEntity(packet.entityId());
        routeEntity(
                entity == null ? UUID.randomUUID() : entity.getUUID(),
                packet.location() == null
                        ? EntityInteractionPayload.Action.INTERACT
                        : EntityInteractionPayload.Action.INTERACT_AT,
                packet.hand(),
                packet.location(),
                packet.usingSecondaryAction());
        callback.cancel();
    }

    @Inject(
            method = "handleSetCreativeModeSlot",
            at = @At(
                    value = "INVOKE",
                    target = ENSURE_SERVER_THREAD,
                    shift = At.Shift.AFTER),
            cancellable = true)
    private void distributedSky$routeCreativeSlot(
            ServerboundSetCreativeModeSlotPacket packet,
            CallbackInfo callback) {
        if (!CentralPlayerInputRouter.isActive(player)) {
            return;
        }
        /* Vanilla silently ignores creative slot 0 and other invalid slots. */
        if (!io.github.huoyucat.distributedsky.minecraft
                .CreativeSlotPayloadCodec.isMutableSlot(packet.slotNum())) {
            callback.cancel();
            return;
        }
        try {
            byte[] payload =
                    io.github.huoyucat.distributedsky.minecraft
                            .CreativeSlotPayloadCodec.encode(
                                    player.level().getServer(),
                                    packet.slotNum(),
                                    packet.itemStack());
            CentralPlayerInputRouter.offer(
                    player,
                    PlayerInput.PlayerInputType.SET_CREATIVE_SLOT,
                    payload);
        } catch (IOException | RuntimeException exception) {
            io.github.huoyucat.distributedsky.central.DistributedSkyCentral
                    .LOGGER.error(
                            "Could not encode creative slot {} stack {}",
                            packet.slotNum(), packet.itemStack(), exception);
            player.connection.disconnect(Component.literal(
                    "无法编码创造物品栏输入。"));
        }
        callback.cancel();
    }

    @Inject(
            method = "handleContainerClick",
            at = @At(
                    value = "INVOKE",
                    target = ENSURE_SERVER_THREAD,
                    shift = At.Shift.AFTER),
            cancellable = true)
    private void distributedSky$routeContainerClick(
            ServerboundContainerClickPacket packet, CallbackInfo callback) {
        if (!CentralPlayerInputRouter.isActive(player)) {
            return;
        }
        if (!CentralRemoteMenuMirror.acceptsContainer(
                player, packet.containerId())) {
            player.connection.disconnect(Component.literal(
                    "远程菜单窗口号无效。"));
            callback.cancel();
            return;
        }
        UUID menuSession = CentralPlayerInputRouter.menuSession(player)
                .orElse(null);
        if (menuSession == null) {
            player.connection.disconnect(Component.literal(
                    "远程菜单会话尚未同步。"));
        } else {
            CentralPlayerInputRouter.offer(
                    player,
                    PlayerInput.PlayerInputType.CONTAINER_CLICK,
                    new ContainerClickPayload(
                            menuSession,
                            packet.stateId(),
                            packet.slotNum(),
                            packet.buttonNum(),
                            ContainerClickPayload.Input.valueOf(
                                    packet.containerInput().name())));
        }
        callback.cancel();
    }

    @Inject(
            method = "handleContainerClose",
            at = @At(
                    value = "INVOKE",
                    target = ENSURE_SERVER_THREAD,
                    shift = At.Shift.AFTER),
            cancellable = true)
    private void distributedSky$routeContainerClose(
            ServerboundContainerClosePacket packet, CallbackInfo callback) {
        if (!CentralPlayerInputRouter.isActive(player)) {
            return;
        }
        if (!CentralRemoteMenuMirror.acceptsContainer(
                player, packet.getContainerId())) {
            player.connection.disconnect(Component.literal(
                    "远程菜单窗口号无效。"));
            callback.cancel();
            return;
        }
        UUID menuSession = CentralPlayerInputRouter.menuSession(player)
                .orElse(null);
        if (menuSession != null) {
            CentralPlayerInputRouter.offer(
                    player,
                    PlayerInput.PlayerInputType.CONTAINER_CLOSE,
                    new ContainerClosePayload(menuSession));
        }
        callback.cancel();
    }

    private void routeEntity(
            UUID entityId,
            EntityInteractionPayload.Action action,
            InteractionHand interactionHand,
            net.minecraft.world.phys.Vec3 location,
            boolean secondary) {
        CentralPlayerInputRouter.offer(
                player,
                action == EntityInteractionPayload.Action.ATTACK
                        ? PlayerInput.PlayerInputType.ATTACK_ENTITY
                        : PlayerInput.PlayerInputType.INTERACT_ENTITY,
                new EntityInteractionPayload(
                        entityId,
                        action,
                        hand(interactionHand),
                        location == null ? 0.0 : location.x(),
                        location == null ? 0.0 : location.y(),
                        location == null ? 0.0 : location.z(),
                        secondary));
    }

    private static UseItemOnPayload.Hand hand(
            InteractionHand interactionHand) {
        return UseItemOnPayload.Hand.valueOf(interactionHand.name());
    }
}
