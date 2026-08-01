package io.github.huoyucat.distributedsky.worker;

import io.github.huoyucat.distributedsky.common.BuildFingerprint;
import io.github.huoyucat.distributedsky.common.CentralHelloAck;
import io.github.huoyucat.distributedsky.common.JsonCodec;
import io.github.huoyucat.distributedsky.common.LeaseGrant;
import io.github.huoyucat.distributedsky.common.ProtocolConstants;
import io.github.huoyucat.distributedsky.common.ProtocolError;
import io.github.huoyucat.distributedsky.common.ProtocolException;
import io.github.huoyucat.distributedsky.common.SnapshotManifestV2;
import io.github.huoyucat.distributedsky.common.SnapshotV2Validator;
import io.github.huoyucat.distributedsky.common.TlsContextFactory;
import io.github.huoyucat.distributedsky.common.WireFrame;
import io.github.huoyucat.distributedsky.common.WireFrameCodec;
import io.github.huoyucat.distributedsky.common.WireMessageType;
import io.github.huoyucat.distributedsky.common.WorkerHello;

import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

public final class WorkerNetworkClient implements AutoCloseable {
    private static final Set<String> ACK_FIELDS = Set.of(
            "protocolVersion", "worldId", "buildFingerprint",
            "frameTicks", "haloRadius", "acceptedAt");
    private static final Set<String> SNAPSHOT_FIELDS = Set.of(
            "protocolVersion", "snapshotId", "snapshotGeneration", "shard",
            "stateRevision", "committedTick", "headFrameHash", "haloHash",
            "buildFingerprint", "datapackFingerprint", "createdAt",
            "components", "bootstrapFiles");
    private static final Set<String> LEASE_FIELDS = Set.of(
            "leaseId", "worldId", "shardId", "workerId", "fenceEpoch",
            "baseRevision", "baseTick", "baseFrameHash",
            "issuedAt", "expiresAt", "frameTicks");
    private static final Set<String> ERROR_FIELDS = Set.of(
            "code", "message", "fatal", "occurredAt");

    private final SSLSocket socket;
    private final WorkerConfig config;

    private WorkerNetworkClient(SSLSocket socket, WorkerConfig config) {
        this.socket = socket;
        this.config = config;
    }

    public static WorkerNetworkClient connect(
            java.nio.file.Path gameDirectory, WorkerConfig config)
            throws IOException, ProtocolException {
        var context = TlsContextFactory.create(
                config.resolve(gameDirectory, config.keyStorePath()),
                config.keyStorePasswordEnv(),
                config.resolve(gameDirectory, config.trustStorePath()),
                config.trustStorePasswordEnv());
        SSLSocket socket = (SSLSocket) context.getSocketFactory()
                .createSocket(config.centralHost(), config.centralPort());
        socket.setEnabledProtocols(new String[]{"TLSv1.3"});
        SSLParameters parameters = socket.getSSLParameters();
        parameters.setEndpointIdentificationAlgorithm("HTTPS");
        socket.setSSLParameters(parameters);
        socket.setSoTimeout(config.bootstrapWaitSeconds() * 1000);
        socket.startHandshake();
        WorkerNetworkClient client = new WorkerNetworkClient(socket, config);
        UUID correlation = UUID.randomUUID();
        WorkerHello hello = new WorkerHello(
                ProtocolConstants.PROTOCOL_VERSION,
                config.workerId(),
                "26.2",
                ProtocolConstants.VERSION,
                BuildFingerprint.current(),
                Instant.now());
        client.send(new WireFrame(
                WireMessageType.HELLO,
                correlation,
                JsonCodec.toJsonBytes(hello),
                List.of()));
        WireFrame response = client.read();
        if (response.type() != WireMessageType.HELLO_ACK
                || !response.correlationId().equals(correlation)
                || !response.payloads().isEmpty()) {
            throw new ProtocolException("Central did not acknowledge Worker HELLO");
        }
        CentralHelloAck ack = JsonCodec.fromJsonStrict(
                response.metadata(), CentralHelloAck.class, ACK_FIELDS);
        if (!BuildFingerprint.current().equals(ack.buildFingerprint())) {
            throw new ProtocolException("Central build fingerprint mismatch");
        }
        return client;
    }

    public Assignment awaitAssignment() throws IOException, ProtocolException {
        SnapshotManifestV2 snapshot = null;
        List<byte[]> snapshotPayloads = List.of();
        LeaseGrant lease = null;
        try {
            while (snapshot == null || lease == null) {
                WireFrame frame = read();
                if (frame.type() == WireMessageType.SNAPSHOT) {
                    snapshot = JsonCodec.fromJsonStrict(
                            frame.metadata(), SnapshotManifestV2.class, SNAPSHOT_FIELDS);
                    if (!config.workerId().equals(snapshot.shard().workerId())
                            || !BuildFingerprint.current().equals(
                            snapshot.buildFingerprint())) {
                        throw new ProtocolException(
                                "Snapshot is assigned to another Worker/build");
                    }
                    SnapshotV2Validator.validatePayloads(snapshot, frame.payloads());
                    snapshotPayloads = frame.payloads();
                } else if (frame.type() == WireMessageType.LEASE_GRANT) {
                    lease = JsonCodec.fromJsonStrict(
                            frame.metadata(), LeaseGrant.class, LEASE_FIELDS);
                } else if (frame.type() == WireMessageType.ERROR) {
                    ProtocolError error = JsonCodec.fromJsonStrict(
                            frame.metadata(), ProtocolError.class, ERROR_FIELDS);
                    throw new ProtocolException(
                            "Central rejected Worker: " + error.code() + ": " + error.message());
                } else {
                    throw new ProtocolException(
                            "Unexpected bootstrap message: " + frame.type());
                }
            }
        } catch (SocketTimeoutException exception) {
            throw new ProtocolException(
                    "Timed out waiting for /dsky shard start assignment", exception);
        }
        if (!snapshot.shard().worldId().equals(lease.worldId())
                || !snapshot.shard().shardId().equals(lease.shardId())
                || !snapshot.shard().workerId().equals(lease.workerId())
                || snapshot.stateRevision() != lease.baseRevision()
                || snapshot.committedTick() != lease.baseTick()
                || !snapshot.headFrameHash().equals(lease.baseFrameHash())) {
            throw new ProtocolException("Snapshot and lease do not describe the same state");
        }
        socket.setSoTimeout(0);
        return new Assignment(snapshot, snapshotPayloads, lease);
    }

    public synchronized void send(WireFrame frame) throws IOException {
        WireFrameCodec.write(socket.getOutputStream(), frame);
    }

    public WireFrame read() throws IOException, ProtocolException {
        return WireFrameCodec.read(socket.getInputStream());
    }

    @Override
    public void close() throws IOException {
        socket.close();
    }

    public record Assignment(
            SnapshotManifestV2 snapshot,
            List<byte[]> payloads,
            LeaseGrant lease
    ) {
        public Assignment {
            payloads = payloads.stream().map(byte[]::clone).toList();
        }
    }
}
