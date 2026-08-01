package io.github.huoyucat.distributedsky.worker;

import io.netty.channel.ChannelFutureListener;
import net.minecraft.network.Connection;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.network.PacketListener;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * A channel-less server-side connection for a Worker-owned virtual player.
 *
 * <p>The Worker executes the normal {@code ServerGamePacketListenerImpl}
 * handlers, but no client is connected to the Worker. Vanilla outbound packets
 * are captured here and later translated into stable protocol effects. No
 * packet from this connection is ever written to Netty.</p>
 */
public final class VirtualPlayerConnection extends Connection {
    private static final SocketAddress LOOPBACK =
            new InetSocketAddress("127.0.0.1", 0);

    private final Object packetLock = new Object();
    private final List<Packet<?>> outboundPackets = new ArrayList<>();
    private volatile PacketListener packetListener;
    private volatile DisconnectionDetails disconnectionDetails;
    private volatile boolean connected = true;

    public VirtualPlayerConnection() {
        super(PacketFlow.SERVERBOUND);
    }

    @Override
    public <T extends PacketListener> void setupInboundProtocol(
            ProtocolInfo<T> protocol, T listener) {
        packetListener = Objects.requireNonNull(listener, "listener");
    }

    @Override
    public void setupOutboundProtocol(ProtocolInfo<?> protocol) {
        // No Netty pipeline exists. Outbound packets are semantic capture only.
    }

    @Override
    public PacketListener getPacketListener() {
        return packetListener;
    }

    @Override
    public void send(Packet<?> packet) {
        capture(packet);
    }

    @Override
    public void send(Packet<?> packet, ChannelFutureListener listener) {
        capture(packet);
    }

    @Override
    public void send(
            Packet<?> packet, ChannelFutureListener listener, boolean flush) {
        capture(packet);
    }

    @Override
    public void runOnceConnected(Consumer<Connection> action) {
        if (connected) {
            action.accept(this);
        }
    }

    @Override
    public void flushChannel() {
        // Packets are already visible in the in-memory capture list.
    }

    @Override
    public void tick() {
        // The virtual listener is ticked through the ServerPlayer lifecycle.
    }

    @Override
    public SocketAddress getRemoteAddress() {
        return LOOPBACK;
    }

    @Override
    public String getLoggableAddress(boolean logIps) {
        return "virtual-player";
    }

    @Override
    public void disconnect(Component reason) {
        disconnect(new DisconnectionDetails(reason));
    }

    @Override
    public void disconnect(DisconnectionDetails details) {
        disconnectionDetails = Objects.requireNonNull(details, "details");
        connected = false;
    }

    @Override
    public boolean isMemoryConnection() {
        return true;
    }

    @Override
    public boolean isConnected() {
        return connected;
    }

    @Override
    public boolean isConnecting() {
        return false;
    }

    @Override
    public DisconnectionDetails getDisconnectionDetails() {
        return disconnectionDetails;
    }

    /**
     * Atomically returns and clears all captured vanilla clientbound packets.
     */
    public List<Packet<?>> drainPackets() {
        synchronized (packetLock) {
            List<Packet<?>> result = List.copyOf(outboundPackets);
            outboundPackets.clear();
            return result;
        }
    }

    public int capturedPacketCount() {
        synchronized (packetLock) {
            return outboundPackets.size();
        }
    }

    public void clearPackets() {
        synchronized (packetLock) {
            outboundPackets.clear();
        }
    }

    private void capture(Packet<?> packet) {
        Objects.requireNonNull(packet, "packet");
        if (!connected) {
            return;
        }
        synchronized (packetLock) {
            outboundPackets.add(packet);
        }
    }
}
