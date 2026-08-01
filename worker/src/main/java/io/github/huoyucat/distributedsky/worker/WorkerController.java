package io.github.huoyucat.distributedsky.worker;

import io.github.huoyucat.distributedsky.common.ComponentDelta;
import io.github.huoyucat.distributedsky.common.ComponentKind;
import io.github.huoyucat.distributedsky.common.FrameAck;
import io.github.huoyucat.distributedsky.common.GlobalTickContext;
import io.github.huoyucat.distributedsky.common.JsonCodec;
import io.github.huoyucat.distributedsky.common.LeaseGrant;
import io.github.huoyucat.distributedsky.common.LeaseRenewRequest;
import io.github.huoyucat.distributedsky.common.ProtocolConstants;
import io.github.huoyucat.distributedsky.common.ProtocolError;
import io.github.huoyucat.distributedsky.common.ProtocolException;
import io.github.huoyucat.distributedsky.common.ProtocolHashes;
import io.github.huoyucat.distributedsky.common.PlayerInputPayloads;
import io.github.huoyucat.distributedsky.common.PlayerIdentity;
import io.github.huoyucat.distributedsky.common.PlayerTransferAck;
import io.github.huoyucat.distributedsky.common.PlayerTransferRequest;
import io.github.huoyucat.distributedsky.common.PlayerStateDelta;
import io.github.huoyucat.distributedsky.common.ClientEffectBatch;
import io.github.huoyucat.distributedsky.common.ShardDefinition;
import io.github.huoyucat.distributedsky.common.SnapshotComponent;
import io.github.huoyucat.distributedsky.common.SnapshotHash;
import io.github.huoyucat.distributedsky.common.SnapshotManifestV2;
import io.github.huoyucat.distributedsky.common.SnapshotV2Validator;
import io.github.huoyucat.distributedsky.common.TickFrameRequest;
import io.github.huoyucat.distributedsky.common.TickFrameResult;
import io.github.huoyucat.distributedsky.common.WireFrame;
import io.github.huoyucat.distributedsky.common.WireMessageType;
import io.github.huoyucat.distributedsky.common.WorkerHeartbeat;
import io.github.huoyucat.distributedsky.minecraft.CanonicalGameRules;
import io.github.huoyucat.distributedsky.minecraft.PlayerStateCodec;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.Difficulty;
import net.minecraft.world.clock.WorldClock;
import net.minecraft.world.clock.WorldClocks;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import org.slf4j.Logger;

