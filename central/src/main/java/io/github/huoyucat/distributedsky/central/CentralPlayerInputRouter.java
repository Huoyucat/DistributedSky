package io.github.huoyucat.distributedsky.central;

import io.github.huoyucat.distributedsky.common.JsonCodec;
import io.github.huoyucat.distributedsky.common.PlayerIdentity;
import io.github.huoyucat.distributedsky.common.PlayerInput;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/**
 * Server-thread registry that diverts packets for visit players away from
 * Central's vanilla game logic and into the owning shard's next TickFrame.
 */
public final class CentralPlayerInputRouter {
    private static final Map<UUID, Route> ROUTES = new HashMap<>();
    private static final Set<UUID> MANAGED_PLAYERS = new HashSet<>();

    private CentralPlayerInputRouter() {
    }

    public static void activate(
            ServerPlayer player,
            String shardId,
            PlayerIdentity identity,
            long firstInputSequence) {
        requireServerThread(player);
        Objects.requireNonNull(shardId, "shardId");
        Objects.requireNonNull(identity, "identity");
        if (!player.getUUID().equals(identity.playerId())) {
            throw new IllegalArgumentException(
                    "Route identity does not match the real player");
        }
        if (ROUTES.putIfAbsent(
                player.getUUID(),
                new Route(
                        shardId,
                        identity,
                        new PlayerInputBuffer(firstInputSequence))) != null) {
            throw new IllegalStateException(
                    "Player already has an active shard route");
        }
        MANAGED_PLAYERS.add(player.getUUID());
    }

    public static void deactivate(ServerPlayer player) {
        requireServerThread(player);
        ROUTES.remove(player.getUUID());
    }

    public static boolean isActive(ServerPlayer player) {
        return ROUTES.containsKey(player.getUUID());
    }

    public static boolean isManaged(ServerPlayer player) {
        return MANAGED_PLAYERS.contains(player.getUUID());
    }

    public static Optional<String> shardId(ServerPlayer player) {
        Route route = ROUTES.get(player.getUUID());
        return route == null ? Optional.empty() : Optional.of(route.shardId);
    }

    public static void updateMenuSession(
            ServerPlayer player, UUID menuSessionId) {
        requireServerThread(player);
        Route route = requireRoute(player);
        route.menuSessionId = menuSessionId;
    }

    public static Optional<UUID> menuSession(ServerPlayer player) {
        Route route = ROUTES.get(player.getUUID());
        return route == null
                ? Optional.empty()
                : Optional.ofNullable(route.menuSessionId);
    }

    /**
     * @return true when Central must cancel the original vanilla handler.
     */
    public static boolean offer(
            ServerPlayer player,
            PlayerInput.PlayerInputType type,
            Object payload) {
        Route route = ROUTES.get(player.getUUID());
        if (route == null) {
            return false;
        }
        requireServerThread(player);
        try {
            route.buffer.offer(
                    type,
                    route.nextClientSequence++,
                    payload instanceof byte[] bytes
                            ? bytes
                            : JsonCodec.toJsonBytes(payload));
        } catch (PlayerInputBuffer.InputOverflowException exception) {
            player.connection.disconnect(Component.literal(
                    "待处理输入超过 64 个；Worker 未及时完成上一帧，连接已终止。"));
        }
        return true;
    }

    public static PlayerInputBuffer.DrainedInputs drain(
            ServerPlayer player) {
        requireServerThread(player);
        Route route = requireRoute(player);
        return route.buffer.drain(route.identity);
    }

    public static PlayerIdentity identity(ServerPlayer player) {
        return requireRoute(player).identity;
    }

    public static void clear() {
        ROUTES.clear();
        MANAGED_PLAYERS.clear();
    }

    private static Route requireRoute(ServerPlayer player) {
        Route route = ROUTES.get(player.getUUID());
        if (route == null) {
            throw new IllegalStateException("Player has no active shard route");
        }
        return route;
    }

    private static void requireServerThread(ServerPlayer player) {
        if (!player.level().getServer().isSameThread()) {
            throw new IllegalStateException(
                    "Player input routing must run on the server thread");
        }
    }

    private static final class Route {
        private final String shardId;
        private final PlayerIdentity identity;
        private final PlayerInputBuffer buffer;
        private long nextClientSequence = 1;
        private UUID menuSessionId;

        private Route(
                String shardId,
                PlayerIdentity identity,
                PlayerInputBuffer buffer) {
            this.shardId = shardId;
            this.identity = identity;
            this.buffer = buffer;
        }
    }
}
