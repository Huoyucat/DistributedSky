package io.github.huoyucat.distributedsky.central;

import io.github.huoyucat.distributedsky.common.ComponentKey;
import io.github.huoyucat.distributedsky.common.ProtocolConstants;
import io.github.huoyucat.distributedsky.common.SnapshotHash;

import java.util.Arrays;
import java.util.Objects;

public record ComponentData(
        ComponentKey key,
        String stateHash,
        String payloadHash,
        byte[] payload,
        boolean absent
) implements Comparable<ComponentData> {
    public ComponentData {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(stateHash, "stateHash");
        Objects.requireNonNull(payloadHash, "payloadHash");
        payload = Arrays.copyOf(Objects.requireNonNull(payload, "payload"), payload.length);
        if (absent && (!ProtocolConstants.ABSENT_HASH.equals(stateHash)
                || !ProtocolConstants.ABSENT_HASH.equals(payloadHash)
                || payload.length != 0)) {
            throw new IllegalArgumentException("Absent component contains data");
        }
        if (!absent && (!SnapshotHash.isSha256(stateHash)
                || !SnapshotHash.isSha256(payloadHash))) {
            throw new IllegalArgumentException("Invalid component hashes");
        }
    }

    @Override
    public byte[] payload() {
        return Arrays.copyOf(payload, payload.length);
    }

    @Override
    public int compareTo(ComponentData other) {
        return key.compareTo(other.key);
    }
}
