package io.github.huoyucat.distributedsky.lantest;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.SharedConstants;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.Connection;
import net.minecraft.network.ConnectionProtocol;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.network.PacketListener;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.BundlePacket;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.common.ClientboundDisconnectPacket;
import net.minecraft.network.protocol.common.ClientboundKeepAlivePacket;
import net.minecraft.network.protocol.common.ClientboundPingPacket;
import net.minecraft.network.protocol.common.ClientboundResourcePackPushPacket;
import net.minecraft.network.protocol.common.ServerboundClientInformationPacket;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.ServerboundKeepAlivePacket;
import net.minecraft.network.protocol.common.ServerboundPongPacket;
import net.minecraft.network.protocol.common.ServerboundResourcePackPacket;
import net.minecraft.network.protocol.common.custom.BrandPayload;
import net.minecraft.network.protocol.configuration.ClientConfigurationPacketListener;
import net.minecraft.network.protocol.configuration.ClientboundCodeOfConductPacket;
import net.minecraft.network.protocol.configuration.ClientboundFinishConfigurationPacket;
import net.minecraft.network.protocol.configuration.ClientboundSelectKnownPacks;
import net.minecraft.network.protocol.configuration.ConfigurationProtocols;
import net.minecraft.network.protocol.configuration.ServerboundAcceptCodeOfConductPacket;
import net.minecraft.network.protocol.configuration.ServerboundFinishConfigurationPacket;
import net.minecraft.network.protocol.configuration.ServerboundSelectKnownPacks;
import net.minecraft.network.protocol.cookie.ClientboundCookieRequestPacket;
import net.minecraft.network.protocol.cookie.ServerboundCookieResponsePacket;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundBundlePacket;
import net.minecraft.network.protocol.game.ClientboundLoginPacket;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket;
import net.minecraft.network.protocol.game.GameProtocols;
import net.minecraft.network.protocol.game.ServerboundAcceptTeleportationPacket;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket;
import net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket;
import net.minecraft.network.protocol.game.ServerboundSetCreativeModeSlotPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket;
import net.minecraft.network.protocol.login.ClientLoginPacketListener;
import net.minecraft.network.protocol.login.ClientboundCustomQueryPacket;
import net.minecraft.network.protocol.login.ClientboundLoginCompressionPacket;
import net.minecraft.network.protocol.login.ClientboundLoginDisconnectPacket;
import net.minecraft.network.protocol.login.ClientboundLoginFinishedPacket;
import net.minecraft.network.protocol.login.LoginProtocols;
import net.minecraft.network.protocol.login.ServerboundCustomQueryAnswerPacket;
import net.minecraft.network.protocol.login.ServerboundHelloPacket;
import net.minecraft.network.protocol.login.ServerboundLoginAcknowledgedPacket;
import net.minecraft.network.protocol.login.custom.DiscardedQueryAnswerPayload;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.network.EventLoopGroupHolder;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.PositionMoveRotation;
import net.minecraft.world.entity.Relative;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Test-only, original-protocol client. It runs without Minecraft client,
 * rendering, GLFW, Fabric client entrypoints, or a client mod. The class is
 * packaged only in the lanTest classifier JAR and never in Central's product
 * artifact.
 */
public final class DistributedSkyLanTestDriver implements ModInitializer {
    private static final Logger LOGGER =
            LoggerFactory.getLogger("DistributedSky LAN Test");
    private static final AtomicBoolean RUNNING = new AtomicBoolean();

