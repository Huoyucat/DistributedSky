package io.github.huoyucat.distributedsky.central;

import com.mojang.authlib.GameProfile;
import io.github.huoyucat.distributedsky.common.AtomicFiles;
import io.github.huoyucat.distributedsky.common.BlockCoordinate;
import io.github.huoyucat.distributedsky.common.BuildFingerprint;
import io.github.huoyucat.distributedsky.common.CentralHelloAck;
import io.github.huoyucat.distributedsky.common.ComponentKind;
import io.github.huoyucat.distributedsky.common.FrameAck;
import io.github.huoyucat.distributedsky.common.FrameValidator;
import io.github.huoyucat.distributedsky.common.GlobalTickContext;
import io.github.huoyucat.distributedsky.common.JsonCodec;
import io.github.huoyucat.distributedsky.common.LeaseGrant;
import io.github.huoyucat.distributedsky.common.LeaseRenewRequest;
import io.github.huoyucat.distributedsky.common.ProtocolConstants;
import io.github.huoyucat.distributedsky.common.ProtocolError;
import io.github.huoyucat.distributedsky.common.ProtocolException;
import io.github.huoyucat.distributedsky.common.PlayerIdentity;
import io.github.huoyucat.distributedsky.common.PlayerStateDelta;
import io.github.huoyucat.distributedsky.common.PlayerTransferAck;
import io.github.huoyucat.distributedsky.common.PlayerTransferRequest;
import io.github.huoyucat.distributedsky.common.ProtocolHashes;
import io.github.huoyucat.distributedsky.common.ShardDefinition;
import io.github.huoyucat.distributedsky.common.ShardLifecycleState;
import io.github.huoyucat.distributedsky.common.ShardStateRecord;
import io.github.huoyucat.distributedsky.common.SnapshotHash;
import io.github.huoyucat.distributedsky.common.TickFrameRequest;
import io.github.huoyucat.distributedsky.common.TickFrameResult;
import io.github.huoyucat.distributedsky.common.TickRange;
import io.github.huoyucat.distributedsky.common.WireFrame;
import io.github.huoyucat.distributedsky.common.WireMessageType;
import io.github.huoyucat.distributedsky.common.WorkerHeartbeat;
import io.github.huoyucat.distributedsky.minecraft.CanonicalGameRules;
import io.github.huoyucat.distributedsky.minecraft.PlayerStateCodec;
import io.github.huoyucat.distributedsky.common.WorkerHello;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ChunkLevel;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.server.network.ServerLoginPacketListenerImpl;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.TicketStorage;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

public final class CentralController implements AutoCloseable, CentralNetworkServer.Handler {
    private static final Logger LOGGER = DistributedSkyCentral.LOGGER;
    private static final int MAX_SHARDS = 3;
    private static final int UNLOAD_TIMEOUT_TICKS = 1200;
    private static final Set<String> HEARTBEAT_FIELDS = Set.of(
            "workerId", "leaseId", "fenceEpoch", "paused", "sentAt");
    private static final Set<String> RENEW_FIELDS = Set.of(
            "leaseId", "workerId", "shardId", "fenceEpoch",
            "acknowledgedRevision", "acknowledgedTick", "headFrameHash", "requestedAt");
    private static final Set<String> RESULT_FIELDS = Set.of(
            "frameId", "requestId", "worldId", "shardId", "workerId",
            "leaseId", "fenceEpoch", "baseRevision", "tickRange",
            "previousFrameHash", "requestHash", "haloBeforeHash", "haloAfterHash",
            "components", "playerStateDelta", "clientEffects",
            "frameHash", "workerVersion", "completedAt", "success");
    private static final Set<String> TRANSFER_ACK_FIELDS = Set.of(
            "transferId", "phase", "playerId", "ownershipEpoch", "accepted",
            "lastAppliedSeq", "playerStateHash", "playerPayloadHash",
            "playerPayloadLength", "playerPayloadIndex", "message",
            "respondedAt", "ackHash");

    private final MinecraftServer server;
    private final ServerLevel level;
    private final CentralPaths paths;
    private final CentralConfig config;
    private final Map<String, ShardRuntime> runtimes = new HashMap<>();
    private final Map<String, JournalReplay.RecoveredPlayerState>
            recoveredPlayerStates = new HashMap<>();
    private final Map<UUID, FrameAck> committedFrames = new HashMap<>();
    private final Map<UUID, PendingIslandSwitch> islandSwitches =
            new HashMap<>();
    private final ExecutorService journalExecutor =
            Executors.newSingleThreadExecutor(task -> {
                Thread thread = new Thread(task, "DistributedSky-Journal");
                thread.setDaemon(true);
                return thread;
            });
    private CentralRegistryState state;
    private CentralNetworkServer network;
    private boolean closing;

    private CentralController(
            MinecraftServer server,
            ServerLevel level,
            CentralPaths paths,
            CentralConfig config,
            CentralRegistryState state
    ) {
        this.server = server;
        this.level = level;
        this.paths = paths;
        this.config = config;
        this.state = state;
    }

    public static CentralController start(MinecraftServer server)
            throws IOException, ProtocolException {
        CentralPaths paths = CentralBootstrap.paths();
        CentralConfig config = CentralBootstrap.config();
        if (paths == null || config == null) {
            paths = CentralPaths.resolve(
                    net.fabricmc.loader.api.FabricLoader.getInstance().getGameDir());
            config = CentralConfig.loadOrCreate(paths.configFile());
        }
        ServerLevel level = server.getLevel(Level.OVERWORLD);
        if (level == null) {
            throw new ProtocolException("Overworld is unavailable");
        }
        CentralRegistryState state = CentralBootstrap.state();
        if (state == null) {
            state = CentralRegistryState.fresh();
            JsonCodec.write(paths.stateFile(), state);
        }
        CentralController controller =
                new CentralController(server, level, paths, config, state);
        controller.recoverWriteAheadLogs();
        controller.recoverDeltaJournals();
        controller.recoverPlayerTransfers();
        controller.invalidateRestartedLeases();
        if (config.networkEnabled()) {
            controller.network = CentralNetworkServer.start(config, paths, controller);
        } else {
            LOGGER.warn("[DistributedSky Central] Worker network is disabled. "
                    + "Provision PKCS12 mTLS stores and set networkEnabled=true before starting shards.");
        }
        FreezeGuard.restore(controller.state);
        LOGGER.info("[DistributedSky Central] Protocol v3 ready: worldId={}, shards={}, network={}",
                state.worldId(), state.shards().size(), config.networkEnabled());
        return controller;
    }

    public int status(CommandSourceStack source, String shardId) {
        if (shardId == null) {
            StringBuilder output = new StringBuilder()
                    .append("DistributedSky Central ").append(ProtocolConstants.VERSION)
                    .append("\nworldId=").append(state.worldId())
                    .append(" registryRevision=").append(state.registryRevision())
                    .append(" network=").append(config.networkEnabled())
                    .append(" connectedWorkers=")
                    .append(network == null ? Set.of() : network.connectedWorkers());
            for (ShardStateRecord shard : state.shards()) {
                output.append("\n").append(statusLine(shard));
            }
            source.sendSuccess(() -> Component.literal(output.toString()), false);
            return 1;
        }
        try {
            ShardStateRecord shard = state.requireShard(shardId);
            source.sendSuccess(() -> Component.literal(statusLine(shard)), false);
            return 1;
        } catch (ProtocolException exception) {
            source.sendFailure(Component.literal(exception.getMessage()));
            return 0;
        }
    }

    public int register(CommandSourceStack source, String shardId, String workerId) {
        try {
            if (state.shards().size() >= MAX_SHARDS) {
                throw new ProtocolException("Protocol v2 milestone supports exactly three shards");
            }
            ShardDefinition.requireId(shardId, "shardId");
            ShardDefinition.requireId(workerId, "workerId");
            ServerPlayer player = source.getPlayerOrException();
            HitResult hit = player.pick(8.0D, 1.0F, false);
            if (!(hit instanceof BlockHitResult blockHit)
                    || hit.getType() != HitResult.Type.BLOCK) {
                throw new ProtocolException("请将准星指向 8 格内的基岩");
            }
            return registerAt(source, shardId, workerId, blockHit.getBlockPos(), player);
        } catch (Exception exception) {
            return failCommand(source, "register", exception);
        }
    }

    /**
     * Internal hand-off used by the asynchronous login/visit state machine.
     * It deliberately does not teleport or complete login; ownership must be
     * acquired before this route is exposed to a client.
     */
    public void attachVisitPlayer(
            ServerPlayer player,
            String shardId,
            PlayerIdentity identity) throws ProtocolException {
        if (!server.isSameThread()) {
            throw new IllegalStateException(
                    "Visit ownership must change on the server thread");
        }
        ShardStateRecord shard = state.requireShard(shardId);
        ShardRuntime runtime = runtimes.get(shardId);
        if (shard.state() != ShardLifecycleState.LEASED
                || runtime == null || runtime.lease == null) {
            throw new ProtocolException("目标岛没有有效 Worker 租约");
        }
        if (runtime.visitPlayer != null) {
            throw new ProtocolException("目标岛已有玩家");
        }
        if (runtime.pendingPlayerTransfer != null) {
            throw new ProtocolException("目标岛正在处理玩家所有权");
        }
        boolean playerAlreadyAssigned = runtimes.values().stream()
                .anyMatch(candidate ->
                        candidate.visitPlayer == player
                                || (candidate.pendingPlayerTransfer != null
                                && candidate.pendingPlayerTransfer.player
                                == player));
        if (playerAlreadyAssigned) {
            throw new ProtocolException(
                    "该玩家已有进行中或已提交的 Worker 所有权");
        }
        byte[] initialPayload;
        String initialStateHash;
        String initialPayloadHash;
        long initialLastAppliedSeq;
        if (runtime.playerPayload != null
                && identity.playerId().equals(runtime.playerId)) {
            initialPayload = runtime.playerPayload.clone();
            initialStateHash = runtime.playerStateHash;
            initialPayloadHash = runtime.playerPayloadHash;
            initialLastAppliedSeq = runtime.playerLastAppliedSeq;
        } else {
            player.closeContainer();
            BlockCoordinate marker = shard.shard().markerPos();
            try {
                PlayerStateCodec.EncodedPlayerState initial =
                        PlayerStateCodec.encodeAt(
                                server,
                                player,
                                UUID.randomUUID(),
                                marker.x() + 0.5D,
                                marker.y() + 1.0D,
                                marker.z() + 0.5D,
                                player.getYRot(),
                                player.getXRot());
                initialPayload = initial.payload();
                initialStateHash = initial.stateHash();
                initialPayloadHash = initial.payloadHash();
                initialLastAppliedSeq = 0L;
            } catch (IOException exception) {
                throw new ProtocolException(
                        "无法编码玩家初始状态", exception);
            }
        }
        runtime.pendingPlayerTransfer = PendingPlayerTransfer.waiting(
                UUID.randomUUID(),
                player,
                identity,
                Instant.now().plusSeconds(ProtocolConstants.PLAYER_TRANSFER_DEADLINE_SECONDS),
                initialLastAppliedSeq,
                initialStateHash,
                initialPayloadHash,
                initialPayload);
    }

    /**
     * Starts Worker ownership while vanilla login is held by Fabric's
     * non-blocking login synchronizer. This method is safe to call from a
     * network event; all state selection and mutation is moved to the server
     * thread.
     */
    public void beginLogin(
            GameProfile profile,
            ServerLoginPacketListenerImpl listener,
            CompletableFuture<Void> gate) {
        server.execute(() -> {
            try {
                if (profile.id() == null
                        || profile.name() == null
                        || profile.name().isBlank()) {
                    throw new ProtocolException(
                            "Central 未取得已认证的 GameProfile");
                }
                if (runtimes.values().stream().anyMatch(runtime ->
                        (runtime.visitPlayer != null
                                && profile.id().equals(
                                runtime.visitPlayer.getUUID()))
                                || (runtime.pendingPlayerTransfer != null
                                && profile.id().equals(
                                runtime.pendingPlayerTransfer.identity
                                        .playerId()))
                                || (runtime.awaitingLogin != null
                                && profile.id().equals(
                                runtime.awaitingLogin.identity.playerId())))) {
                    throw new ProtocolException(
                            "同一 UUID 已在线或正在登录");
                }
                ShardStateRecord target = state.shards().stream()
                        .filter(shard ->
                                shard.state()
                                        == ShardLifecycleState.LEASED)
                        .filter(shard -> {
                            ShardRuntime runtime = runtimes.get(
                                    shard.shard().shardId());
                            return runtime != null
                                    && runtime.lease != null
                                    && runtime.visitPlayer == null
                                    && runtime.pendingPlayerTransfer == null
                                    && runtime.awaitingLogin == null;
                        })
                        .sorted(Comparator
                                .comparing((ShardStateRecord shard) ->
                                        !profile.id().equals(
                                                runtimes.get(
                                                        shard.shard().shardId())
                                                        .playerId))
                                .thenComparing(shard ->
                                        shard.shard().shardId()))
                        .findFirst()
                        .orElseThrow(() -> new ProtocolException(
                                "没有可用空岛：三座岛均被占用或 Worker 未就绪"));
                ShardRuntime runtime = runtimes.get(
                        target.shard().shardId());
                PlayerIdentity identity = new PlayerIdentity(
                        profile.id(),
                        profile.name(),
                        UUID.randomUUID(),
                        nextOwnershipEpoch(profile.id()));
                PlayerBaseline baseline =
                        latestPlayerBaseline(profile.id());
                byte[] initialPayload = null;
                String stateHash = ProtocolConstants.ABSENT_HASH;
                String payloadHash = ProtocolConstants.ABSENT_HASH;
                long lastAppliedSeq = 0L;
                if (baseline != null) {
                    PlayerStateCodec.EncodedPlayerState encoded;
                    if (baseline.shardId.equals(
                            target.shard().shardId())) {
                        encoded = new PlayerStateCodec.EncodedPlayerState(
                                baseline.payload,
                                baseline.stateHash,
                                baseline.payloadHash);
                    } else {
                        BlockCoordinate marker =
                                target.shard().markerPos();
                        encoded = PlayerStateCodec.relocate(
                                profile.id(),
                                baseline.payload,
                                baseline.stateHash,
                                marker.x() + 0.5D,
                                marker.y() + 1.0D,
                                marker.z() + 0.5D,
                                0.0F,
                                0.0F);
                    }
                    initialPayload = encoded.payload();
                    stateHash = encoded.stateHash();
                    payloadHash = encoded.payloadHash();
                    lastAppliedSeq = baseline.lastAppliedSeq;
                }
                runtime.pendingPlayerTransfer =
                        PendingPlayerTransfer.waitingLogin(
                                UUID.randomUUID(),
                                identity,
                                Instant.now().plusSeconds(ProtocolConstants.PLAYER_TRANSFER_DEADLINE_SECONDS),
                                lastAppliedSeq,
                                stateHash,
                                payloadHash,
                                initialPayload,
                                listener,
                                gate);
            } catch (Exception exception) {
                listener.disconnect(Component.literal(
                        "无法进入 DistributedSky：" + exception.getMessage()));
                gate.complete(null);
            }
        });
    }

