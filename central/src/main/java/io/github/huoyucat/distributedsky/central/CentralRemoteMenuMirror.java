package io.github.huoyucat.distributedsky.central;

import io.github.huoyucat.distributedsky.common.ProtocolException;
import io.github.huoyucat.distributedsky.minecraft.PlayerStateCodec;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundContainerClosePacket;
import net.minecraft.network.protocol.game.ClientboundContainerSetContentPacket;
import net.minecraft.network.protocol.game.ClientboundOpenScreenPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.MenuType;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Projects a Worker menu onto the vanilla client without constructing a
 * gameplay-capable Central container. Worker-local container ids never cross
 * the protocol; Central allocates an independent client id per semantic
 * session and inbound clicks are routed by that session UUID.
 */
public final class CentralRemoteMenuMirror {
    private static final Map<UUID, OpenMenu> OPEN = new HashMap<>();
    private static int nextContainerId = 1;

    private CentralRemoteMenuMirror() {
    }

    public static void apply(
            ServerPlayer player,
            PlayerStateCodec.DecodedPlayerState state)
            throws ProtocolException {
        requireServerThread(player);
        OpenMenu current = OPEN.get(player.getUUID());
        if ("minecraft:inventory".equals(state.menuType())) {
            if (current != null) {
                player.connection.send(
                        new ClientboundContainerClosePacket(
                                current.containerId));
                OPEN.remove(player.getUUID());
            }
            player.connection.send(
                    new ClientboundContainerSetContentPacket(
                            0,
                            state.menuStateId(),
                            state.menuItems(),
                            state.cursor()));
            return;
        }

        Identifier identifier =
                Identifier.tryParse(state.menuType());
        MenuType<?> type = identifier == null
                ? null : BuiltInRegistries.MENU.getValue(identifier);
        if (type == null) {
            throw new ProtocolException(
                    "Worker returned an unknown menu type: "
                            + state.menuType());
        }
        if (current == null
                || !current.sessionId.equals(state.menuSessionId())) {
            if (current != null) {
                player.connection.send(
                        new ClientboundContainerClosePacket(
                                current.containerId));
            }
            current = new OpenMenu(
                    state.menuSessionId(),
                    allocateContainerId(),
                    -1);
            OPEN.put(player.getUUID(), current);
            player.connection.send(new ClientboundOpenScreenPacket(
                    current.containerId,
                    type,
                    Component.literal(state.menuType())));
        }
        if (current.stateId != state.menuStateId()) {
            player.connection.send(
                    new ClientboundContainerSetContentPacket(
                            current.containerId,
                            state.menuStateId(),
                            state.menuItems(),
                            state.cursor()));
            OPEN.put(
                    player.getUUID(),
                    new OpenMenu(
                            current.sessionId,
                            current.containerId,
                            state.menuStateId()));
        }
    }

    public static void clear(ServerPlayer player) {
        requireServerThread(player);
        OpenMenu current = OPEN.remove(player.getUUID());
        if (current != null && !player.hasDisconnected()) {
            player.connection.send(
                    new ClientboundContainerClosePacket(
                            current.containerId));
        }
    }

    public static boolean acceptsContainer(
            ServerPlayer player, int containerId) {
        OpenMenu current = OPEN.get(player.getUUID());
        return current == null
                ? containerId == 0
                : current.containerId == containerId;
    }

    public static void clearAll() {
        OPEN.clear();
    }

    private static int allocateContainerId() {
        int allocated = nextContainerId++;
        if (nextContainerId > 100) {
            nextContainerId = 1;
        }
        return allocated;
    }

    private static void requireServerThread(ServerPlayer player) {
        if (!player.level().getServer().isSameThread()) {
            throw new IllegalStateException(
                    "Remote menu mirror must run on server thread");
        }
    }

    private record OpenMenu(
            UUID sessionId,
            int containerId,
            int stateId
    ) {
    }
}