    @Override
    public void onInitialize() {
        CommandRegistrationCallback.EVENT.register(
                (dispatcher, registryAccess, environment) ->
                        dispatcher.register(Commands.literal("dskylan")
                                .requires(Commands.hasPermission(
                                        Commands.LEVEL_OWNERS))
                                .then(Commands.literal("connect")
                                        .then(Commands.argument(
                                                        "port",
                                                        IntegerArgumentType
                                                                .integer(
                                                                        1,
                                                                        65535))
                                                .executes(context -> {
                                                    if (!RUNNING
                                                            .compareAndSet(
                                                                    false,
                                                                    true)) {
                                                        return 0;
                                                    }
                                                    MinecraftServer server =
                                                            context.getSource()
                                                                    .getServer();
                                                    int port =
                                                            IntegerArgumentType
                                                                    .getInteger(
                                                                            context,
                                                                            "port");
                                                    Thread thread = new Thread(
                                                            new ProtocolClient(
                                                                    server,
                                                                    port),
                                                            "Dsky-LAN-Protocol-Client");
                                                    thread.setDaemon(true);
                                                    thread.start();
                                                    LOGGER.info(
                                                            "DSKY_LAN_CONNECTING port={}",
                                                            port);
                                                    return 1;
                                                })))
                                .then(Commands.literal("connect3")
                                        .then(Commands.argument(
                                                        "port",
                                                        IntegerArgumentType
                                                                .integer(
                                                                        1,
                                                                        65535))
                                                .executes(context -> {
                                                    if (!RUNNING
                                                            .compareAndSet(
                                                                    false,
                                                                    true)) {
                                                        return 0;
                                                    }
                                                    MinecraftServer server =
                                                            context.getSource()
                                                                    .getServer();
                                                    int port =
                                                            IntegerArgumentType
                                                                    .getInteger(
                                                                            context,
                                                                            "port");
                                                    Thread thread = new Thread(
                                                            new MultiClientSuite(
                                                                    server,
                                                                    port),
                                                            "Dsky-LAN-3-Client-Suite");
                                                    thread.setDaemon(true);
                                                    thread.start();
                                                    LOGGER.info(
                                                            "DSKY_LAN_CONNECTING_THREE port={}",
                                                            port);
                                                    return 1;
                                                })))));
    }

    private enum Stage {
        CONNECTING,
        WAITING_A_POSITION,
        WAITING_A_BLOCK,
        WAITING_SWITCH,
        WAITING_B_BLOCK,
        SUCCESS,
        FAILED
    }

    private record IslandTarget(
            String shardId,
            BlockPos marker,
            BlockPos target
    ) {
    }

    private static final class MultiClientSuite implements Runnable {
        private final MinecraftServer server;
        private final int port;

        private MultiClientSuite(MinecraftServer server, int port) {
            this.server = server;
            this.port = port;
        }

        @Override
        public void run() {
            List<ProtocolClient> clients = new ArrayList<>();
            List<Thread> threads = new ArrayList<>();
            try {
                for (int index = 0; index < 3; index++) {
                    ProtocolClient client = ProtocolClient.multi(
                            server, port, "DskyLan" + (char) ('A' + index));
                    Thread thread = new Thread(
                            client,
                            "Dsky-LAN-Multi-" + index);
                    clients.add(client);
                    threads.add(thread);
                    thread.setDaemon(true);
                    thread.start();
                }
                long deadline = System.nanoTime()
                        + Duration.ofSeconds(60).toNanos();
                while (System.nanoTime() < deadline
                        && clients.stream().anyMatch(
                        client -> !client.success())) {
                    Thread.sleep(25L);
                }
                for (ProtocolClient client : clients) {
                    if (!client.success()) {
                        throw new IllegalStateException(
                                "client did not occupy an island: "
                                        + client.playerName());
                    }
                }
                ProtocolClient rejected = ProtocolClient.expectRejected(
                        server, port, "DskyLanOverflow");
                Thread rejectedThread = new Thread(
                        rejected,
                        "Dsky-LAN-Overflow");
                rejectedThread.setDaemon(true);
                rejectedThread.start();
                rejectedThread.join(Duration.ofSeconds(20).toMillis());
                if (!rejected.success()) {
                    throw new IllegalStateException(
                            "fourth client was not rejected by Central");
                }
                LOGGER.info(
                        "DSKY_LAN_THREE_CLIENTS_SUCCESS three occupied shards and fourth rejected");
            } catch (Throwable throwable) {
                LOGGER.error("DSKY_LAN_THREE_CLIENTS_FAILED", throwable);
            } finally {
                clients.forEach(ProtocolClient::release);
                for (Thread thread : threads) {
                    try {
                        thread.join(Duration.ofSeconds(5).toMillis());
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                    }
                }
                RUNNING.set(false);
            }
        }
    }

