package io.github.huoyucat.distributedsky.worker;

import net.minecraft.server.level.ServerPlayer;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Identifies the one internal Worker player without weakening the rule that
 * ordinary network players may never log in to a Worker.
 */
public final class VirtualPlayerRegistry {
    private static final Set<ServerPlayer> PLAYERS =
            Collections.newSetFromMap(
                    Collections.synchronizedMap(new IdentityHashMap<>()));
    private static final Set<UUID> PLAYER_IDS = ConcurrentHashMap.newKeySet();

    private VirtualPlayerRegistry() {
    }

    public static boolean isVirtual(ServerPlayer player) {
        return PLAYERS.contains(player);
    }

    public static boolean contains(UUID playerId) {
        return PLAYER_IDS.contains(playerId);
    }

    static void register(ServerPlayer player) {
        UUID playerId = player.getUUID();
        if (!PLAYER_IDS.add(playerId)) {
            throw new IllegalStateException(
                    "Virtual player UUID is already registered: " + playerId);
        }
        PLAYERS.add(player);
    }

    static void unregister(ServerPlayer player) {
        PLAYERS.remove(player);
        PLAYER_IDS.remove(player.getUUID());
    }
}
