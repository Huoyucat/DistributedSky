package io.github.huoyucat.distributedsky.worker;

import com.mojang.authlib.GameProfile;
import io.github.huoyucat.distributedsky.common.ProtocolException;
import io.github.huoyucat.distributedsky.minecraft.PlayerStateCodec;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.network.protocol.game.ServerboundAcceptTeleportationPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.level.GameType;
import net.minecraft.world.entity.player.Abilities;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.PositionMoveRotation;
import net.minecraft.world.phys.Vec3;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Owns one vanilla {@link ServerPlayer} whose connection terminates inside the
 * Worker process. The session must be opened and closed on the server thread.
 */
public final class VirtualPlayerSession implements AutoCloseable {
    private final MinecraftServer server;
    private final ServerPlayer player;
    private final VirtualPlayerConnection connection;
    private final VirtualPlayerInputApplier inputApplier =
            new VirtualPlayerInputApplier();
    private Object observedMenu;
    private UUID menuSessionId = UUID.randomUUID();
    private double lastSafeX;
    private double lastSafeY;
    private double lastSafeZ;
    private float lastSafeYaw;
    private float lastSafePitch;
    private boolean hasSafePosition;
    private boolean closed;

    private VirtualPlayerSession(
            MinecraftServer server,
            ServerPlayer player,
            VirtualPlayerConnection connection) {
        this.server = server;
        this.player = player;
        this.connection = connection;
    }

    public static VirtualPlayerSession open(
            MinecraftServer server,
            ServerLevel level,
            UUID playerId,
            String playerName,
            double x,
            double y,
            double z,
            float yaw,
            float pitch) {
        Objects.requireNonNull(server, "server");
        Objects.requireNonNull(level, "level");
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(playerName, "playerName");
        requireServerThread(server);
        if (playerName.isBlank() || playerName.length() > 16) {
            throw new IllegalArgumentException(
                    "Virtual player name must contain 1..16 characters");
        }
        if (server.getPlayerList().getPlayer(playerId) != null
                || VirtualPlayerRegistry.contains(playerId)) {
            throw new IllegalStateException(
                    "Player UUID is already active: " + playerId);
        }

        GameProfile profile = new GameProfile(playerId, playerName);
        ClientInformation clientInformation = ClientInformation.createDefault();
        ServerPlayer player =
                new ServerPlayer(server, level, profile, clientInformation);
        player.setPos(x, y, z);
        player.setYRot(yaw);
        player.setXRot(pitch);

        VirtualPlayerConnection connection = new VirtualPlayerConnection();
        CommonListenerCookie cookie =
                new CommonListenerCookie(profile, 0, clientInformation, false);
        VirtualPlayerRegistry.register(player);
        boolean placed = false;
        try {
            server.getPlayerList().placeNewPlayer(connection, player, cookie);
            placed = true;
            if (player.connection == null
                    || connection.getPacketListener() != player.connection) {
                throw new IllegalStateException(
                        "Vanilla did not attach the virtual play listener");
            }
            // Dedicated Workers boot in spectator mode. Changing the mode
            // broadcasts a PlayerInfo entry that reads player.connection, so
            // it must happen after placeNewPlayer installed the loopback
            // listener. GameTest defaults to creative and did not expose this
            // production-only ordering requirement.
            player.setGameMode(GameType.CREATIVE);
            ClientboundPlayerPositionPacket initialPosition =
                    connection.drainPackets().stream()
                            .filter(ClientboundPlayerPositionPacket.class::isInstance)
                            .map(ClientboundPlayerPositionPacket.class::cast)
                            .reduce((first, second) -> second)
                            .orElseThrow(() -> new IllegalStateException(
                                    "Vanilla login omitted the initial player position"));
            player.connection.handleAcceptTeleportPacket(
                    new ServerboundAcceptTeleportationPacket(
                            initialPosition.id()));
            player.connection.handleAcceptPlayerLoad(
                    new ServerboundPlayerLoadedPacket());
            connection.clearPackets();
            VirtualPlayerSession session =
                    new VirtualPlayerSession(server, player, connection);
            session.observedMenu = player.containerMenu;
            session.rememberSafePosition();
            return session;
        } finally {
            if (!placed) {
                VirtualPlayerRegistry.unregister(player);
            }
        }
    }

    public ServerPlayer player() {
        requireOpen();
        return player;
    }

    public ServerGamePacketListenerImpl listener() {
        requireOpen();
        return player.connection;
    }

    public List<Packet<?>> drainPackets() {
        requireOpen();
        return connection.drainPackets();
    }

