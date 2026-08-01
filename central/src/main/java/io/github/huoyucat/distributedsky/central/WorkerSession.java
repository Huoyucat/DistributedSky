package io.github.huoyucat.distributedsky.central;

import io.github.huoyucat.distributedsky.common.WireFrame;
import io.github.huoyucat.distributedsky.common.WireFrameCodec;

import javax.net.ssl.SSLSocket;
import java.io.IOException;
import java.time.Instant;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

public final class WorkerSession implements AutoCloseable {
    private final String workerId;
    private final SSLSocket socket;
    private final AtomicBoolean closed = new AtomicBoolean();
    private volatile Instant lastHeartbeat = Instant.now();

    WorkerSession(String workerId, SSLSocket socket) {
        this.workerId = Objects.requireNonNull(workerId, "workerId");
        this.socket = Objects.requireNonNull(socket, "socket");
    }

    public String workerId() {
        return workerId;
    }

    public Instant lastHeartbeat() {
        return lastHeartbeat;
    }

    public void heartbeat(Instant value) {
        lastHeartbeat = value;
    }

    public boolean isClosed() {
        return closed.get() || socket.isClosed();
    }

    public synchronized void send(WireFrame frame) throws IOException {
        if (isClosed()) {
            throw new IOException("Worker session is closed: " + workerId);
        }
        WireFrameCodec.write(socket.getOutputStream(), frame);
    }

    SSLSocket socket() {
        return socket;
    }

    @Override
    public void close() throws IOException {
        if (closed.compareAndSet(false, true)) {
            socket.close();
        }
    }
}