    public void completeLogin(ServerPlayer player) {
        if (!server.isSameThread()) {
            server.execute(() -> completeLogin(player));
            return;
        }
        Map.Entry<String, ShardRuntime> assigned =
                runtimes.entrySet().stream()
                        .filter(entry ->
                                entry.getValue().awaitingLogin != null
                                        && player.getUUID().equals(
                                        entry.getValue().awaitingLogin
                                                .identity.playerId()))
                        .findFirst()
                        .orElse(null);
        if (assigned == null) {
            player.connection.disconnect(Component.literal(
                    "登录所有权未由 Worker 确认。"));
            return;
        }
        ShardRuntime runtime = assigned.getValue();
        AwaitingLogin awaiting = runtime.awaitingLogin;
        try {
            /*
             * A previous connection may have been torn down from inside a
             * packet handler before Fabric delivered its disconnect callback.
             * beginLogin already proved that no live/pending ownership exists
             * for this UUID, so removing a leftover route here is safe.
             */
            CentralPlayerInputRouter.deactivate(player);
            CentralPlayerInputRouter.activate(
                    player,
                    assigned.getKey(),
                    awaiting.identity,
                    Math.addExact(awaiting.lastAppliedSeq, 1L));
            runtime.visitPlayer = player;
            runtime.playerIdentity = awaiting.identity;
            FreezeGuard.withAtomicTeleport(() -> {
                CentralPlayerStateMirror.applyInitial(
                        player, runtime.playerMirror);
                return null;
            });
            runtime.awaitingLogin = null;
            player.sendSystemMessage(Component.literal(
                    "已进入空岛 " + assigned.getKey()
                            + "，游戏逻辑由绑定 Worker 计算。"));
        } catch (Exception exception) {
            runtime.awaitingLogin = null;
            player.connection.disconnect(Component.literal(
                    "无法应用 Worker 玩家状态。"));
            failShard(assigned.getKey(), exception);
        }
    }

    /**
     * Cancels a login ownership transaction without failing the Shard. A
     * vanilla client may disconnect after Worker COMMIT but before JOIN; that
     * is a normal network outcome, not corruption of the world authority.
     */
    public void cancelLogin(ServerLoginPacketListenerImpl listener) {
        if (!server.isSameThread()) {
            server.execute(() -> cancelLogin(listener));
            return;
        }
        for (Map.Entry<String, ShardRuntime> entry : runtimes.entrySet()) {
            String shardId = entry.getKey();
            ShardRuntime runtime = entry.getValue();
            try {
                PendingPlayerTransfer transfer = runtime.pendingPlayerTransfer;
                if (transfer != null && transfer.loginListener == listener) {
                    transfer.loginDisconnected = true;
                    transfer.loginGate.complete(null);
                    if (transfer.phase == TransferPhase.WAITING_DRAIN) {
                        runtime.pendingPlayerTransfer = null;
                    } else if (transfer.phase == TransferPhase.PREPARING) {
                        sendPlayerTransferRequest(
                                state.requireShard(shardId),
                                runtime,
                                transfer,
                                PlayerTransferRequest.Phase.ABORT);
                        transfer.phase = TransferPhase.ABORTING;
                    }
                    LOGGER.info(
                            "[DistributedSky Central] Login disconnected; "
                                    + "ownership transaction {} for {} is cancelling",
                            transfer.transferId,
                            shardId);
                    return;
                }
                AwaitingLogin awaiting = runtime.awaitingLogin;
                if (awaiting != null && awaiting.loginListener == listener) {
                    beginAbandonedLoginRelease(
                            state.requireShard(shardId),
                            runtime,
                            awaiting,
                            "client disconnected before JOIN");
                    return;
                }
            } catch (Exception exception) {
                LOGGER.error(
                        "[DistributedSky Central] Could not cancel login ownership for {}",
                        shardId,
                        exception);
                runtime.connectionLost = true;
                return;
            }
        }
    }

    public int visitShard(
            CommandSourceStack source, String shardId) {
        try {
            ServerPlayer player = source.getPlayerOrException();
            String current = CentralPlayerInputRouter.shardId(player)
                    .orElse(null);
            if (shardId.equals(current)) {
                source.sendSuccess(() -> Component.literal(
                        "你已经在空岛 " + shardId), false);
                return 1;
            }
            if (current != null) {
                beginIslandSwitch(player, current, shardId);
                source.sendSuccess(() -> Component.literal(
                        "正在安全持久化 " + current + " 并切换到 "
                                + shardId + "；切换期间输入暂停。"),
                        false);
                return 1;
            }
            long ownershipEpoch = nextOwnershipEpoch(player.getUUID());
            PlayerIdentity identity = new PlayerIdentity(
                    player.getUUID(),
                    player.getGameProfile().name(),
                    UUID.randomUUID(),
                    ownershipEpoch);
            attachVisitPlayer(player, shardId, identity);
            source.sendSuccess(() -> Component.literal(
                    "正在等待 " + shardId + " 的 Worker 接管；完成前输入仍由 Central 处理。"),
                    false);
            return 1;
        } catch (Exception exception) {
            return failCommand(source, "visit", exception);
        }
    }

    private void beginIslandSwitch(
            ServerPlayer player,
            String sourceShardId,
            String targetShardId) throws Exception {
        if (sourceShardId.equals(targetShardId)) {
            return;
        }
        ShardRuntime sourceRuntime = runtimes.get(sourceShardId);
        ShardRuntime targetRuntime = runtimes.get(targetShardId);
        ShardStateRecord target = state.requireShard(targetShardId);
        if (sourceRuntime == null
                || sourceRuntime.visitPlayer != player
                || sourceRuntime.playerIdentity == null) {
            throw new ProtocolException(
                    "源岛玩家所有权状态不完整");
        }
        if (target.state() != ShardLifecycleState.LEASED
                || targetRuntime == null
                || targetRuntime.lease == null
                || targetRuntime.visitPlayer != null
                || targetRuntime.pendingPlayerTransfer != null
                || targetRuntime.awaitingLogin != null) {
            throw new ProtocolException(
                    "目标岛未就绪或已有玩家");
        }
        if (islandSwitches.containsKey(player.getUUID())) {
            throw new ProtocolException("该玩家已有切岛事务");
        }
        player.closeContainer();
        PlayerIdentity targetIdentity = new PlayerIdentity(
                player.getUUID(),
                player.getGameProfile().name(),
                UUID.randomUUID(),
                nextOwnershipEpoch(player.getUUID()));
        UUID transferId = UUID.randomUUID();
        PlayerTransferStore.start(
                paths.playerTransfersDirectory(),
                transferId,
                player.getUUID(),
                sourceShardId,
                targetShardId,
                sourceRuntime.playerOwnershipEpoch,
                targetIdentity.ownershipEpoch(),
                Instant.now());
        islandSwitches.put(
                player.getUUID(),
                new PendingIslandSwitch(
                        transferId,
                        player,
                        sourceShardId,
                        targetShardId,
                        targetIdentity,
                        Instant.now().plusSeconds(20L)));
        CentralPlayerInputRouter.deactivate(player);
        CentralRemoteMenuMirror.clear(player);
        sourceRuntime.detachRequested = true;
    }

    public void detachVisitPlayer(ServerPlayer player) {
        if (!server.isSameThread()) {
            throw new IllegalStateException(
                    "Visit ownership must change on the server thread");
        }
        CentralPlayerInputRouter.shardId(player).ifPresent(shardId -> {
            ShardRuntime runtime = runtimes.get(shardId);
            if (runtime != null && runtime.visitPlayer == player) {
                runtime.detachRequested = true;
            }
        });
        CentralPlayerInputRouter.deactivate(player);
    }

    public int registerAt(
            CommandSourceStack source,
            String shardId,
            String workerId,
            BlockPos marker
    ) {
        try {
            return registerAt(source, shardId, workerId, marker, null);
        } catch (Exception exception) {
            return failCommand(source, "registerAt", exception);
        }
    }

    private int registerAt(
            CommandSourceStack source,
            String shardId,
            String workerId,
            BlockPos marker,
            ServerPlayer allowedPlayer
    ) throws Exception {
            if (state.shards().size() >= MAX_SHARDS) {
                throw new ProtocolException("Protocol v2 milestone supports exactly three shards");
            }
            ShardDefinition.requireId(shardId, "shardId");
            ShardDefinition.requireId(workerId, "workerId");
            if (!level.getBlockState(marker).is(Blocks.BEDROCK)) {
                throw new ProtocolException("目标坐标不是基岩");
            }
            ChunkPos owned = ChunkPos.containing(marker);
            ShardDefinition definition = new ShardDefinition(
                    state.worldId(),
                    shardId,
                    ProtocolConstants.DIMENSION,
                    new BlockCoordinate(marker.getX(), marker.getY(), marker.getZ()),
                    new io.github.huoyucat.distributedsky.common.ChunkCoordinate(
                            owned.x(), owned.z()),
                    workerId,
                    ProtocolConstants.HALO_RADIUS);
            for (ServerPlayer other : level.players()) {
                if (other != allowedPlayer && definition.containsHalo(
                        other.chunkPosition().x(), other.chunkPosition().z())) {
                    throw new ProtocolException(
                            "halo 内存在玩家: " + other.getName().getString());
                }
            }
            requireNoForceLoad(definition);
            forEachHalo(definition, (x, z) ->
                    level.getChunkSource().getChunk(x, z, ChunkStatus.FULL, true));
            server.saveEverything(true, true, true);
            persist(state.register(definition));
            source.sendSuccess(() -> Component.literal(
                    "已登记 " + shardId + "：ownedChunk=(" + owned.x() + "," + owned.z()
                            + ") halo=5x5 worker=" + workerId), true);
            return 1;
    }

    public int startShard(CommandSourceStack source, String shardId) {
        try {
            ShardStateRecord shard = state.requireShard(shardId);
            if (shard.state() != ShardLifecycleState.REGISTERED
                    && shard.state() != ShardLifecycleState.PAUSED
                    && shard.state() != ShardLifecycleState.FROZEN) {
                throw new ProtocolException("Shard 当前状态不能启动: " + shard.state());
            }
            beginSnapshotPreparation(source, shard, shard.frozenAndFenced(), false);
            return 1;
        } catch (Exception exception) {
            return failCommand(source, "start", exception);
        }
    }

    public int recoverShard(CommandSourceStack source, String shardId) {
        try {
            ShardStateRecord shard = state.requireShard(shardId);
            if (shard.state() != ShardLifecycleState.FAILED) {
                throw new ProtocolException(
                        "只有 FAILED Shard 可以执行确认恢复: " + shard.state());
            }
            if (runtimes.containsKey(shardId)) {
                throw new ProtocolException("FAILED Shard 仍有运行态，拒绝覆盖");
            }
            beginSnapshotPreparation(
                    source, shard, shard.recoverFromFailure(), true);
            return 1;
        } catch (Exception exception) {
            return failCommand(source, "recover", exception);
        }
    }

    private void beginSnapshotPreparation(
            CommandSourceStack source,
            ShardStateRecord shard,
            ShardStateRecord frozen,
            boolean recovery
    ) throws Exception {
        if (network == null) {
            throw new ProtocolException("mTLS Worker 网络尚未启用");
        }
        if (network.session(shard.shard().workerId()).isEmpty()) {
            throw new ProtocolException(
                    "绑定 Worker 未连接: " + shard.shard().workerId());
        }
        FreezeGuard.withAdministrativeBypass(() -> {
            requireMarker(shard.shard());
            requireHaloEmpty(shard.shard());
            requireNoForceLoad(shard.shard());
            server.saveEverything(true, true, true);
            return null;
        });

        persist(state.update(shard.shard().shardId(), ignored -> frozen));
        removeViewerAndHaloTickets(shard.shard());
        ShardRuntime runtime = new ShardRuntime();
        restoreRecoveredPlayer(shard.shard().shardId(), runtime);
        runtime.preparing = true;
        runtimes.put(shard.shard().shardId(), runtime);
        String message = recovery
                ? " 已从 Central 最后持久 revision 进入恢复，失败帧已丢弃；等待重新生成 Snapshot"
                : " 已冻结，等待 5x5 halo 卸载并生成 Snapshot";
        source.sendSuccess(() -> Component.literal(
                "Shard " + shard.shard().shardId() + message), true);
    }

