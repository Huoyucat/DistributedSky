package io.github.huoyucat.distributedsky.common;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

class RevisionGuardTest {
    @Test
    void acceptsCurrentJobAndRevision() {
        UUID job = UUID.randomUUID();
        assertDoesNotThrow(() -> RevisionGuard.requireCurrent(job, 4, job, 4));
    }

    @Test
    void rejectsWrongJobAndStaleRevision() {
        UUID job = UUID.randomUUID();
        assertThrows(ProtocolException.class,
                () -> RevisionGuard.requireCurrent(job, 4, UUID.randomUUID(), 4));
        assertThrows(ProtocolException.class,
                () -> RevisionGuard.requireCurrent(job, 4, job, 3));
    }
}
