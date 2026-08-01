package io.github.huoyucat.distributedsky.common;

import java.util.Objects;

public record ComponentDelta(
        ComponentKey key,
        String beforeHash,
        String afterHash,
        String payloadHash,
        long payloadLength,
        int payloadIndex,
        boolean absentAfter
) implements Comparable<ComponentDelta> {
    public ComponentDelta {
        Objects.requireNonNull(key, "key");
        requireHash(beforeHash, "beforeHash");
        requireHash(afterHash, "afterHash");
        requireHash(payloadHash, "payloadHash");
        boolean changes = !beforeHash.equals(afterHash);
        if (payloadLength < 0 || payloadLength > ProtocolConstants.MAX_WIRE_PAYLOAD_BYTES) {
            throw new IllegalArgumentException("Invalid payloadLength: " + payloadLength);
        }
        if (changes) {
            if (absentAfter) {
                if (!ProtocolConstants.ABSENT_HASH.equals(afterHash)
                        || !ProtocolConstants.ABSENT_HASH.equals(payloadHash)
                        || payloadIndex != -1 || payloadLength != 0) {
                    throw new IllegalArgumentException("Absent replacement has a payload");
                }
            } else if (payloadIndex < 0 || payloadLength == 0) {
                throw new IllegalArgumentException("Changed component requires payload");
            }
        } else if (absentAfter || payloadIndex != -1 || payloadLength != 0
                || !ProtocolConstants.ABSENT_HASH.equals(payloadHash)) {
            throw new IllegalArgumentException("Unchanged component must omit payload");
        }
    }

    public boolean changed() {
        return !beforeHash.equals(afterHash);
    }

    @Override
    public int compareTo(ComponentDelta other) {
        return key.compareTo(other.key);
    }

    private static void requireHash(String value, String field) {
        if (!SnapshotHash.isSha256(value)) {
            throw new IllegalArgumentException(field + " is not a lowercase SHA-256");
        }
    }
}
