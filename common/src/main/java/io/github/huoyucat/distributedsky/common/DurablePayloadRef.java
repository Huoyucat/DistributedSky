package io.github.huoyucat.distributedsky.common;

import java.util.Objects;

public record DurablePayloadRef(
        String relativePath,
        String payloadHash,
        long payloadLength,
        int payloadIndex
) implements Comparable<DurablePayloadRef> {

    public DurablePayloadRef {
        Objects.requireNonNull(relativePath, "relativePath");
        Objects.requireNonNull(payloadHash, "payloadHash");
        validateControlledRelativePath(relativePath);
        if (!SnapshotHash.isSha256(payloadHash)) {
            throw new IllegalArgumentException(
                    "payloadHash must be a lowercase SHA-256 hex string: " + payloadHash);
        }
        if (payloadLength < 1 || payloadLength > ProtocolConstants.MAX_WIRE_PAYLOAD_BYTES) {
            throw new IllegalArgumentException(
                    "payloadLength must be within 1.." + ProtocolConstants.MAX_WIRE_PAYLOAD_BYTES
                            + " but was " + payloadLength);
        }
        if (payloadIndex < 0 || payloadIndex >= ProtocolConstants.MAX_WIRE_PAYLOADS) {
            throw new IllegalArgumentException(
                    "payloadIndex must be within 0.." + (ProtocolConstants.MAX_WIRE_PAYLOADS - 1)
                            + " but was " + payloadIndex);
        }
    }

    static void validateControlledRelativePath(String relativePath) {
        if (relativePath.isEmpty()) {
            throw new IllegalArgumentException("relativePath must not be empty");
        }
        for (int i = 0; i < relativePath.length(); i++) {
            char c = relativePath.charAt(i);
            if (c == '\\') {
                throw new IllegalArgumentException(
                        "relativePath must not contain backslashes: " + relativePath);
            }
            if (c < 0x20 || c == 0x7f) {
                throw new IllegalArgumentException(
                        "relativePath must not contain control characters: " + relativePath);
            }
        }
        if (relativePath.charAt(0) == '/') {
            throw new IllegalArgumentException(
                    "relativePath must not be absolute: " + relativePath);
        }
        if (relativePath.charAt(relativePath.length() - 1) == '/') {
            throw new IllegalArgumentException(
                    "relativePath must not end with a slash: " + relativePath);
        }
        String[] segments = relativePath.split("/", -1);
        for (String segment : segments) {
            if (segment.isEmpty()) {
                throw new IllegalArgumentException(
                        "relativePath must not contain empty segments: " + relativePath);
            }
            if (segment.equals(".") || segment.equals("..")) {
                throw new IllegalArgumentException(
                        "relativePath must not contain \".\" or \"..\" segments: "
                                + relativePath);
            }
        }
    }

    @Override
    public int compareTo(DurablePayloadRef other) {
        int byIndex = Integer.compare(this.payloadIndex, other.payloadIndex);
        if (byIndex != 0) {
            return byIndex;
        }
        return this.relativePath.compareTo(other.relativePath);
    }
}