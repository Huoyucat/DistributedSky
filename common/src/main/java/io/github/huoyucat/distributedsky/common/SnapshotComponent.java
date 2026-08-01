package io.github.huoyucat.distributedsky.common;

import java.util.Objects;

public record SnapshotComponent(
        ComponentKey key,
        String stateHash,
        String payloadHash,
        long payloadLength,
        int payloadIndex,
        boolean absent
) implements Comparable<SnapshotComponent> {
    public SnapshotComponent {
        Objects.requireNonNull(key, "key");
        requireHash(stateHash, "stateHash");
        requireHash(payloadHash, "payloadHash");
        if (payloadLength < 0 || payloadLength > ProtocolConstants.MAX_WIRE_PAYLOAD_BYTES) {
            throw new IllegalArgumentException("Invalid payloadLength: " + payloadLength);
        }
        if (absent) {
            if (!ProtocolConstants.ABSENT_HASH.equals(stateHash)
                    || !ProtocolConstants.ABSENT_HASH.equals(payloadHash)
                    || payloadLength != 0 || payloadIndex != -1) {
                throw new IllegalArgumentException("Absent component has a payload");
            }
        } else if (payloadIndex < 0) {
            throw new IllegalArgumentException("Present component has no payload index");
        }
    }

    @Override
    public int compareTo(SnapshotComponent other) {
        return key.compareTo(other.key);
    }

    static void requireHash(String hash, String field) {
        if (!SnapshotHash.isSha256(hash)) {
            throw new IllegalArgumentException(field + " is not a lowercase SHA-256");
        }
    }
}
