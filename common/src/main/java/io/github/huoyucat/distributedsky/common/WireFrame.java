package io.github.huoyucat.distributedsky.common;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

public record WireFrame(
        WireMessageType type,
        UUID correlationId,
        byte[] metadata,
        List<byte[]> payloads
) {
    public WireFrame {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(correlationId, "correlationId");
        metadata = Arrays.copyOf(Objects.requireNonNull(metadata, "metadata"), metadata.length);
        payloads = Objects.requireNonNull(payloads, "payloads").stream()
                .map(value -> Arrays.copyOf(value, value.length))
                .toList();
        if (metadata.length > ProtocolConstants.MAX_WIRE_METADATA_BYTES
                || payloads.size() > ProtocolConstants.MAX_WIRE_PAYLOADS) {
            throw new IllegalArgumentException("Wire frame exceeds metadata/payload count limit");
        }
        long total = metadata.length;
        for (byte[] payload : payloads) {
            if (payload.length > ProtocolConstants.MAX_WIRE_PAYLOAD_BYTES) {
                throw new IllegalArgumentException("Wire payload exceeds size limit");
            }
            total += payload.length;
        }
        if (total > ProtocolConstants.MAX_WIRE_FRAME_BYTES) {
            throw new IllegalArgumentException("Wire frame exceeds total size limit");
        }
    }

    @Override
    public byte[] metadata() {
        return Arrays.copyOf(metadata, metadata.length);
    }

    @Override
    public List<byte[]> payloads() {
        return payloads.stream().map(value -> Arrays.copyOf(value, value.length)).toList();
    }
}
