package io.github.huoyucat.distributedsky.common;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public final class WireFrameCodec {
    private static final int MAGIC = 0x44534B59;

    private WireFrameCodec() {
    }

    public static void write(OutputStream output, WireFrame frame) throws IOException {
        DataOutputStream data = new DataOutputStream(output);
        data.writeInt(MAGIC);
        data.writeShort(ProtocolConstants.PROTOCOL_VERSION);
        data.writeByte(frame.type().ordinal());
        data.writeLong(frame.correlationId().getMostSignificantBits());
        data.writeLong(frame.correlationId().getLeastSignificantBits());
        byte[] metadata = frame.metadata();
        data.writeInt(metadata.length);
        data.writeShort(frame.payloads().size());
        data.write(metadata);
        for (byte[] payload : frame.payloads()) {
            data.writeInt(payload.length);
            data.write(payload);
        }
        data.flush();
    }

    public static WireFrame read(InputStream input) throws IOException, ProtocolException {
        DataInputStream data = new DataInputStream(input);
        int magic;
        try {
            magic = data.readInt();
        } catch (EOFException exception) {
            throw exception;
        }
        if (magic != MAGIC) {
            throw new ProtocolException("Invalid DistributedSky wire magic");
        }
        int version = data.readUnsignedShort();
        if (version != ProtocolConstants.PROTOCOL_VERSION) {
            throw new ProtocolException("Unsupported wire protocol: " + version);
        }
        int typeIndex = data.readUnsignedByte();
        if (typeIndex >= WireMessageType.values().length) {
            throw new ProtocolException("Unknown wire message type: " + typeIndex);
        }
        UUID correlation = new UUID(data.readLong(), data.readLong());
        int metadataLength = data.readInt();
        int payloadCount = data.readUnsignedShort();
        if (metadataLength < 0 || metadataLength > ProtocolConstants.MAX_WIRE_METADATA_BYTES
                || payloadCount > ProtocolConstants.MAX_WIRE_PAYLOADS) {
            throw new ProtocolException("Wire frame header exceeds limits");
        }
        long total = metadataLength;
        byte[] metadata = data.readNBytes(metadataLength);
        if (metadata.length != metadataLength) {
            throw new EOFException("Truncated wire metadata");
        }
        List<byte[]> payloads = new ArrayList<>(payloadCount);
        for (int index = 0; index < payloadCount; index++) {
            int length = data.readInt();
            if (length < 0 || length > ProtocolConstants.MAX_WIRE_PAYLOAD_BYTES) {
                throw new ProtocolException("Wire payload exceeds size limit");
            }
            total += length;
            if (total > ProtocolConstants.MAX_WIRE_FRAME_BYTES) {
                throw new ProtocolException("Wire frame exceeds total size limit");
            }
            byte[] payload = data.readNBytes(length);
            if (payload.length != length) {
                throw new EOFException("Truncated wire payload");
            }
            payloads.add(payload);
        }
        return new WireFrame(
                WireMessageType.values()[typeIndex], correlation, metadata, payloads);
    }
}