    public int capturedPacketCount() {
        requireOpen();
        return connection.capturedPacketCount();
    }

    /**
     * Captures a position correction without putting the loopback listener
     * into vanilla's teleport-ack waiting state. Central translates this
     * semantic packet and allocates its own client-facing teleport id.
     */
    public void captureCurrentPositionCorrection() {
        requireOpen();
        connection.send(ClientboundPlayerPositionPacket.of(
                0,
                PositionMoveRotation.of(player),
                Set.of()));
    }

    /**
     * Last-line boundary check after the complete vanilla world Tick. This
     * catches collision, knockback, riding, or modded movement paths that do
     * not pass through the normal Entity.move guard.
     */
    public boolean enforceOwnedBoundary() throws ProtocolException {
        requireOpen();
        if (WorkerGuard.allowsOwnedBox(player.getBoundingBox())) {
            rememberSafePosition();
            return false;
        }
        if (!hasSafePosition) {
            throw new ProtocolException(
                    "VirtualPlayer left the owned chunk without a safe position");
        }
        player.absSnapTo(
                lastSafeX, lastSafeY, lastSafeZ,
                lastSafeYaw, lastSafePitch);
        player.setDeltaMovement(Vec3.ZERO);
        captureCurrentPositionCorrection();
        return true;
    }

    public EncodedPlayerState encodeState() throws java.io.IOException {
        requireOpen();
        refreshMenuSession();
        return VirtualPlayerStateCodec.encode(server, player, menuSessionId);
    }

    private void refreshMenuSession() {
        if (observedMenu != player.containerMenu) {
            observedMenu = player.containerMenu;
            menuSessionId = UUID.randomUUID();
        }
    }

    public UUID menuSessionId() {
        requireOpen();
        refreshMenuSession();
        return menuSessionId;
    }

    /**
     * Restores an acknowledged Central baseline without invoking gameplay.
     * Online transfer always closes remote menus first, so v3 recovery accepts
     * only the vanilla inventory menu.
     */
    public void restoreState(
            PlayerStateCodec.DecodedPlayerState state)
            throws ProtocolException {
        requireOpen();
        if (!player.getUUID().equals(state.playerId())) {
            throw new ProtocolException(
                    "Restored player UUID differs from VirtualPlayer");
        }
        if (!"minecraft:inventory".equals(state.menuType())) {
            throw new ProtocolException(
                    "Recovery baseline must have a closed menu");
        }
        if (state.menuItems().size()
                != player.inventoryMenu.getItems().size()) {
            throw new ProtocolException(
                    "Recovery inventory-menu slot count mismatch");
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
        for (int slot = 0; slot < state.menuItems().size(); slot++) {
            player.inventoryMenu.getSlot(slot)
                    .set(state.menuItems().get(slot).copy());
        }
        player.inventoryMenu.setCarried(state.cursor());
        player.inventoryMenu.broadcastFullState();
        menuSessionId = state.menuSessionId();
        observedMenu = player.containerMenu;
        // If a legacy baseline is too close to the edge, retain the safe
        // marker spawn remembered during open(). The post-Tick guard will
        // correct it instead of making recovery fatal.
        rememberSafePosition();
        connection.clearPackets();
    }

    private void rememberSafePosition() {
        if (!WorkerGuard.allowsOwnedBox(player.getBoundingBox())) {
            return;
        }
        lastSafeX = player.getX();
        lastSafeY = player.getY();
        lastSafeZ = player.getZ();
        lastSafeYaw = player.getYRot();
        lastSafePitch = player.getXRot();
        hasSafePosition = true;
    }

    public AppliedPlayerInputs applyInputs(
            io.github.huoyucat.distributedsky.common.PlayerIdentity identity,
            long minSeqExpected,
            java.util.List<io.github.huoyucat.distributedsky.common.PlayerInput> inputs,
            java.util.List<byte[]> payloads)
            throws io.github.huoyucat.distributedsky.common.ProtocolException {
        requireOpen();
        return inputApplier.apply(
                identity, minSeqExpected, inputs, payloads, this);
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        requireServerThread(server);
        closed = true;
        try {
            if (server.getPlayerList().getPlayer(player.getUUID()) == player) {
                server.getPlayerList().remove(player);
            }
        } finally {
            VirtualPlayerRegistry.unregister(player);
        }
    }

    private void requireOpen() {
        if (closed) {
            throw new IllegalStateException("Virtual player session is closed");
        }
    }

    private static void requireServerThread(MinecraftServer server) {
        if (!server.isSameThread()) {
            throw new IllegalStateException(
                    "Virtual player lifecycle must run on the server thread");
        }
    }
}
