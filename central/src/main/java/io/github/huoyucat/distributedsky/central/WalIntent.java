package io.github.huoyucat.distributedsky.central;

import io.github.huoyucat.distributedsky.common.TickFrameResult;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

public record WalIntent(
        int protocolVersion,
        String shardId,
        UUID frameId,
        long baseRevision,
        long resultRevision,
        TickFrameResult frame,
        List<WalComponent> components,
        Instant preparedAt
) {
    public WalIntent {
        Objects.requireNonNull(shardId, "shardId");
        Objects.requireNonNull(frameId, "frameId");
        Objects.requireNonNull(frame, "frame");
        components = List.copyOf(Objects.requireNonNull(components, "components"));
        Objects.requireNonNull(preparedAt, "preparedAt");
        if (resultRevision != baseRevision + 1) {
            throw new IllegalArgumentException("WAL revision is not contiguous");
        }
    }
}