    public int pauseShard(CommandSourceStack source, String shardId) {
        try {
            ShardStateRecord shard = state.requireShard(shardId);
            ShardRuntime runtime = runtimes.get(shardId);
            if (shard.state() == ShardLifecycleState.FROZEN
                    && runtime != null && runtime.preparing) {
                runtime.preparing = false;
                finishPause(shardId, runtime);
            } else if (shard.state() == ShardLifecycleState.LEASED
                    || shard.state() == ShardLifecycleState.COMMITTING) {
                if (runtime == null) {
                    throw new ProtocolException("Shard 运行态丢失，保持冻结");
                }
                runtime.draining = true;
                if (runtime.inFlight == null
                        && shard.state() == ShardLifecycleState.LEASED) {
                    beginDurableBarrier(
                            shardId, runtime, () -> finishPause(shardId, runtime));
                }
            } else {
                throw new ProtocolException("Shard 当前状态不能暂停: " + shard.state());
            }
            source.sendSuccess(() -> Component.literal(
                    "Shard " + shardId + " 正在排空当前 TickFrame"), true);
            return 1;
        } catch (Exception exception) {
            return failCommand(source, "pause", exception);
        }
    }

    public int snapshotShard(CommandSourceStack source, String shardId) {
        try {
            ShardStateRecord shard = state.requireShard(shardId);
            ShardRuntime runtime = runtimes.get(shardId);
            if (shard.state() != ShardLifecycleState.LEASED || runtime == null) {
                throw new ProtocolException("仅运行中的 Shard 可请求在线 Snapshot");
            }
            runtime.compactionRequested = true;
            if (runtime.inFlight == null) {
                beginDurableBarrier(
                        shardId, runtime, () -> compact(shardId, runtime));
            }
            source.sendSuccess(() -> Component.literal(
                    "Shard " + shardId + " 将在当前帧 ACK 后压缩 Snapshot"), true);
            return 1;
        } catch (Exception exception) {
            return failCommand(source, "snapshot", exception);
        }
    }

    public int removeShard(CommandSourceStack source, String shardId) {
        try {
            ShardStateRecord shard = state.requireShard(shardId);
            if (shard.state() != ShardLifecycleState.REGISTERED
                    && shard.state() != ShardLifecycleState.PAUSED) {
                throw new ProtocolException("只能删除 REGISTERED/PAUSED Shard");
            }
            runtimes.remove(shardId);
            persist(state.remove(shardId));
            source.sendSuccess(() -> Component.literal(
                    "已移除 Shard " + shardId + "；Snapshot/WAL 审计文件仍保留"), true);
            return 1;
        } catch (Exception exception) {
            return failCommand(source, "remove", exception);
        }
    }

    public void tick() {
        for (ShardStateRecord shard : List.copyOf(state.shards())) {
            try {
                ShardRuntime runtime = runtimes.get(shard.shard().shardId());
                if (runtime == null) {
                    continue;
                }
                if (runtime.preparing) {
                    tickPreparing(shard, runtime);
                    continue;
                }
                synchronizeDurableState(runtime);
                if (runtime.journal != null && runtime.journal.failure() != null) {
                    throw new ProtocolException(
                            "Delta Journal 后台发布失败", runtime.journal.failure());
                }
                if (runtime.lease != null
                        && !runtime.lease.isValidAt(Instant.now())) {
                    beginDurableBarrier(
                            shard.shard().shardId(), runtime,
                            () -> expireLease(shard.shard().shardId(), runtime));
                    continue;
                }
                if (runtime.connectionLost
                        || (network != null
                        && network.session(shard.shard().workerId()).isEmpty())) {
                    beginDurableBarrier(
                            shard.shard().shardId(), runtime,
                            () -> expireLease(shard.shard().shardId(), runtime));
                    continue;
                }
                if (runtime.pendingPlayerTransfer != null) {
                    tickPlayerTransfer(shard, runtime);
                    continue;
                }
                if (runtime.awaitingLogin != null) {
                    if (Instant.now().isAfter(
                            runtime.awaitingLogin.deadline)) {
                        beginAbandonedLoginRelease(
                                shard,
                                runtime,
                                runtime.awaitingLogin,
                                "JOIN timeout after Worker ownership commit");
                    }
                    continue;
                }
                if (runtime.detachRequested) {
                    if (runtime.inFlight == null
                            && !runtime.barrierPending) {
                        beginDurableBarrier(
                                shard.shard().shardId(),
                                runtime,
                                () -> beginPlayerRelease(
                                        shard, runtime));
                    }
                    continue;
                }
                if (shard.state() == ShardLifecycleState.LEASED
                        && !runtime.draining
                        && !runtime.barrierPending
                        && runtime.journal != null
                        && runtime.journal.canAccept()
                        && runtime.inFlight == null) {
                    collectTickContext(shard, runtime);
                    if (runtime.contexts.size() == ProtocolConstants.FRAME_TICKS) {
                        sendTickRequest(shard, runtime);
                    }
                }
            } catch (Exception exception) {
                failShard(shard.shard().shardId(), exception);
            }
        }
    }

    @Override
    public CentralHelloAck onHello(WorkerSession session, WorkerHello hello)
            throws ProtocolException {
        if (!BuildFingerprint.current().equals(hello.buildFingerprint())) {
            throw new ProtocolException("Worker build fingerprint mismatch");
        }
        LOGGER.info("[DistributedSky Central] Worker {} connected with verified mTLS identity",
                hello.workerId());
        return new CentralHelloAck(
                ProtocolConstants.PROTOCOL_VERSION,
                state.worldId(),
                BuildFingerprint.current(),
                ProtocolConstants.FRAME_TICKS,
                ProtocolConstants.HALO_RADIUS,
                Instant.now());
    }

    @Override
    public void onFrame(WorkerSession session, WireFrame frame) {
        server.execute(() -> {
            try {
                switch (frame.type()) {
                    case HEARTBEAT -> handleHeartbeat(session, frame);
                    case LEASE_RENEW -> handleRenew(session, frame);
                    case TICK_RESULT -> handleResult(session, frame);
                    case PLAYER_TRANSFER_ACK ->
                            handlePlayerTransferAck(session, frame);
                    default -> throw new ProtocolException(
                            "Unexpected Worker message: " + frame.type());
                }
            } catch (Exception exception) {
                LOGGER.error("[DistributedSky Central] Worker frame failed: worker={}, type={}",
                        session.workerId(), frame.type(), exception);
                boolean fatal = frame.type() == WireMessageType.TICK_RESULT;
                sendError(session, frame.correlationId(), exception, fatal);
                if (fatal) {
                    state.shards().stream()
                            .filter(shard -> shard.shard().workerId()
                                    .equals(session.workerId()))
                            .map(shard -> shard.shard().shardId())
                            .filter(runtimes::containsKey)
                            .findFirst()
                            .ifPresent(shardId -> failShard(shardId, exception));
                }
            }
        });
    }

    @Override
    public void onDisconnect(WorkerSession session) {
        LOGGER.warn("[DistributedSky Central] Worker {} disconnected; its lease is not reassigned",
                session.workerId());
        server.execute(() -> {
            for (ShardRuntime runtime : runtimes.values()) {
                if (runtime.lease != null
                        && runtime.lease.workerId().equals(session.workerId())) {
                    runtime.connectionLost = true;
                }
            }
        });
    }

