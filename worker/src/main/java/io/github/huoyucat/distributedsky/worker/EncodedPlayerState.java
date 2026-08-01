package io.github.huoyucat.distributedsky.worker;

import java.util.Arrays;

/**
 * Canonical, protocol-ready representation of a live virtual player.
 */
public record EncodedPlayerState(
        byte[] payload,
        String stateHash,
        String payloadHash
) {
    public EncodedPlayerState {
        payload = Arrays.copyOf(payload, payload.length);
    }

    @Override
    public byte[] payload() {
        return Arrays.copyOf(payload, payload.length);
    }
}
