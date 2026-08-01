package io.github.huoyucat.distributedsky.common;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PlayerMovePayloadTest {
    @Test
    void acceptsVanillaStatusOnlyMovement() {
        assertDoesNotThrow(() -> new PlayerMovePayload(
                false, false,
                0.0D, 0.0D, 0.0D,
                0.0F, 0.0F,
                true, false));
    }

    @Test
    void stillRejectsNonFiniteFallbackValues() {
        assertThrows(IllegalArgumentException.class,
                () -> new PlayerMovePayload(
                        false, false,
                        Double.NaN, 0.0D, 0.0D,
                        0.0F, 0.0F,
                        true, false));
    }
}
