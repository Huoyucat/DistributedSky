package io.github.huoyucat.distributedsky.central;

import io.github.huoyucat.distributedsky.common.BuildFingerprint;
import io.github.huoyucat.distributedsky.common.CentralHelloAck;
import io.github.huoyucat.distributedsky.common.JsonCodec;
import io.github.huoyucat.distributedsky.common.ProtocolConstants;
import io.github.huoyucat.distributedsky.common.ProtocolError;
import io.github.huoyucat.distributedsky.common.ProtocolException;
import io.github.huoyucat.distributedsky.common.TlsContextFactory;
import io.github.huoyucat.distributedsky.common.WireFrame;
import io.github.huoyucat.distributedsky.common.WireFrameCodec;
import io.github.huoyucat.distributedsky.common.WireMessageType;
import io.github.huoyucat.distributedsky.common.WorkerHello;
import org.slf4j.Logger;

import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSession;
import javax.net.ssl.SSLSocket;
import java.io.EOFException;
import java.io.IOException;
import java.net.InetAddress;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public final class CentralNetworkServer implements AutoCloseable {
    private static final Set<String> HELLO_FIELDS = Set.of(
            "protocolVersion", "workerId", "minecraftVersion", "modVersion",
            "buildFingerprint", "connectedAt");
    private static final Logger LOGGER = DistributedSkyCentral.LOGGER;

    private final SSLServerSocket serverSocket;
    private final Handler handler;
    private final Map<String, WorkerSession> sessions = new ConcurrentHashMap<>();
    private final ExecutorService connections = Executors.newVirtualThreadPerTaskExecutor();
    private final AtomicBoolean closed = new AtomicBoolean();

    private CentralNetworkServer(SSLServerSocket serverSocket, Handler handler) {
        this.serverSocket = serverSocket;
        this.handler = handler;
    }

    public static CentralNetworkServer start(
            CentralConfig config,
            CentralPaths paths,
            Handler handler
    ) throws IOException, ProtocolException {
        var context = TlsContextFactory.create(
                config.resolve(paths.gameDirectory(), config.keyStorePath()),
                config.keyStorePasswordEnv(),
                config.resolve(paths.gameDirectory(), config.trustStorePath()),
                config.trustStorePasswordEnv());
        SSLServerSocket socket = (SSLServerSocket) context.getServerSocketFactory()
                .createServerSocket(
                        config.listenPort(),
                        50,
                        InetAddress.getByName(config.listenHost()));
        socket.setNeedClientAuth(true);
        socket.setEnabledProtocols(new String[]{"TLSv1.3"});
        CentralNetworkServer server = new CentralNetworkServer(socket, handler);
        server.connections.submit(server::acceptLoop);
        LOGGER.info("[DistributedSky Central] mTLS endpoint listening on {}:{}",
                config.listenHost(), config.listenPort());
        return server;
    }

    public Optional<WorkerSession> session(String workerId) {
        WorkerSession session = sessions.get(workerId);
        return session == null || session.isClosed() ? Optional.empty() : Optional.of(session);
    }

    public Set<String> connectedWorkers() {
        return Set.copyOf(sessions.keySet());
    }

    private void acceptLoop() {
        while (!closed.get()) {
            try {
                SSLSocket socket = (SSLSocket) serverSocket.accept();
                socket.setEnabledProtocols(new String[]{"TLSv1.3"});
                connections.submit(() -> handle(socket));
            } catch (IOException exception) {
                if (!closed.get()) {
                    LOGGER.error("[DistributedSky Central] Worker accept failed", exception);
                }
            }
        }
    }

    private void handle(SSLSocket socket) {
        WorkerSession worker = null;
        try (socket) {
            socket.startHandshake();
            WireFrame first = WireFrameCodec.read(socket.getInputStream());
            if (first.type() != WireMessageType.HELLO || !first.payloads().isEmpty()) {
                throw new ProtocolException("First Worker frame must be HELLO");
            }
            WorkerHello hello = JsonCodec.fromJsonStrict(
                    first.metadata(), WorkerHello.class, HELLO_FIELDS);
            validateHello(socket.getSession(), hello);
            worker = new WorkerSession(hello.workerId(), socket);
            WorkerSession previous = sessions.putIfAbsent(hello.workerId(), worker);
            if (previous != null && !previous.isClosed()) {
                throw new ProtocolException(
                        "Worker is already connected: " + hello.workerId());
            }
            sessions.put(hello.workerId(), worker);
            CentralHelloAck ack = handler.onHello(worker, hello);
            worker.send(new WireFrame(
                    WireMessageType.HELLO_ACK,
                    first.correlationId(),
                    JsonCodec.toJsonBytes(ack),
                    List.of()));
            while (!closed.get() && !socket.isClosed()) {
                WireFrame frame = WireFrameCodec.read(socket.getInputStream());
                handler.onFrame(worker, frame);
            }
        } catch (EOFException ignored) {
            LOGGER.info("[DistributedSky Central] Worker disconnected: {}",
                    worker == null ? socket.getRemoteSocketAddress() : worker.workerId());
        } catch (Exception exception) {
            LOGGER.error("[DistributedSky Central] Worker connection rejected/failed: {}",
                    socket.getRemoteSocketAddress(), exception);
            if (worker != null && !worker.isClosed()) {
                try {
                    worker.send(new WireFrame(
                            WireMessageType.ERROR,
                            UUID.randomUUID(),
                            JsonCodec.toJsonBytes(new ProtocolError(
                                    "CONNECTION_FAILED",
                                    exception.getMessage() == null
                                            ? exception.getClass().getSimpleName()
                                            : exception.getMessage(),
                                    true,
                                    Instant.now())),
                            List.of()));
                } catch (IOException ignored) {
                    // Socket is already failing.
                }
            }
        } finally {
            if (worker != null) {
                sessions.remove(worker.workerId(), worker);
                handler.onDisconnect(worker);
            }
        }
    }

    private static void validateHello(SSLSession session, WorkerHello hello)
            throws Exception {
        if (!"26.2".equals(hello.minecraftVersion())
                || !ProtocolConstants.VERSION.equals(hello.modVersion())
                || !BuildFingerprint.current().equals(hello.buildFingerprint())) {
            throw new ProtocolException("Worker build fingerprint/version mismatch");
        }
        Certificate[] certificates = session.getPeerCertificates();
        if (certificates.length == 0 || !(certificates[0] instanceof X509Certificate leaf)) {
            throw new ProtocolException("Worker did not present an X.509 certificate");
        }
        if (!sanMatches(leaf, hello.workerId())) {
            throw new ProtocolException(
                    "Certificate SAN does not match workerId " + hello.workerId());
        }
    }

    private static boolean sanMatches(X509Certificate certificate, String workerId)
            throws Exception {
        Collection<List<?>> names = certificate.getSubjectAlternativeNames();
        if (names == null) {
            return false;
        }
        Set<String> accepted = Set.of(
                workerId,
                "dsky-worker:" + workerId,
                "urn:distributed-sky:worker:" + workerId);
        for (List<?> name : names) {
            if (name.size() >= 2 && name.get(1) instanceof String value
                    && accepted.contains(value)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public void close() throws IOException {
        if (closed.compareAndSet(false, true)) {
            serverSocket.close();
            for (WorkerSession session : sessions.values()) {
                session.close();
            }
            sessions.clear();
            connections.close();
        }
    }

    public interface Handler {
        CentralHelloAck onHello(WorkerSession session, WorkerHello hello)
                throws ProtocolException;

        void onFrame(WorkerSession session, WireFrame frame);

        void onDisconnect(WorkerSession session);
    }
}
