package io.github.huoyucat.distributedsky.common;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Strict binding between PlayerInput metadata and the enclosing TICK_REQUEST
 * wire payload list. Unknown, duplicate, missing, truncated, and hash-mismatched
 * payloads are all protocol errors.
 */
public final class PlayerInputPayloads {
    private PlayerInputPayloads() {
    }

    public static void validate(
            PlayerIdentity identity,
            List<PlayerInput> inputs,
            List<byte[]> payloads) throws ProtocolException {
        if (identity == null) {
            if (!inputs.isEmpty() || !payloads.isEmpty()) {
                throw new ProtocolException(
                        "Player input payloads require a player identity");
            }
            return;
        }
        Set<Integer> referenced = new HashSet<>();
        for (PlayerInput input : inputs) {
            String computedInputHash =
                    ProtocolHashes.playerInputHash(identity, input);
            if (!computedInputHash.equals(input.inputHash())) {
                throw new ProtocolException(
                        "PlayerInput hash mismatch at seq " + input.seq());
            }
            if (input.payloadIndex() < 0) {
                continue;
            }
            int index = input.payloadIndex();
            if (index >= payloads.size()) {
                throw new ProtocolException(
                        "PlayerInput payload index is out of range: " + index);
            }
            if (!referenced.add(index)) {
                throw new ProtocolException(
                        "PlayerInput payload index is duplicated: " + index);
            }
            byte[] payload = payloads.get(index);
            if (payload.length != input.payloadLength()) {
                throw new ProtocolException(
                        "PlayerInput payload length mismatch at seq " + input.seq());
            }
            if (!SnapshotHash.sha256(payload).equals(input.payloadHash())) {
                throw new ProtocolException(
                        "PlayerInput payload hash mismatch at seq " + input.seq());
            }
        }
        if (referenced.size() != payloads.size()) {
            throw new ProtocolException(
                    "TICK_REQUEST contains an unreferenced input payload");
        }
    }
}
