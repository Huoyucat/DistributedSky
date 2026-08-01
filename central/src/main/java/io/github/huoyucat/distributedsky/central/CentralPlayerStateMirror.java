package io.github.huoyucat.distributedsky.central;

import io.github.huoyucat.distributedsky.common.ProtocolException;
import io.github.huoyucat.distributedsky.minecraft.PlayerStateCodec;
import net.minecraft.network.protocol.game.ClientboundPlayerAbilitiesPacket;
import net.minecraft.network.protocol.game.ClientboundSetExperiencePacket;
import net.minecraft.network.protocol.game.ClientboundSetHealthPacket;
import net.minecraft.network.protocol.game.ClientboundSetHeldSlotPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Abilities;
import net.minecraft.world.entity.player.Inventory;

import java.util.UUID;

/**
 * Strict decoder and client-facing projection of Worker-authoritative player
 * NBT. Central updates mirror fields and emits packets, but never invokes
 * gameplay rules while applying this state.
 */
public final class CentralPlayerStateMirror {
    private CentralPlayerStateMirror() {
    }

    public static PlayerStateCodec.DecodedPlayerState decode(
            MinecraftServer server,
            UUID expectedPlayerId,
            byte[] payload,
            String expectedStateHash) throws ProtocolException {
        return PlayerStateCodec.decode(
                server, expectedPlayerId, payload, expectedStateHash);
    }

    public static void apply(
            ServerPlayer player,
            PlayerStateCodec.DecodedPlayerState state) {
        if (!player.getUUID().equals(state.playerId())) {
            throw new IllegalArgumentException(
                    "Mirror state belongs to a different player");
        }
        player.absSnapTo(
                state.x(), state.y(), state.z(), state.yaw(), state.pitch());
        player.setDeltaMovement(state.velocity());
        player.setPose(state.pose());
        player.setOnGround(state.onGround());
        player.setSprinting(state.sprinting());
        player.setShiftKeyDown(state.shiftKeyDown());

        Abilities abilities = player.getAbilities();
        abilities.invulnerable = state.invulnerable();
        abilities.flying = state.flying();
        abilities.mayfly = state.mayfly();
        abilities.instabuild = state.instabuild();
        abilities.mayBuild = state.mayBuild();
        abilities.setFlyingSpeed(state.flyingSpeed());
        abilities.setWalkingSpeed(state.walkingSpeed());

        player.setHealth(state.health());
        player.setAbsorptionAmount(state.absorption());
        player.getFoodData().setFoodLevel(state.food());
        player.getFoodData().setSaturation(state.saturation());
        player.setAirSupply(state.air());
        player.experienceLevel = state.experienceLevel();
        player.totalExperience = state.totalExperience();
        player.experienceProgress = state.experienceProgress();
        player.removeAllEffects();
        state.effects().forEach(player::addEffect);

        Inventory inventory = player.getInventory();
        for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
            inventory.setItem(slot, state.inventory().get(slot).copy());
        }
        inventory.setSelectedSlot(state.selectedSlot());
        inventory.setChanged();

        player.connection.send(new ClientboundPlayerAbilitiesPacket(abilities));
        player.connection.send(new ClientboundSetHealthPacket(
                state.health(), state.food(), state.saturation()));
        player.connection.send(new ClientboundSetExperiencePacket(
                state.experienceProgress(),
                state.totalExperience(),
                state.experienceLevel()));
        player.connection.send(
                new ClientboundSetHeldSlotPacket(state.selectedSlot()));
        player.inventoryMenu.broadcastFullState();
        try {
            CentralRemoteMenuMirror.apply(player, state);
        } catch (io.github.huoyucat.distributedsky.common.ProtocolException
                 exception) {
            throw new IllegalStateException(
                    "Worker menu cannot be mirrored", exception);
        }
        CentralPlayerInputRouter.updateMenuSession(
                player, state.menuSessionId());
    }

    public static void applyInitial(
            ServerPlayer player,
            PlayerStateCodec.DecodedPlayerState state) {
        apply(player, state);
        player.connection.teleport(
                state.x(), state.y(), state.z(),
                state.yaw(), state.pitch());
    }
}