    @Override
    public void close() {
        closing = true;
        CentralPlayerInputRouter.clear();
        CentralRemoteMenuMirror.clearAll();
        if (network != null) {
            try {
                network.close();
            } catch (IOException exception) {
                LOGGER.error("[DistributedSky Central] Could not close mTLS server", exception);
            }
        }
        try {
            List<CompletableFuture<JournalHead>> flushes = runtimes.values().stream()
                    .filter(runtime -> runtime.journal != null)
                    .map(runtime -> runtime.journal.forceFlush())
                    .toList();
            CompletableFuture.allOf(flushes.toArray(CompletableFuture[]::new))
                    .get(30L, TimeUnit.SECONDS);
            for (ShardRuntime runtime : runtimes.values()) {
                synchronizeDurableState(runtime);
            }
            persist(state);
        } catch (Exception exception) {
            LOGGER.error("[DistributedSky Central] Could not force durable journal on shutdown",
                    exception);
        } finally {
            journalExecutor.shutdown();
            try {
                if (!journalExecutor.awaitTermination(5L, TimeUnit.SECONDS)) {
                    LOGGER.error("[DistributedSky Central] Journal executor did not terminate");
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void tickPreparing(ShardStateRecord shard, ShardRuntime runtime)
            throws Exception {
        runtime.unloadTicks++;
        if (runtime.unloadTicks > UNLOAD_TIMEOUT_TICKS) {
            throw new ProtocolException("5x5 halo 在 1200 Tick 内未卸载");
        }
        if (anyHaloChunkAccessible(shard.shard())) {
            return;
        }
        runtime.preparing = false;
        RegionStorageBridge.evict(level, shard.shard());
        SnapshotBundle snapshot = ShardSnapshotService.capture(level, paths, shard);
        snapshot = withPlayerBaseline(snapshot, runtime);
        SnapshotRepository.publish(paths, snapshot);
        Map<ComponentKind, ComponentData> owned =
                ShardSnapshotService.ownedData(snapshot);
        LeaseGrant lease = new LeaseGrant(
                UUID.randomUUID(),
                state.worldId(),
                shard.shard().shardId(),
                shard.shard().workerId(),
                shard.fenceEpoch(),
                shard.stateRevision(),
                shard.committedTick(),
                shard.headFrameHash(),
                Instant.now(),
                Instant.now().plusSeconds(ProtocolConstants.LEASE_TTL_SECONDS),
                ProtocolConstants.FRAME_TICKS);
        ShardStateRecord leased = shard.leased(lease, snapshot.manifest());
        initializeJournal(runtime, snapshot, leased);
        persist(state.update(shard.shard().shardId(), ignored -> leased));
        runtime.snapshot = snapshot;
        runtime.current = new EnumMap<>(owned);
        runtime.lease = lease;
        runtime.durableState = leased;
        sendSnapshotAndLease(shard.shard().workerId(), snapshot, lease);
        LOGGER.info("[DistributedSky Central] Shard {} leased to {} at revision {} fence {}",
                shard.shard().shardId(), shard.shard().workerId(),
                shard.stateRevision(), lease.fenceEpoch());
    }

    private void collectTickContext(ShardStateRecord shard, ShardRuntime runtime) {
        long tick = shard.committedTick() + runtime.contexts.size();
        runtime.contexts.addLast(new GlobalTickContext(
                tick,
                level.getGameTime(),
                level.getOverworldClockTime(),
                level.isRaining(),
                level.isThundering(),
                level.getDifficulty().getSerializedName(),
                CanonicalGameRules.hash(level.getGameRules())));
    }

    private void sendTickRequest(ShardStateRecord shard, ShardRuntime runtime)
            throws IOException, ProtocolException {
        List<GlobalTickContext> contexts = List.copyOf(runtime.contexts);
        runtime.contexts.clear();
        TickRange range = new TickRange(
                shard.committedTick(),
                shard.committedTick() + ProtocolConstants.FRAME_TICKS);
        PlayerIdentity playerIdentity = null;
        List<io.github.huoyucat.distributedsky.common.PlayerInput> inputs =
                List.of();
        List<byte[]> inputPayloads = List.of();
        long minSeqExpected = 0L;
        if (runtime.visitPlayer != null) {
            if (runtime.visitPlayer.isRemoved()
                    || runtime.visitPlayer.hasDisconnected()) {
                /*
                 * The vanilla disconnect callback can run after this end-tick
                 * hook.  Treat the connection state itself as an implicit
                 * release request instead of failing the whole shard.  No
                 * frame has been sent yet, so discarding this one collected
                 * context is safe; the durable barrier below will publish the
                 * last acknowledged player/world state before release.
                 */
                runtime.detachRequested = true;
                return;
            }
            playerIdentity = runtime.playerIdentity;
            PlayerInputBuffer.DrainedInputs drained =
                    CentralPlayerInputRouter.drain(runtime.visitPlayer);
            inputs = drained.inputs();
            inputPayloads = drained.payloads();
            minSeqExpected = drained.minSeqExpected();
        }
        TickFrameRequest unsigned = new TickFrameRequest(
                UUID.randomUUID(),
                state.worldId(),
                shard.shard().shardId(),
                shard.shard().workerId(),
                runtime.lease.leaseId(),
                runtime.lease.fenceEpoch(),
                shard.stateRevision(),
                range,
                shard.headFrameHash(),
                runtime.snapshot.manifest().haloHash(),
                contexts,
                playerIdentity,
                inputs,
                minSeqExpected,
                "0".repeat(64));
        TickFrameRequest request = unsigned.withComputedHash();
        runtime.inFlight = request;
        requireSession(shard.shard().workerId()).send(new WireFrame(
                WireMessageType.TICK_REQUEST,
                request.requestId(),
                JsonCodec.toJsonBytes(request),
                inputPayloads));
    }

    private void tickPlayerTransfer(
            ShardStateRecord shard, ShardRuntime runtime)
            throws Exception {
        PendingPlayerTransfer transfer = runtime.pendingPlayerTransfer;
        if (transfer == null) {
            return;
        }
        if (transfer.phase == TransferPhase.MIRROR_PREPARING) {
            LOGGER.warn("[DistributedSky Central] transfer {} MIRROR_PREPARING at shard {}; anyHaloChunkAccessible={}",
                    transfer.transferId, shard.shard().shardId(),
                    anyHaloChunkAccessible(shard.shard()));
        }
        if (transfer.loginDisconnected) {
            if (transfer.phase == TransferPhase.WAITING_DRAIN) {
                runtime.pendingPlayerTransfer = null;
                transfer.loginGate.complete(null);
                return;
            }
            if (transfer.phase == TransferPhase.PREPARING) {
                sendPlayerTransferRequest(
                        shard,
                        runtime,
                        transfer,
                        PlayerTransferRequest.Phase.ABORT);
                transfer.phase = TransferPhase.ABORTING;
                return;
            }
            if (transfer.phase == TransferPhase.ABORTING) {
                return;
            }
        }
        if (transfer.operation == TransferOperation.ACQUIRE
                && transfer.player != null
                && (transfer.player.hasDisconnected()
                || transfer.player.isRemoved())) {
            if (transfer.phase != TransferPhase.WAITING_DRAIN) {
                sendPlayerTransferRequest(
                        shard,
                        runtime,
                        transfer,
                        PlayerTransferRequest.Phase.ABORT);
            }
            runtime.pendingPlayerTransfer = null;
            return;
        }
        if (Instant.now().isAfter(transfer.deadline)) {
            if (transfer.operation == TransferOperation.RELEASE
                    || transfer.phase
                    == TransferPhase.MIRROR_PREPARING
                    || transfer.phase
                    == TransferPhase.VIEWER_LOADING) {
                throw new ProtocolException(
                        "Committed player transfer did not finish before deadline");
            }
            if (transfer.phase != TransferPhase.WAITING_DRAIN) {
                sendPlayerTransferRequest(
                        shard,
                        runtime,
                        transfer,
                        PlayerTransferRequest.Phase.ABORT);
            }
            rejectPlayerTransfer(
                    transfer, "进入空岛超时，所有权未改变。");
            runtime.pendingPlayerTransfer = null;
            return;
        }
        if (transfer.phase == TransferPhase.WAITING_DRAIN
                && runtime.inFlight == null) {
            sendPlayerTransferRequest(
                    shard,
                    runtime,
                    transfer,
                    PlayerTransferRequest.Phase.PREPARE_ACQUIRE);
            transfer.phase = TransferPhase.PREPARING;
            return;
        }
    }

    private void sendPlayerTransferRequest(
            ShardStateRecord shard,
            ShardRuntime runtime,
            PendingPlayerTransfer transfer,
            PlayerTransferRequest.Phase phase)
            throws IOException, ProtocolException {
        List<byte[]> payloads = List.of();
        String stateHash = ProtocolConstants.ABSENT_HASH;
        String payloadHash = ProtocolConstants.ABSENT_HASH;
        long payloadLength = 0L;
        int payloadIndex = -1;
        long lastAppliedSeq = transfer.initialLastAppliedSeq;
        if (phase == PlayerTransferRequest.Phase.PREPARE_ACQUIRE
                && transfer.initialPayload != null) {
            byte[] payload = transfer.initialPayload.clone();
            payloads = List.of(payload);
            stateHash = transfer.initialStateHash;
            payloadHash = transfer.initialPayloadHash;
            payloadLength = payload.length;
            payloadIndex = 0;
        }
        PlayerTransferRequest request = new PlayerTransferRequest(
                transfer.transferId,
                state.worldId(),
                shard.shard().shardId(),
                shard.shard().workerId(),
                phase,
                transfer.identity,
                lastAppliedSeq,
                stateHash,
                payloadHash,
                payloadLength,
                payloadIndex,
                transfer.deadline,
                ProtocolConstants.ABSENT_HASH).withComputedHash();
        requireSession(shard.shard().workerId()).send(new WireFrame(
                WireMessageType.PLAYER_TRANSFER_REQUEST,
                transfer.transferId,
                JsonCodec.toJsonBytes(request),
                payloads));
    }

    private void beginPlayerRelease(
            ShardStateRecord shard,
            ShardRuntime runtime)
            throws IOException, ProtocolException {
        if (runtime.visitPlayer == null
                || runtime.playerIdentity == null
                || runtime.playerPayload == null) {
            throw new ProtocolException(
                    "Cannot release an incomplete visit-player state");
        }
        PendingPlayerTransfer transfer =
                PendingPlayerTransfer.releasing(
                        UUID.randomUUID(),
                        runtime.visitPlayer,
                        runtime.playerIdentity,
                        Instant.now().plusSeconds(ProtocolConstants.PLAYER_TRANSFER_DEADLINE_SECONDS),
                        runtime.playerLastAppliedSeq,
                        runtime.playerStateHash,
                        runtime.playerPayloadHash,
                        runtime.playerPayload);
        runtime.detachRequested = false;
        runtime.pendingPlayerTransfer = transfer;
        sendPlayerTransferRequest(
                shard,
                runtime,
                transfer,
                PlayerTransferRequest.Phase.PREPARE_RELEASE);
    }

    private void handlePlayerTransferAck(
            WorkerSession session, WireFrame frame) throws Exception {
        PlayerTransferAck ack = JsonCodec.fromJsonStrict(
                frame.metadata(),
                PlayerTransferAck.class,
                TRANSFER_ACK_FIELDS);
        if (!ProtocolHashes.playerTransferAckHash(ack).equals(ack.ackHash())
                || !frame.correlationId().equals(ack.transferId())) {
            throw new ProtocolException(
                    "Player transfer ACK hash/correlation mismatch");
        }
        Map.Entry<String, ShardRuntime> entry = runtimes.entrySet().stream()
                .filter(candidate ->
                        candidate.getValue().pendingPlayerTransfer != null
                                && candidate.getValue()
                                .pendingPlayerTransfer.transferId
                                .equals(ack.transferId()))
                .findFirst()
                .orElseThrow(() -> new ProtocolException(
                        "No matching pending player transfer"));
        ShardStateRecord shard = state.requireShard(entry.getKey());
        ShardRuntime runtime = entry.getValue();
        PendingPlayerTransfer transfer = runtime.pendingPlayerTransfer;
        if (!session.workerId().equals(shard.shard().workerId())
                || !ack.playerId().equals(transfer.identity.playerId())
                || ack.ownershipEpoch()
                != transfer.identity.ownershipEpoch()
                || ack.lastAppliedSeq()
                != transfer.initialLastAppliedSeq) {
            throw new ProtocolException(
                    "Player transfer ACK identity mismatch");
        }
        validateTransferAckPayload(ack, frame.payloads());
        if (transfer.phase == TransferPhase.ABORTING) {
            if (ack.phase() == PlayerTransferRequest.Phase.PREPARE_ACQUIRE) {
                // PREPARE_ACK was already in flight when Central sent ABORT.
                return;
            }
            if (ack.phase() == PlayerTransferRequest.Phase.ABORT
                    && ack.accepted()) {
                runtime.pendingPlayerTransfer = null;
                if (transfer.loginGate != null) {
                    transfer.loginGate.complete(null);
                }
                return;
            }
            throw new ProtocolException(
                    "Cancelled login transfer returned an invalid ACK");
        }
        if (!ack.accepted()) {
            rejectPlayerTransfer(
                    transfer,
                    "Worker 拒绝进入空岛：" + ack.message());
            PendingIslandSwitch islandSwitch =
                    islandSwitches.remove(
                            transfer.identity.playerId());
            if (islandSwitch != null
                    && islandSwitch.targetShardId.equals(
                    shard.shard().shardId())) {
                islandSwitch.player.connection.disconnect(
                        Component.literal(
                                "切岛失败；源岛状态已安全持久化，请重新登录。"));
            } else if (islandSwitch != null
                    && islandSwitch.sourceShardId.equals(
                    shard.shard().shardId())) {
                CentralPlayerInputRouter.activate(
                        islandSwitch.player,
                        islandSwitch.sourceShardId,
                        runtime.playerIdentity,
                        Math.addExact(
                                runtime.playerLastAppliedSeq, 1L));
                islandSwitch.player.sendSystemMessage(
                        Component.literal(
                                "源 Worker 拒绝释放，已留在原空岛。"));
            } else if (transfer.operation
                    == TransferOperation.RELEASE
                    && transfer.player != null
                    && (transfer.player.hasDisconnected()
                    || transfer.player.isRemoved())) {
                runtime.pendingPlayerTransfer = null;
                failShard(
                        shard.shard().shardId(),
                        new ProtocolException(
                                "Disconnected player could not be released"));
                return;
            }
            runtime.pendingPlayerTransfer = null;
            return;
        }
        if (transfer.phase == TransferPhase.PREPARING
                && ack.phase()
                == PlayerTransferRequest.Phase.PREPARE_ACQUIRE) {
            if (frame.payloads().size() != 1) {
                throw new ProtocolException(
                        "Prepared acquire omitted canonical player state");
            }
            byte[] payload = frame.payloads().getFirst();
            transfer.preparedState = CentralPlayerStateMirror.decode(
                    server,
                    transfer.identity.playerId(),
                    payload,
                    ack.playerStateHash());
            transfer.preparedPayload = payload.clone();
            transfer.preparedStateHash = ack.playerStateHash();
            transfer.preparedPayloadHash = ack.playerPayloadHash();
            transfer.lastAppliedSeq = ack.lastAppliedSeq();
            transfer.phase = TransferPhase.COMMITTING;
            sendPlayerTransferRequest(
                    shard,
                    runtime,
                    transfer,
                    PlayerTransferRequest.Phase.COMMIT);
            return;
        }
        if (transfer.operation == TransferOperation.RELEASE
                && transfer.phase == TransferPhase.PREPARING
                && ack.phase()
                == PlayerTransferRequest.Phase.PREPARE_RELEASE) {
            capturePreparedPlayerState(transfer, ack, frame.payloads());
            transfer.phase = TransferPhase.COMMITTING;
            sendPlayerTransferRequest(
                    shard,
                    runtime,
                    transfer,
                    PlayerTransferRequest.Phase.COMMIT);
            return;
        }
        if (transfer.phase == TransferPhase.COMMITTING
                && transfer.operation == TransferOperation.ACQUIRE
                && ack.phase() == PlayerTransferRequest.Phase.COMMIT) {
            if (!frame.payloads().isEmpty()
                    || transfer.preparedState == null
                    || transfer.preparedPayload == null) {
                throw new ProtocolException(
                        "Committed acquire ACK is inconsistent");
            }
            runtime.playerIdentity = transfer.identity;
            runtime.playerId = transfer.identity.playerId();
            runtime.playerOwnershipEpoch =
                    transfer.identity.ownershipEpoch();
            runtime.playerLastAppliedSeq = transfer.lastAppliedSeq;
            runtime.playerStateHash = transfer.preparedStateHash;
            runtime.playerPayloadHash = transfer.preparedPayloadHash;
            runtime.playerPayload = transfer.preparedPayload.clone();
            runtime.playerMirror = transfer.preparedState;
            transfer.phase = TransferPhase.VIEWER_LOADING;
            beginViewerLoad(shard, runtime, transfer);
            return;
        }
        if (transfer.phase == TransferPhase.COMMITTING
                && transfer.operation == TransferOperation.RELEASE
                && ack.phase() == PlayerTransferRequest.Phase.COMMIT) {
            capturePreparedPlayerState(
                    transfer, ack, frame.payloads());
            finishPlayerRelease(
                    shard, runtime, transfer);
            return;
        }
        throw new ProtocolException(
                "Player transfer ACK phase is out of order");
    }

    private void beginViewerLoad(
            ShardStateRecord shard,
            ShardRuntime runtime,
            PendingPlayerTransfer transfer) throws Exception {
        LOGGER.warn("[DistributedSky Central] beginViewerLoad entry shard={}", shard.shard().shardId());
        ChunkPos owned = new ChunkPos(
                shard.shard().ownedChunk().x(),
                shard.shard().ownedChunk().z());
        FreezeGuard.withViewerLoad(() -> {
            level.getChunkSource().removeTicketWithRadius(
                    TicketType.PLAYER_LOADING,
                    owned,
                    shard.shard().haloRadius());
            return null;
        });
        transfer.phase = TransferPhase.MIRROR_PREPARING;
        loadPreparedMirror(shard, runtime, transfer);
    }

    /**
     * The Journal is authoritative while a shard is leased, so the MCA can be
     * older than runtime.current. Materialize exactly that committed head only
     * at an ownership boundary, before the vanilla client is allowed to load
     * the viewer chunk. No frame can be issued while this transfer is pending.
     */
    private void loadPreparedMirror(
            ShardStateRecord shard,
            ShardRuntime runtime,
            PendingPlayerTransfer transfer) throws Exception {
        LOGGER.warn("[DistributedSky Central] loadPreparedMirror entry shard={} phase={}", shard.shard().shardId(), transfer.phase);
        RegionStorageBridge.evict(level, shard.shard());
        materializeOwned(shard.shard(), runtime.current);
        ChunkPos owned = new ChunkPos(
                shard.shard().ownedChunk().x(),
                shard.shard().ownedChunk().z());
        transfer.phase = TransferPhase.VIEWER_LOADING;
        CompletableFuture<?> loaded = FreezeGuard.withViewerLoad(
                () -> level.getChunkSource()
                        .addTicketAndLoadWithRadius(
                                TicketType.PLAYER_LOADING,
                                owned,
                                shard.shard().haloRadius()));
        loaded.whenComplete((ignored, failure) ->
                server.execute(() -> {
                    LOGGER.warn("[DistributedSky Central] loadPreparedMirror completed shard={} failure={}", shard.shard().shardId(), failure == null ? "null" : failure.getClass().getSimpleName());
                    if (closing
                            || runtimes.get(
                            shard.shard().shardId()) != runtime
                            || runtime.pendingPlayerTransfer
                            != transfer) {
                        return;
                    }
                    if (failure != null) {
                        rejectPlayerTransfer(
                                transfer,
                                "只读空岛镜像加载失败。");
                        failShard(
                                shard.shard().shardId(),
                                new ProtocolException(
                                        "Viewer mirror load failed",
                                        failure));
                        return;
                    }
                    try {
                        finishPlayerAcquire(
                                shard, runtime, transfer);
                    } catch (Exception exception) {
                        rejectPlayerTransfer(
                                transfer,
                                "无法完成空岛玩家镜像。");
                        failShard(
                                shard.shard().shardId(),
                                exception);
                    }
                }));
    }

    private void finishPlayerAcquire(
            ShardStateRecord shard,
            ShardRuntime runtime,
            PendingPlayerTransfer transfer) throws Exception {
        if (transfer.player != null) {
            CentralPlayerInputRouter.activate(
                    transfer.player,
                    shard.shard().shardId(),
                    transfer.identity,
                    Math.addExact(
                            transfer.lastAppliedSeq, 1L));
            runtime.visitPlayer = transfer.player;
            FreezeGuard.withAtomicTeleport(() -> {
                CentralPlayerStateMirror.applyInitial(
                        transfer.player,
                        transfer.preparedState);
                return null;
            });
            transfer.player.sendSystemMessage(Component.literal(
                    "已由 Worker 接管空岛计算。"));
        } else {
            if (transfer.loginDisconnected) {
                runtime.pendingPlayerTransfer = null;
                AwaitingLogin abandoned = new AwaitingLogin(
                        transfer.identity,
                        transfer.lastAppliedSeq,
                        transfer.loginListener,
                        Instant.now());
                beginAbandonedLoginRelease(
                        shard,
                        runtime,
                        abandoned,
                        "client disconnected during Worker acquire");
                return;
            }
            runtime.awaitingLogin = new AwaitingLogin(
                    transfer.identity,
                    transfer.lastAppliedSeq,
                    transfer.loginListener,
                    Instant.now().plusSeconds(15L));
            transfer.loginGate.complete(null);
        }
        runtime.pendingPlayerTransfer = null;
        PendingIslandSwitch islandSwitch =
                islandSwitches.get(transfer.identity.playerId());
        if (islandSwitch != null
                && islandSwitch.targetShardId.equals(
                shard.shard().shardId())) {
            PlayerTransferStore.markCommitted(
                    paths.playerTransfersDirectory(),
                    transfer.identity.playerId(),
                    islandSwitch.transferId,
                    shard.shard().shardId(),
                    transfer.identity.ownershipEpoch(),
                    transfer.lastAppliedSeq,
                    transfer.preparedStateHash,
                    transfer.preparedPayload,
                    Instant.now());
            islandSwitches.remove(transfer.identity.playerId());
        }
    }

    private void beginAbandonedLoginRelease(
            ShardStateRecord shard,
            ShardRuntime runtime,
            AwaitingLogin awaiting,
            String reason) throws IOException, ProtocolException {
        if (runtime.playerIdentity == null
                || runtime.playerPayload == null
                || !runtime.playerIdentity.equals(awaiting.identity)) {
            throw new ProtocolException(
                    "Committed login ownership state is incomplete");
        }
        PendingPlayerTransfer release = PendingPlayerTransfer.releasing(
                UUID.randomUUID(),
                null,
                runtime.playerIdentity,
                Instant.now().plusSeconds(
                        ProtocolConstants.PLAYER_TRANSFER_DEADLINE_SECONDS),
                runtime.playerLastAppliedSeq,
                runtime.playerStateHash,
                runtime.playerPayloadHash,
                runtime.playerPayload);
        runtime.awaitingLogin = null;
        runtime.pendingPlayerTransfer = release;
        sendPlayerTransferRequest(
                shard,
                runtime,
                release,
                PlayerTransferRequest.Phase.PREPARE_RELEASE);
        LOGGER.info(
                "[DistributedSky Central] Releasing abandoned login {} from {}: {}",
                awaiting.identity.playerId(),
                shard.shard().shardId(),
                reason);
    }

    private void finishPlayerRelease(
            ShardStateRecord shard,
            ShardRuntime runtime,
            PendingPlayerTransfer transfer)
            throws Exception {
        removeViewerAndHaloTickets(shard.shard());
        runtime.playerId = transfer.identity.playerId();
        runtime.playerOwnershipEpoch =
                transfer.identity.ownershipEpoch();
        runtime.playerLastAppliedSeq = transfer.lastAppliedSeq;
        runtime.playerStateHash = transfer.preparedStateHash;
        runtime.playerPayloadHash =
                transfer.preparedPayloadHash;
        runtime.playerPayload =
                transfer.preparedPayload.clone();
        runtime.playerMirror = transfer.preparedState;
        recoveredPlayerStates.put(
                shard.shard().shardId(),
                new JournalReplay.RecoveredPlayerState(
                        runtime.playerId,
                        runtime.playerOwnershipEpoch,
                        runtime.playerLastAppliedSeq,
                        runtime.playerStateHash,
                        runtime.playerPayloadHash,
                        runtime.playerPayload));
        runtime.visitPlayer = null;
        runtime.playerIdentity = null;
        runtime.pendingPlayerTransfer = null;
        if (transfer.player != null) {
            CentralRemoteMenuMirror.clear(transfer.player);
        }
        LOGGER.info(
                "[DistributedSky Central] Released player {} from shard {} "
                        + "at ownership epoch {}",
                transfer.identity.playerId(),
                shard.shard().shardId(),
                transfer.identity.ownershipEpoch());
        PendingIslandSwitch islandSwitch =
                islandSwitches.get(transfer.identity.playerId());
        if (islandSwitch != null
                && islandSwitch.sourceShardId.equals(
                shard.shard().shardId())) {
            PlayerTransferStore.markSourceReleased(
                    paths.playerTransfersDirectory(),
                    transfer.identity.playerId(),
                    islandSwitch.transferId,
                    shard.shard().shardId(),
                    transfer.identity.ownershipEpoch(),
                    transfer.lastAppliedSeq,
                    transfer.preparedStateHash,
                    transfer.preparedPayload,
                    Instant.now());
            startSwitchTargetAcquire(islandSwitch);
        }
    }

    private void startSwitchTargetAcquire(
            PendingIslandSwitch islandSwitch)
            throws ProtocolException {
        if (Instant.now().isAfter(islandSwitch.deadline)) {
            islandSwitches.remove(
                    islandSwitch.targetIdentity.playerId());
            islandSwitch.player.connection.disconnect(
                    Component.literal(
                            "切岛超时；源岛状态已安全持久化，请重新登录。"));
            return;
        }
        ShardRuntime sourceRuntime =
                runtimes.get(islandSwitch.sourceShardId);
        ShardRuntime targetRuntime =
                runtimes.get(islandSwitch.targetShardId);
        ShardStateRecord target =
                state.requireShard(islandSwitch.targetShardId);
        if (sourceRuntime == null
                || sourceRuntime.playerPayload == null
                || targetRuntime == null
                || target.state() != ShardLifecycleState.LEASED
                || targetRuntime.visitPlayer != null
                || targetRuntime.pendingPlayerTransfer != null
                || targetRuntime.awaitingLogin != null) {
            islandSwitches.remove(
                    islandSwitch.targetIdentity.playerId());
            islandSwitch.player.connection.disconnect(
                    Component.literal(
                            "目标岛在切换期间变为不可用；"
                                    + "源岛状态已安全持久化，请重新登录。"));
            return;
        }
        BlockCoordinate marker = target.shard().markerPos();
        PlayerStateCodec.EncodedPlayerState relocated =
                PlayerStateCodec.relocate(
                        islandSwitch.targetIdentity.playerId(),
                        sourceRuntime.playerPayload,
                        sourceRuntime.playerStateHash,
                        marker.x() + 0.5D,
                        marker.y() + 1.0D,
                        marker.z() + 0.5D,
                        islandSwitch.player.getYRot(),
                        islandSwitch.player.getXRot());
        targetRuntime.pendingPlayerTransfer =
                PendingPlayerTransfer.waiting(
                        UUID.randomUUID(),
                        islandSwitch.player,
                        islandSwitch.targetIdentity,
                        islandSwitch.deadline,
                        sourceRuntime.playerLastAppliedSeq,
                        relocated.stateHash(),
                        relocated.payloadHash(),
                        relocated.payload());
    }

    private void capturePreparedPlayerState(
            PendingPlayerTransfer transfer,
            PlayerTransferAck ack,
            List<byte[]> payloads) throws ProtocolException {
        if (payloads.size() != 1) {
            throw new ProtocolException(
                    "Player release omitted canonical state");
        }
        byte[] payload = payloads.getFirst();
        transfer.preparedState = CentralPlayerStateMirror.decode(
                server,
                transfer.identity.playerId(),
                payload,
                ack.playerStateHash());
        transfer.preparedPayload = payload.clone();
        transfer.preparedStateHash = ack.playerStateHash();
        transfer.preparedPayloadHash = ack.playerPayloadHash();
        transfer.lastAppliedSeq = ack.lastAppliedSeq();
    }

    private static void rejectPlayerTransfer(
            PendingPlayerTransfer transfer, String message) {
        if (transfer.player != null) {
            transfer.player.sendSystemMessage(
                    Component.literal(message));
        }
        if (transfer.loginListener != null) {
            transfer.loginListener.disconnect(
                    Component.literal(message));
            transfer.loginGate.complete(null);
        }
    }

    private static void validateTransferAckPayload(
            PlayerTransferAck ack,
            List<byte[]> payloads) throws ProtocolException {
        if (ack.playerPayloadIndex() < 0) {
            if (!payloads.isEmpty()) {
                throw new ProtocolException(
                        "Transfer ACK smuggled unreferenced payloads");
            }
            return;
        }
        if (ack.playerPayloadIndex() != 0
                || payloads.size() != 1
                || payloads.getFirst().length
                != ack.playerPayloadLength()
                || !SnapshotHash.sha256(payloads.getFirst()).equals(
                ack.playerPayloadHash())) {
            throw new ProtocolException(
                    "Transfer ACK payload length/hash mismatch");
        }
    }

    private long nextOwnershipEpoch(UUID playerId)
            throws ProtocolException {
        long maximum = 0L;
        for (ShardRuntime runtime : runtimes.values()) {
            if (playerId.equals(runtime.playerId)) {
                maximum = Math.max(
                        maximum, runtime.playerOwnershipEpoch);
            }
            if (runtime.pendingPlayerTransfer != null
                    && playerId.equals(runtime.pendingPlayerTransfer
                    .identity.playerId())) {
                maximum = Math.max(
                        maximum,
                        runtime.pendingPlayerTransfer.identity
                                .ownershipEpoch() - 1L);
            }
        }
        for (JournalReplay.RecoveredPlayerState recovered
                : recoveredPlayerStates.values()) {
            if (playerId.equals(recovered.playerId())) {
                maximum = Math.max(
                        maximum, recovered.ownershipEpoch());
            }
        }
        try {
            return Math.addExact(maximum, 1L);
        } catch (ArithmeticException exception) {
            throw new ProtocolException(
                    "Player ownership epoch exhausted", exception);
        }
    }

    private PlayerBaseline latestPlayerBaseline(UUID playerId) {
        PlayerBaseline latest = null;
        for (Map.Entry<String, ShardRuntime> entry
                : runtimes.entrySet()) {
            ShardRuntime runtime = entry.getValue();
            if (!playerId.equals(runtime.playerId)
                    || runtime.playerPayload == null) {
                continue;
            }
            PlayerBaseline candidate = new PlayerBaseline(
                    entry.getKey(),
                    runtime.playerOwnershipEpoch,
                    runtime.playerLastAppliedSeq,
                    runtime.playerStateHash,
                    runtime.playerPayloadHash,
                    runtime.playerPayload);
            if (latest == null
                    || candidate.isNewerThan(latest)) {
                latest = candidate;
            }
        }
        for (Map.Entry<String, JournalReplay.RecoveredPlayerState>
                entry : recoveredPlayerStates.entrySet()) {
            JournalReplay.RecoveredPlayerState recovered =
                    entry.getValue();
            if (!playerId.equals(recovered.playerId())) {
                continue;
            }
            PlayerBaseline candidate = new PlayerBaseline(
                    entry.getKey(),
                    recovered.ownershipEpoch(),
                    recovered.lastAppliedSeq(),
                    recovered.stateHash(),
                    recovered.payloadHash(),
                    recovered.payload());
            if (latest == null
                    || candidate.isNewerThan(latest)) {
                latest = candidate;
            }
        }
        return latest;
    }

    private void handleHeartbeat(WorkerSession session, WireFrame frame)
            throws ProtocolException {
        requireNoPayloads(frame);
        WorkerHeartbeat heartbeat = JsonCodec.fromJsonStrict(
                frame.metadata(), WorkerHeartbeat.class, HEARTBEAT_FIELDS);
        if (!session.workerId().equals(heartbeat.workerId())) {
            throw new ProtocolException("Heartbeat workerId differs from certificate");
        }
        session.heartbeat(heartbeat.sentAt());
    }

    private void handleRenew(WorkerSession session, WireFrame frame)
            throws Exception {
        requireNoPayloads(frame);
        LeaseRenewRequest renew = JsonCodec.fromJsonStrict(
                frame.metadata(), LeaseRenewRequest.class, RENEW_FIELDS);
        if (!session.workerId().equals(renew.workerId())) {
            throw new ProtocolException("Lease renewal workerId differs from certificate");
        }
        ShardStateRecord shard = state.requireShard(renew.shardId());
        ShardRuntime runtime = runtimes.get(renew.shardId());
        if (runtime == null || runtime.lease == null
                || !runtime.lease.leaseId().equals(renew.leaseId())
                || runtime.lease.fenceEpoch() != renew.fenceEpoch()
                || renew.acknowledgedRevision() > shard.stateRevision()
                || renew.acknowledgedTick() > shard.committedTick()) {
            throw new ProtocolException("Stale or mismatched lease renewal");
        }
        runtime.lease = runtime.lease.renewed(Instant.now());
        session.send(new WireFrame(
                WireMessageType.LEASE_GRANT,
                frame.correlationId(),
                JsonCodec.toJsonBytes(runtime.lease),
                List.of()));
    }

    private void handleResult(WorkerSession session, WireFrame frame)
            throws Exception {
        TickFrameResult result = JsonCodec.fromJsonStrict(
                frame.metadata(), TickFrameResult.class, RESULT_FIELDS);
        if (!session.workerId().equals(result.workerId())) {
            throw new ProtocolException("Tick result workerId differs from certificate");
        }
        FrameAck replay = committedFrames.get(result.frameId());
        if (replay != null) {
            session.send(new WireFrame(
                    WireMessageType.FRAME_ACK,
                    frame.correlationId(),
                    JsonCodec.toJsonBytes(replay),
                    List.of()));
            return;
        }
        ShardStateRecord shard = state.requireShard(result.shardId());
        ShardRuntime runtime = runtimes.get(result.shardId());
        if (runtime == null || runtime.inFlight == null
                || !runtime.inFlight.requestId().equals(result.requestId())) {
            throw new ProtocolException("No matching in-flight TickFrame");
        }
        Map<io.github.huoyucat.distributedsky.common.ComponentKey, String> hashes =
                new HashMap<>();
        for (ComponentData component : runtime.current.values()) {
            hashes.put(component.key(), component.stateHash());
        }
        FrameValidator.validate(
                shard, runtime.lease, runtime.inFlight, result,
                frame.payloads(), hashes, Instant.now());

        Map<ComponentKind, ComponentData> after = FrameDeltaApplier.apply(
                result, runtime.current, frame.payloads());
        CentralEntityMirror.DecodedEntities entityMirror = null;
        ComponentData beforeEntities =
                runtime.current.get(ComponentKind.ENTITY);
        ComponentData afterEntities =
                after.get(ComponentKind.ENTITY);
        if (runtime.visitPlayer != null
                && beforeEntities != null
                && afterEntities != null
                && !beforeEntities.stateHash().equals(
                afterEntities.stateHash())) {
            entityMirror = CentralEntityMirror.decode(
                    shard.shard(), afterEntities);
        }
        PlayerCommit playerCommit = validatePlayerResult(
                shard.shard(),
                runtime,
                runtime.inFlight,
                result,
                frame.payloads());
        if (runtime.visitPlayer != null) {
            CentralClientEffectSender.validate(
                    runtime.visitPlayer,
                    shard.shard(),
                    result.clientEffects(),
                    frame.payloads());
        }
        ShardStateRecord committed = shard.committed(result);
        runtime.journal.append(result, frame.payloads());
        runtime.current = new EnumMap<>(after);
        runtime.durableStates.addLast(committed);
        persist(state.update(result.shardId(), ignored -> committed));
        if (entityMirror != null) {
            try {
                CentralEntityMirror.apply(
                        level, shard.shard(), entityMirror);
            } catch (Exception exception) {
                LOGGER.error(
                        "Validated entity mirror failed after frame commit; "
                                + "disconnecting visit player",
                        exception);
                runtime.detachRequested = true;
                runtime.visitPlayer.connection.disconnect(
                        Component.literal(
                                "远程实体镜像同步失败。"));
            }
        }
        if (playerCommit != null) {
            runtime.playerId = playerCommit.playerId();
            runtime.playerOwnershipEpoch = playerCommit.ownershipEpoch();
            runtime.playerLastAppliedSeq = playerCommit.lastAppliedSeq();
            runtime.playerStateHash = playerCommit.stateHash();
            runtime.playerPayloadHash = playerCommit.payloadHash();
            runtime.playerPayload = playerCommit.payload();
            runtime.playerMirror = playerCommit.mirror();
            if (runtime.visitPlayer != null && playerCommit.changed()) {
                try {
                    CentralPlayerStateMirror.apply(
                            runtime.visitPlayer, playerCommit.mirror());
                } catch (RuntimeException exception) {
                    LOGGER.error(
                            "Validated player mirror failed after frame commit; "
                                    + "disconnecting visit player",
                            exception);
                    runtime.visitPlayer.connection.disconnect(Component.literal(
                            "远程玩家状态同步失败。"));
                }
            }
        }
        if (runtime.visitPlayer != null) {
            try {
                CentralClientEffectSender.send(
                        runtime.visitPlayer,
                        result.clientEffects(),
                        frame.payloads());
            } catch (ProtocolException exception) {
                LOGGER.error(
                        "Validated client effect failed after frame commit; "
                                + "disconnecting visit player",
                        exception);
                runtime.visitPlayer.connection.disconnect(Component.literal(
                        "远程客户端效果同步失败。"));
            }
        }
        runtime.inFlight = null;
        synchronizeDurableState(runtime);

        FrameAck ack = new FrameAck(
                result.frameId(),
                result.requestId(),
                result.leaseId(),
                committed.stateRevision(),
                committed.committedTick(),
                committed.headFrameHash(),
                Instant.now(),
                runtime.journal.durableHead().durableRevision(),
                result.playerStateDelta() == null
                        ? List.of()
                        : result.playerStateDelta().appliedSeqList(),
                result.playerStateDelta() == null
                        ? null
                        : result.playerStateDelta().afterPlayerHash());
        committedFrames.put(result.frameId(), ack);
        session.send(new WireFrame(
                WireMessageType.FRAME_ACK,
                frame.correlationId(),
                JsonCodec.toJsonBytes(ack),
                List.of()));

        if (runtime.draining) {
            beginDurableBarrier(
                    result.shardId(), runtime,
                    () -> finishPause(result.shardId(), runtime));
        } else if (runtime.compactionRequested
                || committed.framesSinceSnapshot()
                >= ProtocolConstants.SNAPSHOT_FRAME_INTERVAL
                || committed.deltaBytesSinceSnapshot()
                >= ProtocolConstants.SNAPSHOT_DELTA_BYTES) {
            runtime.compactionRequested = true;
            beginDurableBarrier(
                    result.shardId(), runtime,
                    () -> compact(result.shardId(), runtime));
        }
    }

    private void compact(String shardId, ShardRuntime runtime) throws Exception {
        synchronizeDurableState(runtime);
        ShardStateRecord shard = state.requireShard(shardId);
        ShardStateRecord fenced = shard.frozenAndFenced();
        runtime.durableState = fenced;
        persist(state.update(shardId, ignored -> fenced));
        RegionStorageBridge.evict(level, shard.shard());
        materializeOwned(shard.shard(), runtime.current);
        SnapshotBundle snapshot = ShardSnapshotService.capture(level, paths, fenced);
        snapshot = withPlayerBaseline(snapshot, runtime);
        SnapshotRepository.publish(paths, snapshot);
        ShardStateRecord snapshotted = fenced.snapshotted(snapshot.manifest());
        LeaseGrant lease = new LeaseGrant(
                UUID.randomUUID(), state.worldId(), shardId, shard.shard().workerId(),
                snapshotted.fenceEpoch(), snapshotted.stateRevision(),
                snapshotted.committedTick(), snapshotted.headFrameHash(),
                Instant.now(),
                Instant.now().plusSeconds(ProtocolConstants.LEASE_TTL_SECONDS),
                ProtocolConstants.FRAME_TICKS);
        ShardStateRecord leased = snapshotted.leased(lease, snapshot.manifest());
        initializeJournal(runtime, snapshot, leased);
        runtime.durableState = leased;
        persist(state.update(shardId, ignored -> leased));
        try {
            DeltaJournalRetention.retainCurrent(
                    paths.shardDirectory(shardId)
                            .resolve("delta-journal"),
                    snapshot.manifest().snapshotId());
        } catch (IOException cleanupFailure) {
            // The new Snapshot and registry head are already durable. Leaving
            // retired journals consumes disk but is safer than failing a live
            // Shard after the atomic baseline switch has committed.
            LOGGER.warn(
                    "[DistributedSky Central] Could not remove retired "
                            + "Delta journals for {}",
                    shardId, cleanupFailure);
        }
        runtime.snapshot = snapshot;
        runtime.current = new EnumMap<>(ShardSnapshotService.ownedData(snapshot));
        runtime.lease = lease;
        runtime.durableStates.clear();
        runtime.compactionRequested = false;
        sendSnapshotAndLease(shard.shard().workerId(), snapshot, lease);
    }

    private static PlayerCommit validatePlayerResult(
            ShardDefinition shard,
            ShardRuntime runtime,
            TickFrameRequest request,
            TickFrameResult result,
            List<byte[]> payloads) throws ProtocolException {
        if (request.playerIdentity() == null) {
            return null;
        }
        if (runtime.visitPlayer == null) {
            throw new ProtocolException(
                    "Visit player disappeared while a frame was in flight");
        }
        PlayerStateDelta delta = result.playerStateDelta();
        if (delta == null) {
            throw new ProtocolException("Worker omitted visit player state");
        }
        if (runtime.playerStateHash != null
                && !runtime.playerStateHash.equals(delta.beforePlayerHash())) {
            throw new ProtocolException("Player before-state hash chain is broken");
        }
        if (runtime.playerPayloadHash != null
                && !runtime.playerPayloadHash.equals(
                delta.beforePlayerPayloadHash())) {
            throw new ProtocolException(
                    "Player before-payload hash chain is broken");
        }

        Set<Long> expected = new java.util.LinkedHashSet<>();
        request.inputs().forEach(input -> expected.add(input.seq()));
        Set<Long> reported = new java.util.LinkedHashSet<>();
        for (long seq : delta.appliedSeqs()) {
            if (!reported.add(seq)) {
                throw new ProtocolException(
                        "Worker duplicated an applied input sequence");
            }
        }
        for (long seq : delta.rejectedSeqs()) {
            if (!reported.add(seq)) {
                throw new ProtocolException(
                        "Worker duplicated an applied/rejected input sequence");
            }
        }
        if (!reported.equals(expected)) {
            throw new ProtocolException(
                    "Worker did not account for every requested PlayerInput");
        }
        long expectedLast = request.inputs().isEmpty()
                ? request.minSeqExpected() - 1L
                : request.inputs().getLast().seq();
        if (delta.lastAppliedSeq() != expectedLast) {
            throw new ProtocolException("Worker PlayerInput head is not contiguous");
        }

        byte[] nextPayload = runtime.playerPayload;
        PlayerStateCodec.DecodedPlayerState nextMirror =
                runtime.playerMirror;
        if (delta.carriesPayload()) {
            int index = delta.playerPayloadIndex();
            if (index < 0 || index >= payloads.size()) {
                throw new ProtocolException(
                        "Player state payload index is out of range");
            }
            nextPayload = payloads.get(index).clone();
            nextMirror = CentralPlayerStateMirror.decode(
                    runtime.visitPlayer.level().getServer(),
                    request.playerIdentity().playerId(),
                    nextPayload,
                    delta.afterPlayerHash());
        } else if (nextMirror == null) {
            throw new ProtocolException(
                    "Initial player frame did not carry canonical state");
        }
        if (!shard.owns(
                Math.floorDiv((int) Math.floor(nextMirror.x()), 16),
                Math.floorDiv((int) Math.floor(nextMirror.z()), 16))) {
            throw new ProtocolException(
                    "Worker returned a player outside the owned chunk");
        }
        return new PlayerCommit(
                delta.playerId(),
                delta.ownershipEpoch(),
                delta.lastAppliedSeq(),
                delta.afterPlayerHash(),
                delta.afterPlayerPayloadHash(),
                nextPayload,
                nextMirror,
                delta.changed());
    }

    private void finishPause(String shardId, ShardRuntime runtime) throws Exception {
        ShardStateRecord shard = state.requireShard(shardId);
        RegionStorageBridge.evict(level, shard.shard());
        materializeOwned(shard.shard(), runtime.current);
        if (network != null) {
            network.session(shard.shard().workerId()).ifPresent(session -> {
                try {
                    session.send(new WireFrame(
                            WireMessageType.PAUSE,
                            UUID.randomUUID(),
                            JsonCodec.toJsonBytes(Map.of("shardId", shardId)),
                            List.of()));
                } catch (IOException exception) {
                    LOGGER.warn("Could not send PAUSE to {}", shard.shard().workerId(), exception);
                }
            });
        }
        ShardStateRecord paused = shard.pausedAndFenced();
        runtime.durableState = paused;
        persist(state.update(shardId, ignored -> paused));
        runtimes.remove(shardId);
    }

    private void expireLease(String shardId, ShardRuntime runtime)
            throws IOException, ProtocolException {
        synchronizeDurableState(runtime);
        ShardStateRecord shard = state.requireShard(shardId);
        LOGGER.error("[DistributedSky Central] Lease expired: shard={}, worker={}, fence={}",
                shard.shard().shardId(), shard.shard().workerId(), shard.fenceEpoch());
        ServerPlayer player = runtime.visitPlayer;
        if (player != null) {
            CentralPlayerInputRouter.deactivate(player);
            CentralRemoteMenuMirror.clear(player);
            player.connection.disconnect(Component.literal(
                    "该空岛绑定的 Worker 已离线；Central 已保留最后确认状态。"));
            runtime.visitPlayer = null;
        }
        if (runtime.awaitingLogin != null) {
            runtime.awaitingLogin.loginListener.disconnect(Component.literal(
                    "空岛 Worker 在登录期间离线，请稍后重试。"));
            runtime.awaitingLogin = null;
        }
        if (runtime.pendingPlayerTransfer != null
                && runtime.pendingPlayerTransfer.loginGate != null) {
            runtime.pendingPlayerTransfer.loginGate.complete(null);
        }
        runtime.pendingPlayerTransfer = null;
        runtime.detachRequested = false;
        removeViewerAndHaloTickets(shard.shard());
        RegionStorageBridge.evict(level, shard.shard());
        materializeOwned(shard.shard(), runtime.current);
        ShardStateRecord frozen = shard.frozenAndFenced();
        runtime.durableState = frozen;
        persist(state.update(shard.shard().shardId(), ignored -> frozen));
        runtimes.remove(shard.shard().shardId());
    }

    private void sendSnapshotAndLease(
            String workerId, SnapshotBundle snapshot, LeaseGrant lease)
            throws IOException, ProtocolException {
        WorkerSession session = requireSession(workerId);
        session.send(new WireFrame(
                WireMessageType.SNAPSHOT,
                snapshot.manifest().snapshotId(),
                JsonCodec.toJsonBytes(snapshot.manifest()),
                snapshot.payloads()));
        session.send(new WireFrame(
                WireMessageType.LEASE_GRANT,
                lease.leaseId(),
                JsonCodec.toJsonBytes(lease),
                List.of()));
    }

    private WorkerSession requireSession(String workerId) throws ProtocolException {
        if (network == null) {
            throw new ProtocolException("Worker mTLS network is disabled");
        }
        return network.session(workerId)
                .orElseThrow(() -> new ProtocolException(
                        "Worker is not connected: " + workerId));
    }

    private void invalidateRestartedLeases() throws IOException, ProtocolException {
        CentralRegistryState next = state;
        for (ShardStateRecord shard : List.copyOf(next.shards())) {
            if (shard.state() == ShardLifecycleState.LEASED
                    || shard.state() == ShardLifecycleState.COMMITTING) {
                ShardStateRecord fenced = shard.frozenAndFenced();
                next = next.update(shard.shard().shardId(), ignored -> fenced);
            }
        }
        if (next != state) {
            persist(next);
        }
    }

    private void recoverWriteAheadLogs() throws IOException, ProtocolException {
        for (ShardStateRecord shard : List.copyOf(state.shards())) {
            for (Path directory : ShardWriteAheadLog.unresolved(
                    paths, shard.shard().shardId())) {
                WalIntent intent = ShardWriteAheadLog.readIntent(directory);
                Map<ComponentKind, ComponentData> restore;
                boolean committed = shard.stateRevision() == intent.resultRevision()
                        && shard.headFrameHash().equals(intent.frame().frameHash());
                restore = committed
                        ? ShardWriteAheadLog.loadAfter(directory, intent)
                        : ShardWriteAheadLog.loadBefore(directory, intent);
                for (ComponentKind kind : ComponentKind.values()) {
                    ShardComponentStorage.write(level, restore.get(kind));
                }
                ShardComponentStorage.synchronize(level);
                Map<ComponentKind, ComponentData> readback =
                        ShardComponentStorage.readOwned(level, shard.shard());
                for (ComponentKind kind : ComponentKind.values()) {
                    if (!readback.get(kind).stateHash()
                            .equals(restore.get(kind).stateHash())) {
                        throw new ProtocolException(
                                "WAL recovery readback mismatch for "
                                        + shard.shard().shardId() + "/" + kind);
                    }
                }
                AtomicFiles.createMarker(
                        directory.resolve(committed ? "APPLIED" : "ROLLED_BACK"),
                        "recoveredAt=" + Instant.now() + System.lineSeparator());
                LOGGER.warn("[DistributedSky Central] WAL {} recovered as {}",
                        intent.frameId(), committed ? "APPLIED" : "ROLLED_BACK");
            }
        }
    }

    private void recoverDeltaJournals() throws IOException, ProtocolException {
        CentralRegistryState recoveredRegistry = state;
        for (ShardStateRecord original : List.copyOf(recoveredRegistry.shards())) {
            if (original.currentSnapshotId() == null) {
                continue;
            }
            ShardStateRecord shard = original;
            SnapshotBundle snapshot = SnapshotRepository.load(
                    paths,
                    shard.shard().shardId(),
                    shard.snapshotGeneration(),
                    shard.currentSnapshotId());
            Path journalDirectory = paths.journalDirectory(
                    shard.shard().shardId(), snapshot.manifest().snapshotId());
            Path headFile = journalDirectory.resolve("HEAD.json");

            if (!Files.exists(headFile)
                    && (shard.stateRevision() != snapshot.manifest().stateRevision()
                    || shard.committedTick() != snapshot.manifest().committedTick()
                    || !shard.headFrameHash().equals(snapshot.manifest().headFrameHash()))) {
                /*
                 * Offline migration from the old per-frame MCA/WAL path:
                 * the registry is ahead of its Snapshot, but the old recovery
                 * above has already made MCA authoritative and consistent.
                 */
                RegionStorageBridge.evict(level, shard.shard());
                snapshot = ShardSnapshotService.capture(level, paths, shard);
                SnapshotRepository.publish(paths, snapshot);
                ShardStateRecord migrated = shard.snapshotted(snapshot.manifest());
                shard = migrated;
                recoveredRegistry = recoveredRegistry.update(
                        shard.shard().shardId(), ignored -> migrated);
                journalDirectory = paths.journalDirectory(
                        shard.shard().shardId(), snapshot.manifest().snapshotId());
            }

            DeltaJournalStore store = new DeltaJournalStore(journalDirectory);
            JournalHead genesis = JournalHead.genesis(
                    recoveredRegistry.worldId(),
                    shard.shard().shardId(),
                    snapshot.manifest().snapshotId(),
                    snapshot.manifest().stateRevision(),
                    snapshot.manifest().committedTick(),
                    Instant.now());
            JournalHead head = store.initialize(genesis);
            List<DeltaJournalStore.LoadedBatch> chain = store.loadChain(head);
            JournalReplay.ReplayResult replay =
                    JournalReplay.replay(snapshot, head, chain);
            if (replay.playerState() != null) {
                recoveredPlayerStates.put(
                        shard.shard().shardId(), replay.playerState());
            }
            if (shard.stateRevision() > replay.stateRevision()
                    || shard.committedTick() > replay.committedTick()) {
                throw new ProtocolException(
                        "Registry is ahead of durable journal for "
                                + shard.shard().shardId());
            }
            ShardStateRecord durable = new ShardStateRecord(
                    shard.shard(),
                    shard.state(),
                    replay.stateRevision(),
                    replay.committedTick(),
                    shard.fenceEpoch(),
                    shard.activeLeaseId(),
                    snapshot.manifest().snapshotId(),
                    snapshot.manifest().snapshotGeneration(),
                    replay.headFrameHash(),
                    replay.framesSinceSnapshot(),
                    replay.deltaBytesSinceSnapshot(),
                    shard.lastError(),
                    Instant.now());
            materializeOwned(shard.shard(), replay.components());
            recoveredRegistry = recoveredRegistry.update(
                    shard.shard().shardId(), ignored -> durable);
            LOGGER.info(
                    "[DistributedSky Central] Recovered shard {} to durable revision {} tick {} "
                            + "from {} journal batches",
                    shard.shard().shardId(),
                    durable.stateRevision(),
                    durable.committedTick(),
                    chain.size());
        }
        if (recoveredRegistry != state) {
            persist(recoveredRegistry);
        }
    }

    private void recoverPlayerTransfers() throws IOException, ProtocolException {
        for (PlayerTransferStore.RecoveredBaseline baseline
                : PlayerTransferStore.recover(
                paths.playerTransfersDirectory())) {
            JournalReplay.RecoveredPlayerState recovered =
                    new JournalReplay.RecoveredPlayerState(
                            baseline.playerId(),
                            baseline.ownershipEpoch(),
                            baseline.lastAppliedSeq(),
                            baseline.stateHash(),
                            baseline.payloadHash(),
                            baseline.payload());
            JournalReplay.RecoveredPlayerState existing =
                    recoveredPlayerStates.get(baseline.shardId());
            if (existing == null
                    || !existing.playerId().equals(baseline.playerId())
                    || existing.ownershipEpoch()
                    <= baseline.ownershipEpoch()) {
                recoveredPlayerStates.put(baseline.shardId(), recovered);
            }
        }
    }

    private void initializeJournal(
            ShardRuntime runtime, SnapshotBundle snapshot, ShardStateRecord shard)
            throws IOException, ProtocolException {
        DeltaJournalStore store = new DeltaJournalStore(paths.journalDirectory(
                shard.shard().shardId(), snapshot.manifest().snapshotId()));
        JournalHead genesis = JournalHead.genesis(
                state.worldId(),
                shard.shard().shardId(),
                snapshot.manifest().snapshotId(),
                shard.stateRevision(),
                shard.committedTick(),
                Instant.now());
        JournalHead head = store.initialize(genesis);
        if (head.durableRevision() != shard.stateRevision()
                || head.durableTick() != shard.committedTick()) {
            throw new ProtocolException("New Snapshot journal is not at its genesis head");
        }
        runtime.journal = new ShardJournalBuffer(
                store, head, shard.headFrameHash(), journalExecutor);
    }

    private void beginDurableBarrier(
            String shardId, ShardRuntime runtime, BarrierAction action) {
        if (runtime.barrierPending) {
            return;
        }
        runtime.barrierPending = true;
        runtime.journal.forceFlush().whenComplete((ignored, failure) -> {
            if (closing) {
                return;
            }
            server.execute(() -> {
                if (runtimes.get(shardId) != runtime) {
                    return;
                }
                runtime.barrierPending = false;
                if (failure != null) {
                    Throwable cause = failure instanceof java.util.concurrent.CompletionException
                            && failure.getCause() != null ? failure.getCause() : failure;
                    failShard(shardId, new ProtocolException(
                            "Delta Journal durable barrier failed", cause));
                    return;
                }
                try {
                    synchronizeDurableState(runtime);
                    boolean workerUnavailable = runtime.connectionLost
                            || (runtime.lease != null
                            && !runtime.lease.isValidAt(Instant.now()))
                            || (network != null && runtime.lease != null
                            && network.session(runtime.lease.workerId()).isEmpty());
                    if (workerUnavailable) {
                        expireLease(shardId, runtime);
                    } else {
                        action.run();
                    }
                } catch (Exception exception) {
                    failShard(shardId, exception);
                }
            });
        });
    }

    private void synchronizeDurableState(ShardRuntime runtime) throws ProtocolException {
        if (runtime.journal == null || runtime.durableState == null) {
            return;
        }
        long durableRevision = runtime.journal.durableHead().durableRevision();
        while (!runtime.durableStates.isEmpty()
                && runtime.durableStates.getFirst().stateRevision() <= durableRevision) {
            runtime.durableState = runtime.durableStates.removeFirst();
        }
        if (runtime.durableState.stateRevision() != durableRevision) {
            throw new ProtocolException(
                    "Durable shard state revision " + runtime.durableState.stateRevision()
                            + " differs from journal " + durableRevision);
        }
    }

    private void materializeOwned(
            ShardDefinition shard, Map<ComponentKind, ComponentData> components)
            throws IOException, ProtocolException {
        for (ComponentKind kind : ComponentKind.values()) {
            ComponentData component = components.get(kind);
            if (component == null) {
                throw new ProtocolException("Missing in-memory component " + kind);
            }
            ShardComponentStorage.write(level, component);
        }
        ShardComponentStorage.synchronize(level);
        Map<ComponentKind, ComponentData> readback =
                ShardComponentStorage.readOwned(level, shard);
        for (ComponentKind kind : ComponentKind.values()) {
            if (!readback.get(kind).stateHash().equals(components.get(kind).stateHash())) {
                throw new ProtocolException(
                        "Snapshot materialization readback mismatch for "
                                + shard.shardId() + "/" + kind);
            }
        }
    }

    private SnapshotBundle withPlayerBaseline(
            SnapshotBundle snapshot,
            ShardRuntime runtime) throws ProtocolException {
        if (runtime.playerPayload == null || runtime.playerId == null) {
            return snapshot;
        }
        PlayerSnapshotState player = PlayerSnapshotState.create(
                snapshot.manifest().snapshotId(),
                runtime.playerId,
                runtime.playerOwnershipEpoch,
                runtime.playerLastAppliedSeq,
                runtime.playerStateHash,
                runtime.playerPayload);
        return new SnapshotBundle(
                snapshot.manifest(), snapshot.payloads(), player);
    }

    private void restoreRecoveredPlayer(
            String shardId, ShardRuntime runtime) {
        JournalReplay.RecoveredPlayerState recovered =
                recoveredPlayerStates.get(shardId);
        if (recovered == null) {
            return;
        }
        runtime.playerId = recovered.playerId();
        runtime.playerOwnershipEpoch = recovered.ownershipEpoch();
        runtime.playerLastAppliedSeq = recovered.lastAppliedSeq();
        runtime.playerStateHash = recovered.stateHash();
        runtime.playerPayloadHash = recovered.payloadHash();
        runtime.playerPayload = recovered.payload();
    }

    private void updateInMemory(CentralRegistryState value) throws ProtocolException {
        value.validate();
        this.state = value;
        CentralBootstrap.setState(value);
        FreezeGuard.restore(value);
    }

    private void persist(CentralRegistryState value) throws IOException, ProtocolException {
        updateInMemory(value);
        List<ShardStateRecord> durableShards = new ArrayList<>(value.shards().size());
        for (ShardStateRecord shard : value.shards()) {
            ShardRuntime runtime = runtimes.get(shard.shard().shardId());
            durableShards.add(runtime != null && runtime.durableState != null
                    ? runtime.durableState : shard);
        }
        CentralRegistryState durableView = new CentralRegistryState(
                value.protocolVersion(),
                value.worldId(),
                value.registryRevision(),
                durableShards,
                value.updatedAt());
        durableView.validate();
        JsonCodec.write(paths.stateFile(), durableView);
    }

    private void requireMarker(ShardDefinition shard) throws ProtocolException {
        BlockCoordinate marker = shard.markerPos();
        if (!level.getBlockState(new BlockPos(marker.x(), marker.y(), marker.z()))
                .is(Blocks.BEDROCK)) {
            throw new ProtocolException(
                    "Shard 基岩标记已不存在: " + shard.shardId());
        }
    }

    private void requireHaloEmpty(ShardDefinition shard) throws ProtocolException {
        List<String> players = level.players().stream()
                .filter(player -> shard.containsHalo(
                        player.chunkPosition().x(), player.chunkPosition().z()))
                .map(player -> player.getName().getString())
                .toList();
        if (!players.isEmpty()) {
            throw new ProtocolException("请先让玩家离开 5x5 halo: " + players);
        }
    }

    private void requireNoForceLoad(ShardDefinition shard) throws ProtocolException {
        for (long packed : level.getForceLoadedChunks()) {
            if (shard.containsHalo(ChunkPos.getX(packed), ChunkPos.getZ(packed))) {
                throw new ProtocolException("5x5 halo 内存在 /forceload ticket");
            }
        }
    }

    private void removeHaloTickets(ShardDefinition shard) {
        TicketStorage tickets = level.getDataStorage().get(TicketStorage.TYPE);
        if (tickets != null) {
            tickets.removeTicketIf(
                    (ticket, packed) -> shard.containsHalo(
                            ChunkPos.getX(packed), ChunkPos.getZ(packed)),
                    null);
        }
    }

    /**
     * Drops both the explicit read-only mirror ticket and any vanilla player
     * tickets left inside a now-frozen halo. This must run when a lease is
     * lost as well as after an orderly player release; otherwise a restarted
     * Worker can wait forever for Central's own mirror chunks to unload.
     */
    private void removeViewerAndHaloTickets(ShardDefinition shard) {
        ChunkPos owned = new ChunkPos(
                shard.ownedChunk().x(), shard.ownedChunk().z());
        level.getChunkSource().removeTicketWithRadius(
                TicketType.PLAYER_LOADING,
                owned,
                shard.haloRadius());
        removeHaloTickets(shard);
    }

    private boolean anyHaloChunkAccessible(ShardDefinition shard) {
        final boolean[] accessible = {false};
        forEachHalo(shard, (x, z) -> {
            ChunkHolder holder = level.getChunkSource().chunkMap
                    .getUpdatingChunkIfPresent(ChunkPos.pack(x, z));
            if (holder == null) {
                return;
            }
            /*
             * A neighbouring viewer ticket can retain an INACCESSIBLE
             * generation-support ChunkHolder just outside its own 5x5 halo.
             * Requiring the holder object itself to disappear therefore makes
             * adjacent Shards unable to restart while another island has a
             * player. Only FULL-or-better chunks can expose mutable live state
             * and must be drained before the storage Snapshot is captured.
             */
            if (ChunkLevel.fullStatus(holder.getTicketLevel())
                    .isOrAfter(net.minecraft.server.level.FullChunkStatus.FULL)
                    || holder.getFullChunkFuture()
                    .getNow(ChunkHolder.UNLOADED_LEVEL_CHUNK)
                    .orElse(null) != null) {
                accessible[0] = true;
            }
        });
        return accessible[0];
    }

    private static void forEachHalo(ShardDefinition shard, ChunkConsumer consumer) {
        for (int x = shard.ownedChunk().x() - shard.haloRadius();
             x <= shard.ownedChunk().x() + shard.haloRadius(); x++) {
            for (int z = shard.ownedChunk().z() - shard.haloRadius();
                 z <= shard.ownedChunk().z() + shard.haloRadius(); z++) {
                consumer.accept(x, z);
            }
        }
    }

    private void failShard(String shardId, Exception exception) {
        LOGGER.error("[DistributedSky Central] Shard {} failed and remains frozen",
                shardId, exception);
        try {
            ShardRuntime runtime = runtimes.get(shardId);
            if (runtime != null) {
                PendingPlayerTransfer pending =
                        runtime.pendingPlayerTransfer;
                if (pending != null) {
                    rejectPlayerTransfer(
                            pending,
                            "空岛状态异常，所有权切换已终止。");
                    PendingIslandSwitch islandSwitch =
                            islandSwitches.remove(
                                    pending.identity.playerId());
                    if (islandSwitch != null
                            && !islandSwitch.player.hasDisconnected()) {
                        islandSwitch.player.connection.disconnect(
                                Component.literal(
                                        "切岛失败；请重新登录恢复最后持久状态。"));
                    }
                }
                if (runtime.visitPlayer != null
                        && !runtime.visitPlayer.hasDisconnected()) {
                    runtime.visitPlayer.connection.disconnect(
                            Component.literal(
                                    "该空岛已冻结：Worker 或持久层状态异常。"));
                }
            }
            ShardStateRecord shard = runtime != null && runtime.durableState != null
                    ? runtime.durableState : state.requireShard(shardId);
            ShardStateRecord failed = shard.fail(exception);
            if (runtime != null) {
                runtime.durableState = failed;
            }
            persist(state.update(shardId, ignored -> failed));
            runtimes.remove(shardId);
        } catch (Exception persistenceError) {
            LOGGER.error("[DistributedSky Central] Could not persist FAILED shard state",
                    persistenceError);
        }
    }

    private int failCommand(CommandSourceStack source, String stage, Exception exception) {
        LOGGER.error("[DistributedSky Central] Command {} failed", stage, exception);
        source.sendFailure(Component.literal(
                "[DistributedSky Central] " + stage + " 失败: " + exception.getMessage()));
        return 0;
    }

    private void sendError(
            WorkerSession session, UUID correlation, Exception exception, boolean fatal) {
        try {
            session.send(new WireFrame(
                    WireMessageType.ERROR,
                    correlation,
                    JsonCodec.toJsonBytes(new ProtocolError(
                            "PROTOCOL_REJECTED",
                            exception.getMessage() == null
                                    ? exception.getClass().getSimpleName()
                                    : exception.getMessage(),
                            fatal,
                            Instant.now())),
                    List.of()));
        } catch (IOException sendError) {
            exception.addSuppressed(sendError);
        }
    }

    private static void requireNoPayloads(WireFrame frame) throws ProtocolException {
        if (!frame.payloads().isEmpty()) {
            throw new ProtocolException(frame.type() + " must not carry payloads");
        }
    }

    private static String statusLine(ShardStateRecord shard) {
        return "%s worker=%s owned=(%d,%d) state=%s revision=%d tick=%d fence=%d snapshot=%d error=%s"
                .formatted(
                        shard.shard().shardId(),
                        shard.shard().workerId(),
                        shard.shard().ownedChunk().x(),
                        shard.shard().ownedChunk().z(),
                        shard.state(),
                        shard.stateRevision(),
                        shard.committedTick(),
                        shard.fenceEpoch(),
                        shard.snapshotGeneration(),
                        shard.lastError() == null ? "none" : shard.lastError());
    }

    @FunctionalInterface
    private interface ChunkConsumer {
        void accept(int chunkX, int chunkZ);
    }

    @FunctionalInterface
    private interface BarrierAction {
        void run() throws Exception;
    }

    private static final class ShardRuntime {
        private boolean preparing;
        private boolean draining;
        private boolean compactionRequested;
        private boolean connectionLost;
        private boolean barrierPending;
        private boolean detachRequested;
        private int unloadTicks;
        private LeaseGrant lease;
        private SnapshotBundle snapshot;
        private ShardJournalBuffer journal;
        private ShardStateRecord durableState;
        private EnumMap<ComponentKind, ComponentData> current =
                new EnumMap<>(ComponentKind.class);
        private final Deque<ShardStateRecord> durableStates = new ArrayDeque<>();
        private final Deque<GlobalTickContext> contexts = new ArrayDeque<>();
        private TickFrameRequest inFlight;
        private ServerPlayer visitPlayer;
        private PlayerIdentity playerIdentity;
        private String playerStateHash;
        private String playerPayloadHash;
        private byte[] playerPayload;
        private PlayerStateCodec.DecodedPlayerState playerMirror;
        private UUID playerId;
        private long playerOwnershipEpoch;
        private long playerLastAppliedSeq;
        private PendingPlayerTransfer pendingPlayerTransfer;
        private AwaitingLogin awaitingLogin;
    }

    private enum TransferPhase {
        WAITING_DRAIN,
        PREPARING,
        COMMITTING,
        ABORTING,
        MIRROR_PREPARING,
        VIEWER_LOADING
    }

    private enum TransferOperation {
        ACQUIRE,
        RELEASE
    }

    private static final class PendingPlayerTransfer {
        private final UUID transferId;
        private final ServerPlayer player;
        private final PlayerIdentity identity;
        private final Instant deadline;
        private final long initialLastAppliedSeq;
        private final String initialStateHash;
        private final String initialPayloadHash;
        private final byte[] initialPayload;
        private final ServerLoginPacketListenerImpl loginListener;
        private final CompletableFuture<Void> loginGate;
        private final TransferOperation operation;
        private TransferPhase phase;
        private PlayerStateCodec.DecodedPlayerState preparedState;
        private byte[] preparedPayload;
        private String preparedStateHash;
        private String preparedPayloadHash;
        private long lastAppliedSeq;
        private boolean loginDisconnected;

        private PendingPlayerTransfer(
                UUID transferId,
                ServerPlayer player,
                PlayerIdentity identity,
                Instant deadline,
                long initialLastAppliedSeq,
                String initialStateHash,
                String initialPayloadHash,
                byte[] initialPayload,
                ServerLoginPacketListenerImpl loginListener,
                CompletableFuture<Void> loginGate,
                TransferOperation operation,
                TransferPhase phase
        ) {
            this.transferId = transferId;
            this.player = player;
            this.identity = identity;
            this.deadline = deadline;
            this.initialLastAppliedSeq = initialLastAppliedSeq;
            this.initialStateHash = initialStateHash;
            this.initialPayloadHash = initialPayloadHash;
            this.initialPayload = initialPayload == null
                    ? null : initialPayload.clone();
            this.loginListener = loginListener;
            this.loginGate = loginGate;
            this.operation = operation;
            this.phase = phase;
        }

        private static PendingPlayerTransfer waiting(
                UUID transferId,
                ServerPlayer player,
                PlayerIdentity identity,
                Instant deadline,
                long initialLastAppliedSeq,
                String initialStateHash,
                String initialPayloadHash,
                byte[] initialPayload
        ) {
            return new PendingPlayerTransfer(
                    transferId,
                    player,
                    identity,
                    deadline,
                    initialLastAppliedSeq,
                    initialStateHash,
                    initialPayloadHash,
                    initialPayload,
                    null,
                    null,
                    TransferOperation.ACQUIRE,
                    TransferPhase.WAITING_DRAIN);
        }

        private static PendingPlayerTransfer waitingLogin(
                UUID transferId,
                PlayerIdentity identity,
                Instant deadline,
                long initialLastAppliedSeq,
                String initialStateHash,
                String initialPayloadHash,
                byte[] initialPayload,
                ServerLoginPacketListenerImpl loginListener,
                CompletableFuture<Void> loginGate
        ) {
            return new PendingPlayerTransfer(
                    transferId,
                    null,
                    identity,
                    deadline,
                    initialLastAppliedSeq,
                    initialStateHash,
                    initialPayloadHash,
                    initialPayload,
                    loginListener,
                    loginGate,
                    TransferOperation.ACQUIRE,
                    TransferPhase.WAITING_DRAIN);
        }

        private static PendingPlayerTransfer releasing(
                UUID transferId,
                ServerPlayer player,
                PlayerIdentity identity,
                Instant deadline,
                long initialLastAppliedSeq,
                String initialStateHash,
                String initialPayloadHash,
                byte[] initialPayload
        ) {
            return new PendingPlayerTransfer(
                    transferId,
                    player,
                    identity,
                    deadline,
                    initialLastAppliedSeq,
                    initialStateHash,
                    initialPayloadHash,
                    initialPayload,
                    null,
                    null,
                    TransferOperation.RELEASE,
                    TransferPhase.PREPARING);
        }
    }

    private record AwaitingLogin(
            PlayerIdentity identity,
            long lastAppliedSeq,
            ServerLoginPacketListenerImpl loginListener,
            Instant deadline
    ) {
    }

    private record PendingIslandSwitch(
            UUID transferId,
            ServerPlayer player,
            String sourceShardId,
            String targetShardId,
            PlayerIdentity targetIdentity,
            Instant deadline
    ) {
    }

    private record PlayerBaseline(
            String shardId,
            long ownershipEpoch,
            long lastAppliedSeq,
            String stateHash,
            String payloadHash,
            byte[] payload
    ) {
        private PlayerBaseline {
            payload = payload.clone();
        }

        private boolean isNewerThan(PlayerBaseline other) {
            return ownershipEpoch > other.ownershipEpoch
                    || (ownershipEpoch == other.ownershipEpoch
                    && lastAppliedSeq > other.lastAppliedSeq);
        }

        @Override
        public byte[] payload() {
            return payload.clone();
        }
    }

    private record PlayerCommit(
            UUID playerId,
            long ownershipEpoch,
            long lastAppliedSeq,
            String stateHash,
            String payloadHash,
            byte[] payload,
            PlayerStateCodec.DecodedPlayerState mirror,
            boolean changed
    ) {
        private PlayerCommit {
            payload = payload == null ? null : payload.clone();
        }

        @Override
        public byte[] payload() {
            return payload == null ? null : payload.clone();
        }
    }
}
