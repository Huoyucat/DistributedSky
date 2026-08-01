package io.github.huoyucat.distributedsky.common;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

class TickFrameRequestPlayerTest {
    private static final UUID WORLD = UUID.randomUUID();
    private static final UUID LEASE = UUID.randomUUID();
    private static final String HASH = "0".repeat(64);
    private static final PlayerIdentity PLAYER = new PlayerIdentity(
            UUID.randomUUID(), "Player", UUID.randomUUID(), 7);

    @Test
    void occupiedFrameMayCarryNoNewInputAtCurrentHead() {
        assertDoesNotThrow(() -> request(PLAYER, List.of(), 42L));
    }

    @Test
    void occupiedInputsMustStartAtHeadAndRemainContiguous() {
        byte[] payload = {1};
        PlayerInput input = new PlayerInput(
                43L,
                1L,
                HASH,
                PlayerInput.PlayerInputType.MOVE,
                SnapshotHash.sha256(payload),
                payload.length,
                0).withComputedHash(PLAYER);
        assertThrows(
                IllegalArgumentException.class,
                () -> request(PLAYER, List.of(input), 42L));
    }

    @Test
    void unoccupiedFrameUsesZeroInputHead() {
        assertDoesNotThrow(() -> request(null, List.of(), 0L));
        assertThrows(
                IllegalArgumentException.class,
                () -> request(null, List.of(), 1L));
    }

    private static TickFrameRequest request(
            PlayerIdentity identity,
            List<PlayerInput> inputs,
            long minimum) {
        return new TickFrameRequest(
                UUID.randomUUID(),
                WORLD,
                "shard-a",
                "worker-a",
                LEASE,
                1L,
                1L,
                new TickRange(0L, 1L),
                HASH,
                HASH,
                List.of(new GlobalTickContext(
                        0L,
                        0L,
                        0L,
                        false,
                        false,
                        "normal",
                        HASH)),
                identity,
                inputs,
                minimum,
                HASH);
    }
}
