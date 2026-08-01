package io.github.huoyucat.distributedsky.central;

import io.github.huoyucat.distributedsky.common.PlayerIdentity;
import io.github.huoyucat.distributedsky.common.PlayerInput;
import io.github.huoyucat.distributedsky.common.SnapshotHash;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;

/**
 * Server-thread input queue for one visit player. MOVE is coalesced to the
 * latest packet at each Central Tick boundary; discrete actions retain exact
 * receive order. Protocol sequence numbers are allocated only while draining
 * a TickFrame request.
 */
public final class PlayerInputBuffer {
    public static final int MAX_DISCRETE_PER_FRAME = 64;

    private final List<PendingInput> pending = new ArrayList<>();
    private long nextSequence;
    private int discreteCount;

    public PlayerInputBuffer(long firstSequence) {
        if (firstSequence < 1) {
            throw new IllegalArgumentException("firstSequence must be positive");
        }
        nextSequence = firstSequence;
    }

    public void offer(
            PlayerInput.PlayerInputType type,
            long clientSequence,
            byte[] payload) throws InputOverflowException {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(payload, "payload");
        if (clientSequence < 0) {
            throw new IllegalArgumentException(
                    "clientSequence cannot be negative");
        }
        if (type == PlayerInput.PlayerInputType.MOVE) {
            for (Iterator<PendingInput> iterator = pending.iterator();
                 iterator.hasNext(); ) {
                if (iterator.next().type()
                        == PlayerInput.PlayerInputType.MOVE) {
                    iterator.remove();
                    break;
                }
            }
        } else {
            if (discreteCount >= MAX_DISCRETE_PER_FRAME) {
                throw new InputOverflowException(
                        "Player exceeded " + MAX_DISCRETE_PER_FRAME
                                + " queued discrete inputs before the next frame");
            }
            discreteCount++;
        }
        pending.add(new PendingInput(type, clientSequence, payload.clone()));
    }

    public DrainedInputs drain(PlayerIdentity identity) {
        Objects.requireNonNull(identity, "identity");
        long minimum = nextSequence;
        List<PlayerInput> inputs = new ArrayList<>(pending.size());
        List<byte[]> payloads = new ArrayList<>(pending.size());
        for (PendingInput item : pending) {
            byte[] payload = item.payload();
            int payloadIndex = payloads.size();
            payloads.add(payload);
            PlayerInput input = new PlayerInput(
                    nextSequence,
                    item.clientSequence(),
                    "0".repeat(64),
                    item.type(),
                    SnapshotHash.sha256(payload),
                    payload.length,
                    payloadIndex).withComputedHash(identity);
            inputs.add(input);
            nextSequence = Math.addExact(nextSequence, 1);
        }
        pending.clear();
        discreteCount = 0;
        return new DrainedInputs(minimum, inputs, payloads);
    }

    public int pendingCount() {
        return pending.size();
    }

    public long nextSequence() {
        return nextSequence;
    }

    private record PendingInput(
            PlayerInput.PlayerInputType type,
            long clientSequence,
            byte[] payload
    ) {
        private PendingInput {
            payload = payload.clone();
        }

        @Override
        public byte[] payload() {
            return payload.clone();
        }
    }

    public record DrainedInputs(
            long minSeqExpected,
            List<PlayerInput> inputs,
            List<byte[]> payloads
    ) {
        public DrainedInputs {
            inputs = List.copyOf(inputs);
            payloads = payloads.stream().map(byte[]::clone).toList();
        }

        @Override
        public List<byte[]> payloads() {
            return payloads.stream().map(byte[]::clone).toList();
        }
    }

    public static final class InputOverflowException extends Exception {
        private static final long serialVersionUID = 1L;

        public InputOverflowException(String message) {
            super(message);
        }
    }
}