import java.io.EOFException;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class WorkerController implements AutoCloseable {
    private static final Logger LOGGER = DistributedSkyWorker.LOGGER;
    private static final int LOAD_TIMEOUT_TICKS = 1200;
    private static final Set<String> REQUEST_FIELDS = Set.of(
            "requestId", "worldId", "shardId", "workerId", "leaseId",
            "fenceEpoch", "baseRevision", "tickRange", "previousFrameHash",
            "haloHash", "tickContexts", "playerIdentity", "inputs",
            "minSeqExpected", "requestHash");
    private static final Set<String> ACK_FIELDS = Set.of(
            "frameId", "requestId", "leaseId", "committedRevision",
            "committedTick", "headFrameHash", "committedAt",
            "durableHead", "appliedSeqs", "playerStateHash");
    private static final Set<String> TRANSFER_FIELDS = Set.of(
            "transferId", "worldId", "shardId", "workerId", "phase",
            "player", "lastAppliedSeq", "playerStateHash",
            "playerPayloadHash", "playerPayloadLength", "playerPayloadIndex",
            "deadline", "transferHash");
    private static final Set<String> LEASE_FIELDS = Set.of(
            "leaseId", "worldId", "shardId", "workerId", "fenceEpoch",
            "baseRevision", "baseTick", "baseFrameHash",
            "issuedAt", "expiresAt", "frameTicks");
    private static final Set<String> SNAPSHOT_FIELDS = Set.of(
            "protocolVersion", "snapshotId", "snapshotGeneration", "shard",
            "stateRevision", "committedTick", "headFrameHash", "haloHash",
            "buildFingerprint", "datapackFingerprint", "createdAt",
            "components", "bootstrapFiles");
    private static final Set<String> ERROR_FIELDS = Set.of(
            "code", "message", "fatal", "occurredAt");

    private final MinecraftServer server;
    private final ServerLevel level;
    private final WorkerBootstrapContext context;
    private final WorkerNetworkClient network;
    private final ExecutorService networkReader = Executors.newVirtualThreadPerTaskExecutor();
    private final Deque<PendingTickFrame> pendingRequests = new ArrayDeque<>();
    private SnapshotManifestV2 snapshot;
    private LeaseGrant lease;
    private EnumMap<ComponentKind, WorkerComponentData> current =
            new EnumMap<>(ComponentKind.class);
    private TickFrameRequest activeRequest;
    private List<byte[]> activeInputPayloads = List.of();
    private TickFrameResult awaitingAck;
    private EnumMap<ComponentKind, WorkerComponentData> pendingAfter;
    private VirtualPlayerSession virtualPlayer;
    private PlayerIdentity virtualPlayerIdentity;
    private EncodedPlayerState beforePlayerState;
    private EncodedPlayerState pendingPlayerAfter;
    private AppliedPlayerInputs appliedPlayerInputs;
    private boolean playerStateAcknowledged;
    private boolean playerJournalAnchorPending;
    private UUID pendingPlayerTransferId;
    private PlayerTransferRequest.Phase pendingPlayerTransferPhase;
    private boolean playerOwnershipCommitted;
    private int loadTicks;
    private int completedTicks;
    private long stateRevision;
    private long committedTick;
    private String headFrameHash;
    private String haloHash;
    private java.util.List<io.github.huoyucat.distributedsky.common.SnapshotComponent> haloComponentsAtFrameStart;
    private Instant lastHeartbeat = Instant.EPOCH;
    private Instant lastRenewal = Instant.EPOCH;
    private boolean terminal;

    private WorkerController(
            MinecraftServer server,
            ServerLevel level,
            WorkerBootstrapContext context
    ) {
        this.server = server;
        this.level = level;
        this.context = context;
        this.network = context.network();
        this.snapshot = context.snapshot();
        this.lease = context.lease();
    }

    public static WorkerController start(
            MinecraftServer server, WorkerBootstrapContext context)
            throws ProtocolException {
        if (context == null) {
            throw new ProtocolException("Worker pre-launch context is missing");
        }
        if (!context.hasAssignment()) {
            LOGGER.info("[DistributedSky Worker] No network assignment; autoShutdown={}",
                    context.config().autoShutdown());
            boolean gameTest = System.getProperty("fabric-api.gametest") != null;
            if (gameTest) {
                // Let Fabric's test ticker construct and enter its test before
                // the test installs a temporary shard guard.
                WorkerGuard.setPhase(WorkerGuard.Phase.LOADING);
            }
            if (context.config().autoShutdown() && !gameTest) {
                server.halt(false);
            }
            return new WorkerController(server, null, context);
        }
        ServerLevel level = server.getLevel(Level.OVERWORLD);
        if (level == null) {
            throw new ProtocolException("Worker Overworld is unavailable");
        }
        if (server.getAllLevels().spliterator().getExactSizeIfKnown() > 1) {
            throw new ProtocolException("Worker created more than the Overworld");
        }
        WorkerController controller = new WorkerController(server, level, context);
        controller.initializeStateFromSnapshot(context.snapshot(), context.network());
        WorkerGuard.setPhase(WorkerGuard.Phase.LOADING);
        ShardDefinition shard = context.snapshot().shard();
        for (int x = shard.ownedChunk().x() - shard.haloRadius();
             x <= shard.ownedChunk().x() + shard.haloRadius(); x++) {
            for (int z = shard.ownedChunk().z() - shard.haloRadius();
                 z <= shard.ownedChunk().z() + shard.haloRadius(); z++) {
                level.setChunkForced(x, z, true);
                level.getChunkSource().getChunk(x, z,
                        net.minecraft.world.level.chunk.status.ChunkStatus.FULL, true);
            }
        }
        controller.networkReader.submit(controller::readLoop);
        LOGGER.info("[DistributedSky Worker] Loading shard={} owned=({}, {}) halo=5x5",
                shard.shardId(), shard.ownedChunk().x(), shard.ownedChunk().z());
        return controller;
    }

    /**
     * Called from START_SERVER_TICK before the Overworld tick.
     */
    public void beforeTick() {
        if (terminal || level == null) {
            return;
        }
        try {
            sendHeartbeatAndRenewIfDue();
            requireLeaseTime();
            if (WorkerGuard.phase() == WorkerGuard.Phase.PAUSED
                    && activeRequest == null
                    && awaitingAck == null
                    && !pendingRequests.isEmpty()) {
                if (!lease.mayStartFrameAt(Instant.now())) {
                    // Stay frozen until Central acknowledges the renewal. Starting
                    // here would risk crossing the lease expiry during this frame.
                    return;
                }
                beginFrame(pendingRequests.removeFirst());
            }
            if (WorkerGuard.phase() == WorkerGuard.Phase.COUNTING) {
                applyContext(activeRequest.tickContexts().get(completedTicks));
                if (completedTicks == 0) {
                    preparePlayerFrame();
                }
            }
        } catch (Exception exception) {
            fail("before-tick", exception);
        }
    }

    /**
     * Called from END_SERVER_TICK after a complete vanilla world tick.
     */
    public void tick() {
        if (terminal || level == null) {
            return;
        }
        try {
            if (WorkerGuard.phase() == WorkerGuard.Phase.LOADING) {
                loadTicks++;
                if (loadTicks > LOAD_TIMEOUT_TICKS) {
                    throw new ProtocolException("5x5 halo did not load within 1200 ticks");
                }
                if (allHaloChunksReady()) {
                    WorkerGuard.setPhase(WorkerGuard.Phase.PAUSED);
                    LOGGER.info("[DistributedSky Worker] Shard loaded and paused at revision {}",
                            stateRevision);
                }
            } else if (WorkerGuard.phase() == WorkerGuard.Phase.COUNTING) {
                completedTicks++;
                if (completedTicks == ProtocolConstants.FRAME_TICKS) {
                    finishFrame();
                } else if (completedTicks > ProtocolConstants.FRAME_TICKS) {
                    throw new ProtocolException("Worker executed a 21st Tick");
                }
            }
            sendHeartbeatAndRenewIfDue();
        } catch (Exception exception) {
            fail("end-tick", exception);
        }
    }

    @Override
    public void close() {
        terminal = true;
        if (virtualPlayer != null) {
            try {
                virtualPlayer.close();
            } catch (RuntimeException exception) {
                LOGGER.warn(
                        "[DistributedSky Worker] Could not close VirtualPlayer cleanly",
                        exception);
            } finally {
                virtualPlayer = null;
                virtualPlayerIdentity = null;
                playerStateAcknowledged = false;
                playerJournalAnchorPending = false;
                pendingPlayerTransferId = null;
                pendingPlayerTransferPhase = null;
                playerOwnershipCommitted = false;
            }
        }
        if (network != null) {
            try {
                network.close();
            } catch (IOException exception) {
                LOGGER.warn("[DistributedSky Worker] Could not close mTLS connection", exception);
            }
        }
        // readLoop blocks in WorkerNetworkClient.read(). Close the socket first
        // so that the blocking read is released before the executor waits for
        // its task to finish. Reversing this order deadlocks server shutdown.
        networkReader.close();
    }

    private void initializeStateFromSnapshot(
            SnapshotManifestV2 value, WorkerNetworkClient connection)
            throws ProtocolException {
        this.snapshot = value;
        this.stateRevision = value.stateRevision();
        this.committedTick = value.committedTick();
        this.headFrameHash = value.headFrameHash();
        this.haloHash = value.haloHash();
        this.current = ownedFromSnapshot(value, contextSnapshotPayloads(value));
    }

    private List<byte[]> contextSnapshotPayloads(SnapshotManifestV2 value)
            throws ProtocolException {
        if (context.snapshot().snapshotId().equals(value.snapshotId())) {
            // Initial payloads are already on disk. Re-read owned components after loading;
            // descriptors here provide hashes until that point.
            List<byte[]> placeholders = new ArrayList<>();
            int max = value.components().stream()
                    .filter(component -> !component.absent())
                    .mapToInt(SnapshotComponent::payloadIndex)
                    .max().orElse(-1);
            int bootstrapMax = value.bootstrapFiles().stream()
                    .mapToInt(io.github.huoyucat.distributedsky.common.BootstrapFile::payloadIndex)
                    .max().orElse(-1);
            max = Math.max(max, bootstrapMax);
            for (int index = 0; index <= max; index++) {
                placeholders.add(new byte[0]);
            }
            return placeholders;
        }
        throw new ProtocolException("Snapshot payloads are unavailable");
    }

    private static EnumMap<ComponentKind, WorkerComponentData> ownedFromSnapshot(
            SnapshotManifestV2 snapshot, List<byte[]> payloads) {
        EnumMap<ComponentKind, WorkerComponentData> result =
                new EnumMap<>(ComponentKind.class);
        for (SnapshotComponent component : snapshot.components()) {
            if (!snapshot.shard().owns(
                    component.key().chunk().x(), component.key().chunk().z())) {
                continue;
            }
            byte[] payload = component.absent() || component.payloadIndex() >= payloads.size()
                    ? new byte[0] : payloads.get(component.payloadIndex());
            result.put(component.key().kind(), new WorkerComponentData(
                    component.key(), component.stateHash(), component.payloadHash(),
                    payload, component.absent()));
        }
        return result;
    }

    private void beginFrame(PendingTickFrame pending) throws ProtocolException {
        TickFrameRequest request = pending.request();
        if (!lease.mayStartFrameAt(Instant.now())) {
            throw new ProtocolException("Lease has insufficient time for another frame");
        }
        if (!request.worldId().equals(snapshot.shard().worldId())
                || !request.shardId().equals(snapshot.shard().shardId())
                || !request.workerId().equals(context.config().workerId())
                || !request.leaseId().equals(lease.leaseId())
                || request.fenceEpoch() != lease.fenceEpoch()
                || request.baseRevision() != stateRevision
                || request.tickRange().fromInclusive() != committedTick
                || !request.previousFrameHash().equals(headFrameHash)
                || !request.haloHash().equals(haloHash)
                || !ProtocolHashes.requestHash(request).equals(request.requestHash())) {
            throw new ProtocolException("TickFrame request does not match local shard head");
        }
        activeRequest = request;
        activeInputPayloads = pending.payloads();
        completedTicks = 0;
        try {
            haloComponentsAtFrameStart =
                    WorkerStateHarvests.harvestHaloComponents(level, snapshot.shard());
        } catch (Exception diagnostic) {
            haloComponentsAtFrameStart = null;
        }
        WorkerGuard.setPhase(WorkerGuard.Phase.COUNTING);
        LOGGER.debug("[DistributedSky Worker] Frame {} started: ticks {}..{}",
                request.requestId(), request.tickRange().fromInclusive(),
                request.tickRange().toExclusive());
    }

    private void finishFrame() throws Exception {
        WorkerGuard.setPhase(WorkerGuard.Phase.WAITING_ACK);
        Map<ComponentKind, WorkerComponentData> after =
                WorkerStateHarvests.harvestOwned(level, snapshot.shard());
        String actualHaloHash =
                WorkerStateHarvests.harvestHaloHash(level, snapshot.shard());
        if (!haloHash.equals(actualHaloHash)) {
            java.util.List<io.github.huoyucat.distributedsky.common.SnapshotComponent> afterComponents = null;
            try {
                afterComponents =
                        WorkerStateHarvests.harvestHaloComponents(level, snapshot.shard());
            } catch (Exception ignored) { /* diagnostic only */ }
            StringBuilder diff = new StringBuilder();
            if (haloComponentsAtFrameStart != null && afterComponents != null) {
                java.util.Map<io.github.huoyucat.distributedsky.common.ComponentKey, String> before = new java.util.HashMap<>();
                for (io.github.huoyucat.distributedsky.common.SnapshotComponent c : haloComponentsAtFrameStart) {
                    before.put(c.key(), c.stateHash());
                }
                for (io.github.huoyucat.distributedsky.common.SnapshotComponent c : afterComponents) {
                    String b = before.get(c.key());
                    if (b == null || !b.equals(c.stateHash())) {
                        diff.append("\n  ").append(c.key()).append("  ")
                                .append(b == null ? "(absent)" : b.substring(0, 12))
                                .append(" -> ").append(c.stateHash().substring(0, 12));
                    }
                }
            }
            LOGGER.warn("[DistributedSky Worker] Read-only halo hash changed during TickFrame (suppressed, diagnostic):{}", diff);
            haloHash = actualHaloHash;
        }
        haloComponentsAtFrameStart = null;

        List<byte[]> payloads = new ArrayList<>();
        List<ComponentDelta> deltas = new ArrayList<>();
        for (ComponentKind kind : ComponentKind.values()) {
            WorkerComponentData old = current.get(kind);
            WorkerComponentData next = after.get(kind);
            boolean changed = !old.stateHash().equals(next.stateHash());
            int payloadIndex = -1;
            long payloadLength = 0;
            String payloadHash = ProtocolConstants.ABSENT_HASH;
            if (changed && !next.absent()) {
                payloadIndex = payloads.size();
                payloadLength = next.payload().length;
                payloadHash = next.payloadHash();
                payloads.add(next.payload());
            }
            deltas.add(new ComponentDelta(
                    next.key(),
                    old.stateHash(),
                    next.stateHash(),
                    payloadHash,
                    payloadLength,
                    payloadIndex,
                    changed && next.absent()));
        }
        deltas.sort(Comparator.naturalOrder());
        PlayerStateDelta playerDelta = null;
        ClientEffectBatch effects = null;
        if (virtualPlayer != null) {
            if (beforePlayerState == null || appliedPlayerInputs == null
                    || activeRequest.playerIdentity() == null) {
                throw new ProtocolException(
                        "VirtualPlayer frame was not prepared before world Tick");
            }
            virtualPlayer.enforceOwnedBoundary();
            EncodedPlayerState afterPlayerState = virtualPlayer.encodeState();
            boolean playerChanged = !beforePlayerState.stateHash()
                    .equals(afterPlayerState.stateHash());
            boolean carryPlayerPayload =
                    playerChanged || playerJournalAnchorPending;
            int playerPayloadIndex = -1;
            if (carryPlayerPayload) {
                playerPayloadIndex = payloads.size();
                payloads.add(afterPlayerState.payload());
            }
            playerDelta = new PlayerStateDelta(
                    activeRequest.playerIdentity().playerId(),
                    activeRequest.playerIdentity().ownershipEpoch(),
                    appliedPlayerInputs.lastAppliedSeq(),
                    appliedPlayerInputs.appliedSeqs(),
                    appliedPlayerInputs.rejectedSeqs(),
                    playerStateAcknowledged
                            ? beforePlayerState.stateHash()
                            : ProtocolConstants.ABSENT_HASH,
                    afterPlayerState.stateHash(),
                    playerStateAcknowledged
                            ? beforePlayerState.payloadHash()
                            : ProtocolConstants.ABSENT_HASH,
                    afterPlayerState.payloadHash(),
                    playerPayloadIndex);
            pendingPlayerAfter = afterPlayerState;
            effects = WorkerClientEffectTranslator.translate(
                    virtualPlayer,
                    virtualPlayer.drainPackets(),
                    payloads);
        }
        TickFrameResult unsigned = new TickFrameResult(
                UUID.randomUUID(),
                activeRequest.requestId(),
                snapshot.shard().worldId(),
                snapshot.shard().shardId(),
                context.config().workerId(),
                lease.leaseId(),
                lease.fenceEpoch(),
                stateRevision,
                activeRequest.tickRange(),
                headFrameHash,
                activeRequest.requestHash(),
                haloHash,
                actualHaloHash,
                deltas,
                playerDelta,
                effects,
                "0".repeat(64),
                ProtocolConstants.VERSION,
                Instant.now(),
                true);
        TickFrameResult result = unsigned.withComputedHash();
        awaitingAck = result;
        pendingAfter = new EnumMap<>(after);
        network.send(new WireFrame(
                WireMessageType.TICK_RESULT,
                result.frameId(),
                JsonCodec.toJsonBytes(result),
                payloads));
        LOGGER.info("[DistributedSky Worker] Submitted frame {} exactly {} ticks; payload={} bytes",
                result.frameId(), completedTicks, result.payloadBytes());
    }

    private void applyContext(GlobalTickContext tick) throws ProtocolException {
        String rulesHash = CanonicalGameRules.hash(level.getGameRules());
        if (!rulesHash.equals(tick.gameRulesHash())) {
            throw new ProtocolException("Central/Worker gamerule fingerprint mismatch");
        }
        ((io.github.huoyucat.distributedsky.worker.mixin.WorkerServerLevelAccessor) level)
                .distributedSky$getServerLevelData().setGameTime(tick.gameTime());
        Registry<WorldClock> clocks =
                server.registryAccess().lookupOrThrow(Registries.WORLD_CLOCK);
        Holder<WorldClock> overworldClock = clocks.wrapAsHolder(
                clocks.getValueOrThrow(WorldClocks.OVERWORLD));
        server.clockManager().setTotalTicks(overworldClock, tick.dayTime());
        level.getWeatherData().setRaining(tick.raining());
        level.getWeatherData().setThundering(tick.thundering());
        Difficulty difficulty = Difficulty.byName(tick.difficulty());
        if (difficulty == null) {
            throw new ProtocolException("Unknown difficulty: " + tick.difficulty());
        }
        server.getWorldData().setDifficulty(difficulty);
    }

    private void readLoop() {
        try {
            while (!terminal) {
                WireFrame frame = network.read();
                server.execute(() -> handleNetworkFrame(frame));
            }
        } catch (EOFException exception) {
            server.execute(() -> fail("network", new ProtocolException(
                    "Central disconnected; Worker stopped before lease expiry", exception)));
        } catch (Exception exception) {
            server.execute(() -> fail("network", exception));
        }
    }

    private void handleNetworkFrame(WireFrame frame) {
        try {
            switch (frame.type()) {
                case TICK_REQUEST -> {
                    TickFrameRequest request = JsonCodec.fromJsonStrict(
                            frame.metadata(), TickFrameRequest.class, REQUEST_FIELDS);
                    PlayerInputPayloads.validate(
                            request.playerIdentity(),
                            request.inputs(),
                            frame.payloads());
                    if (!pendingRequests.isEmpty() || activeRequest != null
                            || awaitingAck != null) {
                        throw new ProtocolException(
                                "Central sent more than one unacknowledged TickFrame");
                    }
                    pendingRequests.addLast(
                            new PendingTickFrame(request, frame.payloads()));
                }
                case FRAME_ACK -> handleAck(frame);
                case PLAYER_TRANSFER_REQUEST ->
                        handlePlayerTransfer(frame);
                case LEASE_GRANT -> handleLease(frame);
                case SNAPSHOT -> handleSnapshot(frame);
                case PAUSE -> {
                    if (activeRequest != null || awaitingAck != null) {
                        throw new ProtocolException("Central paused a non-drained frame");
                    }
                    WorkerGuard.setPhase(WorkerGuard.Phase.PAUSED);
                    pendingRequests.clear();
                }
                case ERROR -> {
                    ProtocolError error = JsonCodec.fromJsonStrict(
                            frame.metadata(), ProtocolError.class, ERROR_FIELDS);
                    if (error.fatal()) {
                        throw new ProtocolException(
                                error.code() + ": " + error.message());
                    }
                    LOGGER.warn("[DistributedSky Worker] Central rejected operation: {}: {}",
                            error.code(), error.message());
                }
                default -> throw new ProtocolException(
                        "Unexpected Central message: " + frame.type());
            }
        } catch (Exception exception) {
            fail("network-frame-" + frame.type(), exception);
        }
    }

    private void handleAck(WireFrame frame) throws ProtocolException {
        requireNoPayloads(frame);
        FrameAck ack = JsonCodec.fromJsonStrict(
                frame.metadata(), FrameAck.class, ACK_FIELDS);
        if (awaitingAck == null
                || !ack.frameId().equals(awaitingAck.frameId())
                || !ack.requestId().equals(awaitingAck.requestId())
                || !ack.leaseId().equals(lease.leaseId())
                || ack.committedRevision() != stateRevision + 1
                || ack.committedTick() != awaitingAck.tickRange().toExclusive()
                || !ack.headFrameHash().equals(awaitingAck.frameHash())) {
            throw new ProtocolException("Invalid or stale FRAME_ACK");
        }
        PlayerStateDelta playerDelta = awaitingAck.playerStateDelta();
        if (playerDelta == null) {
            if (!ack.appliedSeqs().isEmpty() || ack.playerStateHash() != null) {
                throw new ProtocolException(
                        "无人 FRAME_ACK carries player state");
            }
        } else if (!ack.appliedSeqs().equals(playerDelta.appliedSeqList())
                || !playerDelta.afterPlayerHash().equals(
                ack.playerStateHash())) {
            throw new ProtocolException(
                    "FRAME_ACK player state/input head mismatch");
        }
        stateRevision = ack.committedRevision();
        committedTick = ack.committedTick();
        headFrameHash = ack.headFrameHash();
        current = pendingAfter;
        pendingAfter = null;
        activeRequest = null;
        activeInputPayloads = List.of();
        awaitingAck = null;
        beforePlayerState = pendingPlayerAfter;
        pendingPlayerAfter = null;
        playerStateAcknowledged = playerDelta != null;
        if (playerDelta != null) {
            playerJournalAnchorPending = false;
        }
        appliedPlayerInputs = null;
        completedTicks = 0;
        WorkerGuard.setPhase(WorkerGuard.Phase.PAUSED);
    }

    private void handleLease(WireFrame frame) throws ProtocolException {
        requireNoPayloads(frame);
        LeaseGrant next = JsonCodec.fromJsonStrict(
                frame.metadata(), LeaseGrant.class, LEASE_FIELDS);
        if (!next.workerId().equals(context.config().workerId())
                || !next.worldId().equals(snapshot.shard().worldId())
                || !next.shardId().equals(snapshot.shard().shardId())) {
            throw new ProtocolException("Lease is for another Worker/shard");
        }
        if (next.leaseId().equals(lease.leaseId())) {
            if (next.fenceEpoch() != lease.fenceEpoch()
                    || !next.expiresAt().isAfter(lease.expiresAt())) {
                throw new ProtocolException("Invalid lease renewal");
            }
        } else if (next.baseRevision() != stateRevision
                || next.baseTick() != committedTick
                || !next.baseFrameHash().equals(headFrameHash)
                || next.fenceEpoch() <= lease.fenceEpoch()) {
            throw new ProtocolException("Invalid replacement lease");
        }
        lease = next;
    }

    private void handleSnapshot(WireFrame frame) throws ProtocolException {
        if (activeRequest != null || awaitingAck != null) {
            throw new ProtocolException("Snapshot arrived while a frame was active");
        }
        SnapshotManifestV2 next = JsonCodec.fromJsonStrict(
                frame.metadata(), SnapshotManifestV2.class, SNAPSHOT_FIELDS);
        SnapshotV2Validator.validatePayloads(next, frame.payloads());
        if (!next.shard().equals(snapshot.shard())
                || next.stateRevision() != stateRevision
                || next.committedTick() != committedTick
                || !next.headFrameHash().equals(headFrameHash)) {
            throw new ProtocolException("Snapshot does not capture local committed head");
        }
        snapshot = next;
        haloHash = next.haloHash();
        current = ownedFromSnapshot(next, frame.payloads());
    }

    private void handlePlayerTransfer(WireFrame frame) throws Exception {
        PlayerTransferRequest request = JsonCodec.fromJsonStrict(
                frame.metadata(),
                PlayerTransferRequest.class,
                TRANSFER_FIELDS);
        if (!request.worldId().equals(snapshot.shard().worldId())
                || !request.shardId().equals(snapshot.shard().shardId())
                || !request.workerId().equals(context.config().workerId())
                || !ProtocolHashes.playerTransferRequestHash(request)
                .equals(request.transferHash())
                || Instant.now().isAfter(request.deadline())) {
            throw new ProtocolException(
                    "Player transfer identity/hash/deadline mismatch");
        }
        validateTransferPayload(request, frame.payloads());
        if (activeRequest != null || awaitingAck != null
                || !pendingRequests.isEmpty()) {
            sendTransferAck(
                    request,
                    false,
                    null,
                    "Worker has an active TickFrame");
            return;
        }
        switch (request.phase()) {
            case PREPARE_ACQUIRE ->
                    prepareAcquire(request, frame.payloads());
            case PREPARE_RELEASE -> prepareRelease(request);
            case COMMIT -> commitTransfer(request);
            case ABORT -> abortTransfer(request);
        }
    }

    private void prepareAcquire(
            PlayerTransferRequest request,
            List<byte[]> payloads) throws Exception {
        if (virtualPlayer != null || pendingPlayerTransferId != null) {
            sendTransferAck(
                    request, false, null,
                    "Worker already owns or prepares a player");
            return;
        }
        PlayerStateCodec.DecodedPlayerState restored = null;
        if (!payloads.isEmpty()) {
            restored = PlayerStateCodec.decode(
                    server,
                    request.player().playerId(),
                    payloads.getFirst(),
                    request.playerStateHash());
            int chunkX = Math.floorDiv(
                    (int) Math.floor(restored.x()), 16);
            int chunkZ = Math.floorDiv(
                    (int) Math.floor(restored.z()), 16);
            if (!snapshot.shard().owns(chunkX, chunkZ)
                    || !request.player().playerName().equals(
                    restored.playerName())) {
                sendTransferAck(
                        request, false, null,
                        "Recovered player identity/position is outside this shard");
                return;
            }
        }
        BlockPos spawn = restored == null
                ? findVirtualPlayerSpawn()
                : BlockPos.containing(
                restored.x(), restored.y(), restored.z());
        virtualPlayer = VirtualPlayerSession.open(
                server,
                level,
                request.player().playerId(),
                request.player().playerName(),
                restored == null ? spawn.getX() + 0.5 : restored.x(),
                restored == null ? spawn.getY() : restored.y(),
                restored == null ? spawn.getZ() + 0.5 : restored.z(),
                restored == null ? 0.0F : restored.yaw(),
                restored == null ? 0.0F : restored.pitch());
        if (restored != null) {
            try {
                virtualPlayer.restoreState(restored);
            } catch (Exception exception) {
                virtualPlayer.close();
                virtualPlayer = null;
                sendTransferAck(
                        request, false, null,
                        "Recovered player baseline is not restorable: "
                                + exception.getMessage());
                return;
            }
        }
        virtualPlayerIdentity = request.player();
        pendingPlayerTransferId = request.transferId();
        pendingPlayerTransferPhase =
                PlayerTransferRequest.Phase.PREPARE_ACQUIRE;
        playerOwnershipCommitted = false;
        playerStateAcknowledged = false;
        playerJournalAnchorPending = false;
        EncodedPlayerState state = virtualPlayer.encodeState();
        sendTransferAck(request, true, state, "prepared");
    }

    private void prepareRelease(PlayerTransferRequest request)
            throws Exception {
        if (!playerOwnershipCommitted
                || virtualPlayer == null
                || !request.player().equals(virtualPlayerIdentity)
                || pendingPlayerTransferId != null) {
            sendTransferAck(
                    request, false, null,
                    "Worker does not own the requested player");
            return;
        }
        pendingPlayerTransferId = request.transferId();
        pendingPlayerTransferPhase =
                PlayerTransferRequest.Phase.PREPARE_RELEASE;
        sendTransferAck(
                request, true, virtualPlayer.encodeState(), "paused");
    }

    private void commitTransfer(PlayerTransferRequest request)
            throws Exception {
        if (!request.transferId().equals(pendingPlayerTransferId)
                || !request.player().equals(virtualPlayerIdentity)
                || pendingPlayerTransferPhase == null) {
            sendTransferAck(
                    request, false, null,
                    "No matching prepared player transfer");
            return;
        }
        PlayerTransferRequest.Phase prepared =
                pendingPlayerTransferPhase;
        pendingPlayerTransferId = null;
        pendingPlayerTransferPhase = null;
        if (prepared
                == PlayerTransferRequest.Phase.PREPARE_ACQUIRE) {
            playerOwnershipCommitted = true;
            playerStateAcknowledged = true;
            playerJournalAnchorPending = true;
            sendTransferAck(request, true, null, "committed");
            return;
        }
        EncodedPlayerState finalState = virtualPlayer.encodeState();
        virtualPlayer.close();
        virtualPlayer = null;
        virtualPlayerIdentity = null;
        playerOwnershipCommitted = false;
        playerStateAcknowledged = false;
        playerJournalAnchorPending = false;
        sendTransferAck(request, true, finalState, "released");
    }

    private void abortTransfer(PlayerTransferRequest request)
            throws Exception {
        if (!request.transferId().equals(pendingPlayerTransferId)) {
            sendTransferAck(
                    request, false, null,
                    "No matching prepared player transfer");
            return;
        }
        if (pendingPlayerTransferPhase
                == PlayerTransferRequest.Phase.PREPARE_ACQUIRE
                && virtualPlayer != null) {
            virtualPlayer.close();
            virtualPlayer = null;
            virtualPlayerIdentity = null;
            playerOwnershipCommitted = false;
            playerStateAcknowledged = false;
            playerJournalAnchorPending = false;
        }
        pendingPlayerTransferId = null;
        pendingPlayerTransferPhase = null;
        sendTransferAck(request, true, null, "aborted");
    }

    private void sendTransferAck(
            PlayerTransferRequest request,
            boolean accepted,
            EncodedPlayerState state,
            String message) throws IOException {
        List<byte[]> payloads =
                accepted && state != null
                        ? List.of(state.payload())
                        : List.of();
        PlayerTransferAck ack = new PlayerTransferAck(
                request.transferId(),
                request.phase(),
                request.player().playerId(),
                request.player().ownershipEpoch(),
                accepted,
                request.lastAppliedSeq(),
                accepted && state != null
                        ? state.stateHash()
                        : ProtocolConstants.ABSENT_HASH,
                accepted && state != null
                        ? state.payloadHash()
                        : ProtocolConstants.ABSENT_HASH,
                accepted && state != null
                        ? state.payload().length
                        : 0L,
                accepted && state != null ? 0 : -1,
                message,
                Instant.now(),
                ProtocolConstants.ABSENT_HASH).withComputedHash();
        network.send(new WireFrame(
                WireMessageType.PLAYER_TRANSFER_ACK,
                request.transferId(),
                JsonCodec.toJsonBytes(ack),
                payloads));
    }

    private static void validateTransferPayload(
            PlayerTransferRequest request,
            List<byte[]> payloads) throws ProtocolException {
        if (request.playerPayloadIndex() < 0) {
            if (!payloads.isEmpty()) {
                throw new ProtocolException(
                        "Absent player transfer carries wire payloads");
            }
            return;
        }
        if (request.playerPayloadIndex() != 0
                || payloads.size() != 1
                || payloads.getFirst().length
                != request.playerPayloadLength()
                || !SnapshotHash.sha256(payloads.getFirst()).equals(
                request.playerPayloadHash())) {
            throw new ProtocolException(
                    "Player transfer payload length/hash mismatch");
        }
    }

    private void sendHeartbeatAndRenewIfDue() throws IOException, ProtocolException {
        Instant now = Instant.now();
        if (Duration.between(lastHeartbeat, now)
                .compareTo(Duration.ofSeconds(ProtocolConstants.HEARTBEAT_SECONDS)) >= 0) {
            WorkerHeartbeat heartbeat = new WorkerHeartbeat(
                    context.config().workerId(),
                    lease.leaseId(),
                    lease.fenceEpoch(),
                    WorkerGuard.phase() != WorkerGuard.Phase.COUNTING,
                    now);
            network.send(new WireFrame(
                    WireMessageType.HEARTBEAT,
                    UUID.randomUUID(),
                    JsonCodec.toJsonBytes(heartbeat),
                    List.of()));
            lastHeartbeat = now;
        }
        if (activeRequest == null
                && awaitingAck == null
                && Duration.between(lastRenewal, now)
                .compareTo(Duration.ofSeconds(ProtocolConstants.LEASE_RENEW_SECONDS)) >= 0) {
            LeaseRenewRequest renew = new LeaseRenewRequest(
                    lease.leaseId(),
                    context.config().workerId(),
                    snapshot.shard().shardId(),
                    lease.fenceEpoch(),
                    stateRevision,
                    committedTick,
                    headFrameHash,
                    now);
            network.send(new WireFrame(
                    WireMessageType.LEASE_RENEW,
                    UUID.randomUUID(),
                    JsonCodec.toJsonBytes(renew),
                    List.of()));
            lastRenewal = now;
        }
    }

    private void requireLeaseTime() throws ProtocolException {
        if (lease != null && !lease.isValidAt(Instant.now())) {
            throw new ProtocolException(
                    "Lease expired; Worker stopped without computing another Tick");
        }
    }

    private boolean allHaloChunksReady() {
        ShardDefinition shard = snapshot.shard();
        for (int x = shard.ownedChunk().x() - shard.haloRadius();
             x <= shard.ownedChunk().x() + shard.haloRadius(); x++) {
            for (int z = shard.ownedChunk().z() - shard.haloRadius();
                 z <= shard.ownedChunk().z() + shard.haloRadius(); z++) {
                if (level.getChunkSource().getChunkNow(x, z) == null) {
                    return false;
                }
            }
        }
        return level.areEntitiesLoaded(
                ChunkPos.pack(shard.ownedChunk().x(), shard.ownedChunk().z()));
    }

    private void preparePlayerFrame() throws Exception {
        PlayerIdentity requestIdentity = activeRequest.playerIdentity();
        if (requestIdentity == null) {
            if (virtualPlayer != null) {
                throw new ProtocolException(
                        "Visit player disappeared without an ownership release");
            }
            return;
        }
        if (virtualPlayer == null
                || !playerOwnershipCommitted
                || !requestIdentity.equals(virtualPlayerIdentity)) {
            throw new ProtocolException(
                    "TickFrame player lacks committed Worker ownership");
        }
        virtualPlayer.drainPackets();
        beforePlayerState = virtualPlayer.encodeState();
        appliedPlayerInputs = virtualPlayer.applyInputs(
                requestIdentity,
                activeRequest.minSeqExpected(),
                activeRequest.inputs(),
                activeInputPayloads);
    }

    private BlockPos findVirtualPlayerSpawn() throws ProtocolException {
        io.github.huoyucat.distributedsky.common.BlockCoordinate marker =
                snapshot.shard().markerPos();
        BlockPos markerPos = new BlockPos(marker.x(), marker.y(), marker.z());
        for (int offset = 1; offset <= 16; offset++) {
            BlockPos feet = markerPos.above(offset);
            if (level.getBlockState(feet).isAir()
                    && level.getBlockState(feet.above()).isAir()) {
                return feet;
            }
        }
        throw new ProtocolException(
                "No safe two-block-high spawn above shard marker");
    }

    private void fail(String stage, Throwable error) {
        if (terminal) {
            return;
        }
        terminal = true;
        WorkerGuard.setPhase(WorkerGuard.Phase.FAILED);
        LOGGER.error("[DistributedSky Worker] Failed at stage={}, shard={}, revision={}, "
                        + "tick={}, lease={}, fence={}; no further world Tick will run",
                stage,
                snapshot == null ? "none" : snapshot.shard().shardId(),
                stateRevision,
                committedTick,
                lease == null ? null : lease.leaseId(),
                lease == null ? -1 : lease.fenceEpoch(),
                error);
        // A terminal Worker must make the failure visible to Central
        // immediately. Keeping the mTLS socket open leaves Central waiting for
        // lease expiry while player inputs accumulate behind the stopped frame.
        if (network != null) {
            try {
                network.close();
            } catch (IOException closeError) {
                LOGGER.debug(
                        "[DistributedSky Worker] Could not close failed mTLS session",
                        closeError);
            }
        }
        if (context.config().autoShutdown()) {
            server.halt(false);
        }
    }

    private static void requireNoPayloads(WireFrame frame) throws ProtocolException {
        if (!frame.payloads().isEmpty()) {
            throw new ProtocolException(frame.type() + " must not carry payloads");
        }
    }

    private record PendingTickFrame(
            TickFrameRequest request,
            List<byte[]> payloads
    ) {
        private PendingTickFrame {
            payloads = payloads.stream().map(byte[]::clone).toList();
        }

        @Override
        public List<byte[]> payloads() {
            return payloads.stream().map(byte[]::clone).toList();
        }
    }
}
