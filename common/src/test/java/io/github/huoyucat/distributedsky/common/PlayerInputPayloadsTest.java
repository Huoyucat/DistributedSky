package io.github.huoyucat.distributedsky.common;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

final class PlayerInputPayloadsTest {
    private static final PlayerIdentity IDENTITY = new PlayerIdentity(
            UUID.fromString("10000000-0000-0000-0000-000000000001"),
            "player",
            UUID.fromString("20000000-0000-0000-0000-000000000002"),
            3);

    @Test
    void acceptsExactlyReferencedAndHashedPayload() {
        byte[] payload = "move".getBytes(StandardCharsets.UTF_8);
        PlayerInput input = input(7, payload, 0).withComputedHash(IDENTITY);

        assertDoesNotThrow(() -> PlayerInputPayloads.validate(
                IDENTITY, List.of(input), List.of(payload)));
    }

    @Test
    void rejectsTamperedPayloadAndInputMetadata() {
        byte[] payload = "move".getBytes(StandardCharsets.UTF_8);
        PlayerInput input = input(7, payload, 0).withComputedHash(IDENTITY);
        assertThrows(ProtocolException.class, () ->
                PlayerInputPayloads.validate(
                        IDENTITY, List.of(input),
                        List.of("moved".getBytes(StandardCharsets.UTF_8))));

        PlayerInput changedSequence = new PlayerInput(
                input.seq() + 1,
                input.clientSequence(),
                input.inputHash(),
                input.type(),
                input.payloadHash(),
                input.payloadLength(),
                input.payloadIndex());
        assertThrows(ProtocolException.class, () ->
                PlayerInputPayloads.validate(
                        IDENTITY, List.of(changedSequence), List.of(payload)));
    }

    @Test
    void rejectsUnknownDuplicateAndMissingPayloads() {
        byte[] payload = "move".getBytes(StandardCharsets.UTF_8);
        PlayerInput first = input(7, payload, 0).withComputedHash(IDENTITY);
        PlayerInput second = input(8, payload, 0).withComputedHash(IDENTITY);
        assertThrows(ProtocolException.class, () ->
                PlayerInputPayloads.validate(
                        IDENTITY, List.of(first, second), List.of(payload)));
        assertThrows(ProtocolException.class, () ->
                PlayerInputPayloads.validate(
                        IDENTITY, List.of(), List.of(payload)));
        assertThrows(ProtocolException.class, () ->
                PlayerInputPayloads.validate(
                        IDENTITY, List.of(first), List.of()));
    }

    @Test
    void unoccupiedFrameCannotSmugglePayloads() {
        assertThrows(ProtocolException.class, () ->
                PlayerInputPayloads.validate(
                        null, List.of(),
                        List.of(new byte[]{1})));
    }

    private static PlayerInput input(long seq, byte[] payload, int index) {
        return new PlayerInput(
                seq,
                seq,
                "0".repeat(64),
                PlayerInput.PlayerInputType.MOVE,
                SnapshotHash.sha256(payload),
                payload.length,
                index);
    }
}