    private static final class ProtocolClient
            implements Runnable, InvocationHandler {
        private static final String PLAYER_NAME = "DskyLan";
        private static final Duration TIMEOUT = Duration.ofSeconds(45);
        private static final BlockPos MARKER_A = new BlockPos(1, 100, 1);
        private static final BlockPos TARGET_A = new BlockPos(2, 100, 1);
        private static final BlockPos MARKER_B = new BlockPos(81, 100, 1);
        private static final BlockPos TARGET_B = new BlockPos(82, 100, 1);
        private static final BlockPos MARKER_C = new BlockPos(161, 100, 1);
        private static final BlockPos TARGET_C = new BlockPos(162, 100, 1);
        private static final Map<Integer, IslandTarget> ISLANDS = Map.of(
                0, new IslandTarget("shard-a", MARKER_A, TARGET_A),
                5, new IslandTarget("shard-b", MARKER_B, TARGET_B),
                10, new IslandTarget("shard-c", MARKER_C, TARGET_C));

        private final MinecraftServer server;
        private final int port;
        private final String playerName;
        private final boolean switchAfterFirstPlacement;
        private final boolean holdOnSuccess;
        private final boolean expectRejected;
        private final boolean manageRunning;
        private final Object stateLock = new Object();
        private volatile Connection connection;
        private volatile PacketListener activeProxy;
        private volatile ConnectionProtocol protocol =
                ConnectionProtocol.LOGIN;
        private volatile Stage stage = Stage.CONNECTING;
        private volatile PositionMoveRotation position =
                new PositionMoveRotation(
                        Vec3.ZERO, Vec3.ZERO, 0.0F, 0.0F);
        private volatile long actAfterNanos;
        private volatile String failure;
        private volatile IslandTarget currentTarget;
        private volatile AtomicBoolean release = new AtomicBoolean();
        private int sequence;

        private ProtocolClient(MinecraftServer server, int port) {
            this(server, port, PLAYER_NAME, true, false, false, true);
        }

        private ProtocolClient(
                MinecraftServer server,
                int port,
                String playerName,
                boolean switchAfterFirstPlacement,
                boolean holdOnSuccess,
                boolean expectRejected,
                boolean manageRunning) {
            this.server = server;
            this.port = port;
            this.playerName = playerName;
            this.switchAfterFirstPlacement = switchAfterFirstPlacement;
            this.holdOnSuccess = holdOnSuccess;
            this.expectRejected = expectRejected;
            this.manageRunning = manageRunning;
        }

        private static ProtocolClient multi(
                MinecraftServer server, int port, String playerName) {
            return new ProtocolClient(
                    server, port, playerName, false, true, false, false);
        }

        private static ProtocolClient expectRejected(
                MinecraftServer server, int port, String playerName) {
            return new ProtocolClient(
                    server, port, playerName, false, false, true, false);
        }

        private String playerName() {
            return playerName;
        }

        private boolean success() {
            return stage == Stage.SUCCESS;
        }

        private void release() {
            release.set(true);
            Connection current = connection;
            if (current != null && current.isConnected()) {
                current.disconnect(
                        net.minecraft.network.chat.Component.literal(
                                "DistributedSky LAN multi test complete"));
            }
        }

        @Override
        public void run() {
            long deadline = System.nanoTime() + TIMEOUT.toNanos();
            try {
                connection = new Connection(PacketFlow.CLIENTBOUND);
                Connection.connect(
                                new InetSocketAddress("127.0.0.1", port),
                                EventLoopGroupHolder.remote(false),
                                connection)
                        .syncUninterruptibly();
                ClientLoginPacketListener login =
                        proxy(ClientLoginPacketListener.class);
                activeProxy = login;
                connection.initiateServerboundPlayConnection(
                        "127.0.0.1",
                        port,
                        LoginProtocols.SERVERBOUND,
                        LoginProtocols.CLIENTBOUND,
                        login,
                        false);
                UUID offlineId = UUID.nameUUIDFromBytes(
                        ("OfflinePlayer:" + playerName)
                                .getBytes(StandardCharsets.UTF_8));
                connection.send(new ServerboundHelloPacket(
                        playerName, offlineId));

                while (System.nanoTime() < deadline
                        && stage != Stage.SUCCESS
                        && stage != Stage.FAILED) {
                    connection.tick();
                    maybeAct();
                    Thread.sleep(10L);
                }
                if (stage != Stage.SUCCESS && stage != Stage.FAILED) {
                    fail("timeout/disconnect at stage " + stage);
                }
                while (stage == Stage.SUCCESS
                        && holdOnSuccess
                        && !release.get()
                        && System.nanoTime() < deadline) {
                    connection.tick();
                    Thread.sleep(10L);
                }
            } catch (Throwable throwable) {
                fail(throwable.toString());
                LOGGER.error("DSKY_LAN client failed", throwable);
            } finally {
                Connection current = connection;
                if (current != null && current.isConnected()) {
                    current.disconnect(
                            net.minecraft.network.chat.Component.literal(
                                    "DistributedSky LAN test complete"));
                }
                if (stage == Stage.SUCCESS) {
                    LOGGER.info(
                            switchAfterFirstPlacement
                                    ? "DSKY_LAN_SUCCESS original protocol login, "
                                    + "Worker placement, mirror update and "
                                    + "/island visit all passed"
                                    : "DSKY_LAN_CLIENT_SUCCESS " + playerName);
                } else {
                    LOGGER.error("DSKY_LAN_FAILED {}", failure);
                }
                if (manageRunning) {
                    RUNNING.set(false);
                }
            }
        }

        @Override
        public Object invoke(
                Object proxy, Method method, Object[] arguments)
                throws Throwable {
            String name = method.getName();
            if (method.getDeclaringClass() == Object.class) {
                return switch (name) {
                    case "toString" -> "DistributedSkyLanProxy[" + protocol + "]";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == arguments[0];
                    default -> null;
                };
            }
            return switch (name) {
                case "flow" -> PacketFlow.CLIENTBOUND;
                case "protocol" -> protocol;
                case "isAcceptingMessages" -> stage != Stage.FAILED;
                case "shouldHandleMessage" -> true;
                case "createDisconnectionInfo" ->
                        new DisconnectionDetails(
                                (net.minecraft.network.chat.Component)
                                        arguments[0]);
                case "onPacketError",
                     "fillCrashReport",
                     "fillListenerSpecificCrashDetails" -> null;
                case "onDisconnect" -> {
                    DisconnectionDetails details =
                            (DisconnectionDetails) arguments[0];
                    if (expectRejected && stage != Stage.SUCCESS) {
                        stage = Stage.SUCCESS;
                        LOGGER.info(
                                "DSKY_LAN_REJECTED fourth client: {}",
                                details.reason().getString());
                    } else if (stage != Stage.SUCCESS) {
                        fail("disconnect: "
                                + details.reason().getString());
                    }
                    yield null;
                }
                case "handleCompression" -> {
                    ClientboundLoginCompressionPacket packet =
                            (ClientboundLoginCompressionPacket) arguments[0];
                    connection.setupCompression(
                            packet.getCompressionThreshold(), false);
                    yield null;
                }
                case "handleCustomQuery" -> {
                    ClientboundCustomQueryPacket packet =
                            (ClientboundCustomQueryPacket) arguments[0];
                    connection.send(
                            new ServerboundCustomQueryAnswerPacket(
                                    packet.transactionId(),
                                    DiscardedQueryAnswerPayload.INSTANCE));
                    yield null;
                }
                case "handleLoginFinished" -> {
                    loginFinished(
                            (ClientboundLoginFinishedPacket) arguments[0]);
                    yield null;
                }
                case "handleConfigurationFinished" -> {
                    configurationFinished();
                    yield null;
                }
                case "handleSelectKnownPacks" -> {
                    ClientboundSelectKnownPacks packet =
                            (ClientboundSelectKnownPacks) arguments[0];
                    connection.send(new ServerboundSelectKnownPacks(
                            packet.knownPacks()));
                    yield null;
                }
                case "handleCodeOfConduct" -> {
                    if (arguments[0]
                            instanceof ClientboundCodeOfConductPacket) {
                        connection.send(
                                ServerboundAcceptCodeOfConductPacket.INSTANCE);
                    }
                    yield null;
                }
                case "handleRequestCookie" -> {
                    ClientboundCookieRequestPacket packet =
                            (ClientboundCookieRequestPacket) arguments[0];
                    connection.send(new ServerboundCookieResponsePacket(
                            packet.key(), null));
                    yield null;
                }
                case "handleKeepAlive" -> {
                    ClientboundKeepAlivePacket packet =
                            (ClientboundKeepAlivePacket) arguments[0];
                    connection.send(
                            new ServerboundKeepAlivePacket(packet.getId()));
                    yield null;
                }
                case "handlePing" -> {
                    ClientboundPingPacket packet =
                            (ClientboundPingPacket) arguments[0];
                    connection.send(
                            new ServerboundPongPacket(packet.getId()));
                    yield null;
                }
                case "handleResourcePackPush" -> {
                    ClientboundResourcePackPushPacket packet =
                            (ClientboundResourcePackPushPacket) arguments[0];
                    connection.send(new ServerboundResourcePackPacket(
                            packet.id(),
                            ServerboundResourcePackPacket.Action.DECLINED));
                    yield null;
                }
                case "handleLogin" -> {
                    if (arguments[0] instanceof ClientboundLoginPacket) {
                        if (expectRejected) {
                            fail("fourth client unexpectedly reached play");
                            yield null;
                        }
                        connection.send(new ServerboundPlayerLoadedPacket());
                        stage = Stage.WAITING_A_POSITION;
                    }
                    yield null;
                }
                case "handleMovePlayer" -> {
                    position(
                            (ClientboundPlayerPositionPacket) arguments[0]);
                    yield null;
                }
                case "handleBlockUpdate" -> {
                    blockUpdate(
                            ((ClientboundBlockUpdatePacket) arguments[0])
                                    .getPos(),
                            ((ClientboundBlockUpdatePacket) arguments[0])
                                    .getBlockState());
                    yield null;
                }
                case "handleChunkBlocksUpdate" -> {
                    ClientboundSectionBlocksUpdatePacket packet =
                            (ClientboundSectionBlocksUpdatePacket)
                                    arguments[0];
                    packet.runUpdates(this::blockUpdate);
                    yield null;
                }
                case "handleBundlePacket" -> {
                    ClientboundBundlePacket bundle =
                            (ClientboundBundlePacket) arguments[0];
                    handleBundle(bundle);
                    yield null;
                }
                case "handleDisconnect" -> {
                    if (arguments[0]
                            instanceof ClientboundLoginDisconnectPacket packet) {
                        if (expectRejected) {
                            stage = Stage.SUCCESS;
                            LOGGER.info(
                                    "DSKY_LAN_REJECTED fourth client: {}",
                                    packet.reason().getString());
                        } else {
                            fail("login disconnect: "
                                    + packet.reason().getString());
                        }
                    } else if (arguments[0]
                            instanceof ClientboundDisconnectPacket packet) {
                        if (expectRejected) {
                            stage = Stage.SUCCESS;
                            LOGGER.info(
                                    "DSKY_LAN_REJECTED fourth client: {}",
                                    packet.reason().getString());
                        } else {
                            fail("disconnect: "
                                    + packet.reason().getString());
                        }
                    }
                    yield null;
                }
                default -> null;
            };
        }

        private void loginFinished(
                ClientboundLoginFinishedPacket packet) {
            protocol = ConnectionProtocol.CONFIGURATION;
            ClientConfigurationPacketListener configuration =
                    proxy(ClientConfigurationPacketListener.class);
            activeProxy = configuration;
            connection.setupInboundProtocol(
                    ConfigurationProtocols.CLIENTBOUND,
                    configuration);
            connection.send(ServerboundLoginAcknowledgedPacket.INSTANCE);
            connection.setupOutboundProtocol(
                    ConfigurationProtocols.SERVERBOUND);
            connection.send(new ServerboundCustomPayloadPacket(
                    new BrandPayload("vanilla")));
            connection.send(new ServerboundClientInformationPacket(
                    ClientInformation.createDefault()));
        }

        private void configurationFinished() {
            protocol = ConnectionProtocol.PLAY;
            ClientGamePacketListener play =
                    proxy(ClientGamePacketListener.class);
            activeProxy = play;
            ProtocolInfo<ClientGamePacketListener> inbound =
                    GameProtocols.CLIENTBOUND_TEMPLATE.bind(
                            RegistryFriendlyByteBuf.decorator(
                                    server.registryAccess()));
            connection.setupInboundProtocol(inbound, play);
            connection.send(
                    ServerboundFinishConfigurationPacket.INSTANCE);
            connection.setupOutboundProtocol(
                    GameProtocols.SERVERBOUND_TEMPLATE.bind(
                            RegistryFriendlyByteBuf.decorator(
                                    server.registryAccess()),
                            () -> true));
        }

        @SuppressWarnings("unchecked")
        private <T extends PacketListener> T proxy(Class<T> type) {
            return (T) Proxy.newProxyInstance(
                    type.getClassLoader(),
                    new Class<?>[]{type},
                    this);
        }

        @SuppressWarnings({"rawtypes", "unchecked"})
        private void handleBundle(BundlePacket bundle) {
            for (Object value : bundle.subPackets()) {
                ((Packet) value).handle(activeProxy);
            }
        }

        private void position(ClientboundPlayerPositionPacket packet) {
            PositionMoveRotation current = position;
            PositionMoveRotation absolute =
                    PositionMoveRotation.calculateAbsolute(
                            current,
                            packet.change(),
                            packet.relatives());
            position = absolute;
            connection.send(new ServerboundAcceptTeleportationPacket(
                    packet.id()));
            connection.send(new ServerboundMovePlayerPacket.PosRot(
                    absolute.position(),
                    absolute.yRot(),
                    absolute.xRot(),
                    true,
                    false));
            int chunkX = Math.floorDiv(
                    (int) Math.floor(absolute.position().x()), 16);
            if (stage == Stage.WAITING_A_POSITION
                    && ISLANDS.containsKey(chunkX)) {
                currentTarget = ISLANDS.get(chunkX);
                actAfterNanos =
                        System.nanoTime()
                                + Duration.ofMillis(300).toNanos();
            } else if (stage == Stage.WAITING_SWITCH && chunkX == 5) {
                stage = Stage.WAITING_B_BLOCK;
                actAfterNanos =
                        System.nanoTime()
                                + Duration.ofMillis(300).toNanos();
                LOGGER.info("DSKY_LAN_VISITED shard-b");
            }
        }

        private void maybeAct() {
            long scheduled = actAfterNanos;
            if (scheduled == 0L || System.nanoTime() < scheduled) {
                return;
            }
            synchronized (stateLock) {
                if (actAfterNanos == 0L
                        || System.nanoTime() < actAfterNanos) {
                    return;
                }
                actAfterNanos = 0L;
                if (stage == Stage.WAITING_A_POSITION) {
                    stage = Stage.WAITING_A_BLOCK;
                    sendPlacement(currentTarget.marker());
                } else if (stage == Stage.WAITING_B_BLOCK) {
                    currentTarget = ISLANDS.get(5);
                    sendPlacement(currentTarget.marker());
                }
            }
        }

        private void sendPlacement(BlockPos marker) {
            PositionMoveRotation current = position;
            connection.send(new ServerboundMovePlayerPacket.PosRot(
                    current.position().add(0.1D, 0.0D, 0.0D),
                    current.yRot(),
                    current.xRot(),
                    true,
                    false));
            connection.send(new ServerboundSetCreativeModeSlotPacket(
                    36,
                    new ItemStack(
                            switchAfterFirstPlacement
                                    ? Items.STONE
                                    : Items.GOLD_BLOCK,
                            16)));
            connection.send(new ServerboundSetCarriedItemPacket(0));
            int actionSequence = ++sequence;
            connection.send(new ServerboundUseItemOnPacket(
                    InteractionHand.MAIN_HAND,
                    new BlockHitResult(
                            new Vec3(
                                    marker.getX() + 0.99D,
                                    marker.getY() + 0.5D,
                                    marker.getZ() + 0.5D),
                            Direction.EAST,
                            marker,
                            false),
                    actionSequence));
        }

        private void blockUpdate(
                BlockPos position,
                net.minecraft.world.level.block.state.BlockState state) {
            synchronized (stateLock) {
                if (stage == Stage.WAITING_A_BLOCK
                        && currentTarget != null
                        && position.equals(currentTarget.target())
                        && state.is(switchAfterFirstPlacement
                        ? Blocks.STONE : Blocks.GOLD_BLOCK)) {
                    if (switchAfterFirstPlacement) {
                        stage = Stage.WAITING_SWITCH;
                        LOGGER.info(
                                "DSKY_LAN_STAGE_A Worker placement mirrored");
                    } else {
                        stage = Stage.SUCCESS;
                        LOGGER.info(
                                "DSKY_LAN_OCCUPIED {} {}",
                                playerName,
                                currentTarget.shardId());
                    }
                } else if (stage == Stage.WAITING_B_BLOCK
                        && position.equals(TARGET_B)
                        && state.is(Blocks.STONE)) {
                    stage = Stage.SUCCESS;
                }
            }
        }

        private void fail(String message) {
            if (stage == Stage.SUCCESS || stage == Stage.FAILED) {
                return;
            }
            failure = message;
            stage = Stage.FAILED;
        }
    }
}
