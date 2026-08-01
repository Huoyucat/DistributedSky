package io.github.huoyucat.distributedsky.central;

import io.github.huoyucat.distributedsky.common.PlayerIdentity;
import io.github.huoyucat.distributedsky.common.PlayerInput;
import io.github.huoyucat.distributedsky.common.PlayerInputPayloads;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PlayerInputBufferTest {
    private static final PlayerIdentity IDENTITY = new PlayerIdentity(
            UUID.randomUUID(), "Player", UUID.randomUUID(), 3);

    @Test
    void coalescesMoveAndPreservesDiscreteReceiveOrder() throws Exception {
        PlayerInputBuffer buffer = new PlayerInputBuffer(40);
        buffer.offer(PlayerInput.PlayerInputType.MOVE, 1, bytes("move-1"));
        buffer.offer(PlayerInput.PlayerInputType.USE_ITEM, 2, bytes("use"));
        buffer.offer(PlayerInput.PlayerInputType.MOVE, 3, bytes("move-2"));
        buffer.offer(PlayerInput.PlayerInputType.PLAYER_ACTION, 4, bytes("break"));

        PlayerInputBuffer.DrainedInputs drained = buffer.drain(IDENTITY);
        assertEquals(40, drained.minSeqExpected());
        assertEquals(3, drained.inputs().size());
        assertEquals(PlayerInput.PlayerInputType.USE_ITEM,
                drained.inputs().get(0).type());
        assertEquals(PlayerInput.PlayerInputType.MOVE,
                drained.inputs().get(1).type());
        assertEquals(PlayerInput.PlayerInputType.PLAYER_ACTION,
                drained.inputs().get(2).type());
        assertEquals(40, drained.inputs().get(0).seq());
        assertEquals(42, drained.inputs().get(2).seq());
        PlayerInputPayloads.validate(
                IDENTITY, drained.inputs(), drained.payloads());
        assertEquals(43, buffer.nextSequence());
        assertEquals(0, buffer.pendingCount());
    }

    @Test
    void emptyDrainDoesNotConsumeASequence() {
        PlayerInputBuffer buffer = new PlayerInputBuffer(1);
        PlayerInputBuffer.DrainedInputs drained = buffer.drain(IDENTITY);
        assertEquals(1, drained.minSeqExpected());
        assertEquals(0, drained.inputs().size());
        assertEquals(1, buffer.nextSequence());
    }

    @Test
    void rejectsSixtyFifthDiscreteInputButNotMoveReplacement()
            throws Exception {
        PlayerInputBuffer buffer = new PlayerInputBuffer(1);
        for (int index = 0;
             index < PlayerInputBuffer.MAX_DISCRETE_PER_FRAME;
             index++) {
            buffer.offer(
                    PlayerInput.PlayerInputType.USE_ITEM,
                    index,
                    bytes("event-" + index));
        }
        assertThrows(
                PlayerInputBuffer.InputOverflowException.class,
                () -> buffer.offer(
                        PlayerInput.PlayerInputType.USE_ITEM,
                        65,
                        bytes("overflow")));

        PlayerInputBuffer movesOnly = new PlayerInputBuffer(1);
        for (int index = 0; index < 100; index++) {
            movesOnly.offer(
                    PlayerInput.PlayerInputType.MOVE,
                    index,
                    bytes("move-" + index));
        }
        assertEquals(1, movesOnly.pendingCount());
    }

    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }
}
