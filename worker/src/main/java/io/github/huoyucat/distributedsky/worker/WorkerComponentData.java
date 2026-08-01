package io.github.huoyucat.distributedsky.worker;

import io.github.huoyucat.distributedsky.common.ComponentKey;

import java.util.Arrays;

public record WorkerComponentData(
        ComponentKey key,
        String stateHash,
        String payloadHash,
        byte[] payload,
        boolean absent
) {
    public WorkerComponentData {
        payload = Arrays.copyOf(payload, payload.length);
    }

    @Override
    public byte[] payload() {
        return Arrays.copyOf(payload, payload.length);
    }
}
