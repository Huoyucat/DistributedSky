package io.github.huoyucat.distributedsky.common;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class DurableBatchManifestHashTest {

    private static final String HASH =
            "cf45448965c7c9754ed5e1f74c79c4cd112ebee7d505673ea2bc3ca21953b905";
    private static final UUID BATCH = UUID.randomUUID();
    private static final UUID WORLD = UUID.randomUUID();
    private static final UUID SNAPSHOT = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-07-31T00:00:00Z");

    private static DurablePayloadRef payload(int index, String path) {
        return new DurablePayloadRef(path, HASH, 1L, index);
    }

    private static DurableFrameRef frame(int i, long baseRevision, long startTick) {
        return new DurableFrameRef(
                UUID.randomUUID(),
                baseRevision + i + 1,
                new TickRange(startTick + i, startTick + i + 1),
                HASH,
                "frames/frame-" + i + ".json",
                HASH,
                1L,
                List.of(payload(0, "world/world-" + i + ".bin")),
                List.of(payload(1, "players/player-" + i + ".bin")));
    }

    private static Builder2 builder2() {
        return new Builder2();
    }

    static class Builder2 {
        int protocolVersion = ProtocolConstants.PROTOCOL_VERSION;
        UUID batchId = BATCH;
        UUID worldId = WORLD;
        String shardId = "shard-1";
        UUID baseSnapshotId = SNAPSHOT;
        long baseRevision = 1L;
        long startTick = 0L;
        String previousBatchHash = HASH;
        Instant createdAt = NOW;
        List<DurableFrameRef> frames = new ArrayList<>(List.of(frame(0, 1L, 0L)));
        long worldPayloadLength = 1L;
        long playerPayloadLength = 1L;

        DurableBatchManifest build() {
            int n = frames.size();
            return new DurableBatchManifest(
                    protocolVersion, batchId, worldId, shardId, baseSnapshotId,
                    baseRevision, baseRevision + n, startTick, startTick + n,
                    previousBatchHash, frames, createdAt, HASH);
        }

        DurableBatchManifest buildWithHash() {
            return build().withComputedHash();
        }
    }

    @Test
    void withComputedHashThenVerifyPasses() {
        DurableBatchManifest m = builder2().buildWithHash();
        m.verifyHash();
    }

    @Test
    void hashStableAcrossCalls() {
        Builder2 b = builder2();
        DurableBatchManifest m1 = b.buildWithHash();
        DurableBatchManifest m2 = b.build().withComputedHash();
        assertEquals(m1.manifestHash(), m2.manifestHash());
    }

    @Test
    void verifyHashRejectsWrongManifestHash() {
        DurableBatchManifest m = builder2().build();
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                m::verifyHash);
        assertEquals("manifestHash mismatch: expected " + m.withComputedHash().manifestHash()
                        + " but was " + HASH, ex.getMessage());
    }

    @Test
    void hashRecomputesExcludeRepeatWildcard() {
        DurableBatchManifest base = builder2().buildWithHash();
        assertNotEquals(HASH, base.manifestHash());
    }

    @Test
    void tamperBatchIdChangesHash() {
        Builder2 b = builder2();
        DurableBatchManifest a = b.buildWithHash();
        b.batchId = UUID.randomUUID();
        DurableBatchManifest c = b.buildWithHash();
        assertNotEquals(a.manifestHash(), c.manifestHash());
    }

    @Test
    void tamperWorldIdChangesHash() {
        Builder2 b = builder2();
        DurableBatchManifest a = b.buildWithHash();
        b.worldId = UUID.randomUUID();
        DurableBatchManifest c = b.buildWithHash();
        assertNotEquals(a.manifestHash(), c.manifestHash());
        b.worldId = WORLD;
    }

    @Test
    void tamperShardIdChangesHash() {
        Builder2 b = builder2();
        DurableBatchManifest a = b.buildWithHash();
        b.shardId = "shard-2";
        DurableBatchManifest c = b.buildWithHash();
        assertNotEquals(a.manifestHash(), c.manifestHash());
    }

    @Test
    void tamperBaseRevisionChangesHash() {
        Builder2 a = builder2();
        DurableBatchManifest ma = a.buildWithHash();
        Builder2 b = builder2();
        b.baseRevision = 2L;
        DurableFrameRef f0 = frame(0, 2L, 0L);
        b.frames = new ArrayList<>(List.of(f0));
        DurableBatchManifest mb = b.buildWithHash();
        assertNotEquals(ma.manifestHash(), mb.manifestHash());
    }

    @Test
    void tamperStartTickChangesHash() {
        Builder2 a = builder2();
        DurableBatchManifest ma = a.buildWithHash();
        Builder2 b = builder2();
        b.startTick = 100L;
        DurableFrameRef f0 = frame(0, 1L, 100L);
        b.frames = new ArrayList<>(List.of(f0));
        DurableBatchManifest mb = b.buildWithHash();
        assertNotEquals(ma.manifestHash(), mb.manifestHash());
    }

    @Test
    void tamperPreviousBatchHashChangesHash() {
        Builder2 b = builder2();
        DurableBatchManifest a = b.buildWithHash();
        b.previousBatchHash =
                "0000000000000000000000000000000000000000000000000000000000000001";
        DurableBatchManifest c = b.buildWithHash();
        assertNotEquals(a.manifestHash(), c.manifestHash());
    }

    @Test
    void tamperBaseSnapshotIdChangesHash() {
        Builder2 b = builder2();
        DurableBatchManifest a = b.buildWithHash();
        b.baseSnapshotId = UUID.randomUUID();
        DurableBatchManifest c = b.buildWithHash();
        assertNotEquals(a.manifestHash(), c.manifestHash());
    }

    @Test
    void tamperFrameCountChangesHash() {
        Builder2 a = builder2();
        DurableBatchManifest ma = a.buildWithHash();
        Builder2 b = builder2();
        b.frames = new ArrayList<>(List.of(
                frame(0, 1L, 0L),
                frame(1, 1L, 0L)));
        DurableBatchManifest mb = b.buildWithHash();
        assertNotEquals(ma.manifestHash(), mb.manifestHash());
    }

    @Test
    void tamperFrameHashChangesHash() {
        Builder2 a = builder2();
        DurableBatchManifest ma = a.buildWithHash();
        Builder2 b = builder2();
        b.frames = new ArrayList<>(List.of(new DurableFrameRef(
                a.frames.get(0).frameId(), 2L, new TickRange(0L, 1L),
                "0000000000000000000000000000000000000000000000000000000000000001",
                "frames/frame-0.json", HASH, 1L,
                List.of(payload(0, "world/world-0.bin")),
                List.of(payload(1, "players/player-0.bin")))));
        DurableBatchManifest mb = b.buildWithHash();
        assertNotEquals(ma.manifestHash(), mb.manifestHash());
    }

    @Test
    void tamperFrameMetadataPathChangesHash() {
        Builder2 a = builder2();
        DurableBatchManifest ma = a.buildWithHash();
        Builder2 b = builder2();
        b.frames = new ArrayList<>(List.of(new DurableFrameRef(
                a.frames.get(0).frameId(), 2L, new TickRange(0L, 1L), HASH,
                "frames/frame-renamed.json", HASH, 1L,
                List.of(payload(0, "world/world-0.bin")),
                List.of(payload(1, "players/player-0.bin")))));
        DurableBatchManifest mb = b.buildWithHash();
        assertNotEquals(ma.manifestHash(), mb.manifestHash());
    }

    @Test
    void tamperFrameMetadataHashChangesHash() {
        Builder2 a = builder2();
        DurableBatchManifest ma = a.buildWithHash();
        Builder2 b = builder2();
        b.frames = new ArrayList<>(List.of(new DurableFrameRef(
                a.frames.get(0).frameId(), 2L, new TickRange(0L, 1L), HASH,
                "frames/frame-0.json",
                "0000000000000000000000000000000000000000000000000000000000000001",
                1L,
                List.of(payload(0, "world/world-0.bin")),
                List.of(payload(1, "players/player-0.bin")))));
        DurableBatchManifest mb = b.buildWithHash();
        assertNotEquals(ma.manifestHash(), mb.manifestHash());
    }

    @Test
    void tamperFrameMetadataLengthChangesHash() {
        Builder2 a = builder2();
        DurableBatchManifest ma = a.buildWithHash();
        Builder2 b = builder2();
        b.frames = new ArrayList<>(List.of(new DurableFrameRef(
                a.frames.get(0).frameId(), 2L, new TickRange(0L, 1L), HASH,
                "frames/frame-0.json", HASH, 2L,
                List.of(payload(0, "world/world-0.bin")),
                List.of(payload(1, "players/player-0.bin")))));
        DurableBatchManifest mb = b.buildWithHash();
        assertNotEquals(ma.manifestHash(), mb.manifestHash());
    }

    @Test
    void tamperWorldPayloadCountChangesHash() {
        Builder2 a = builder2();
        DurableBatchManifest ma = a.buildWithHash();
        Builder2 b = builder2();
        b.frames = new ArrayList<>(List.of(new DurableFrameRef(
                a.frames.get(0).frameId(), 2L, new TickRange(0L, 1L), HASH,
                "frames/frame-0.json", HASH, 1L,
                List.of(payload(0, "world/world-0.bin"),
                        payload(2, "world/extra-0.bin")),
                List.of(payload(1, "players/player-0.bin")))));
        DurableBatchManifest mb = b.buildWithHash();
        assertNotEquals(ma.manifestHash(), mb.manifestHash());
    }

    @Test
    void tamperWorldPayloadContentChangesHash() {
        Builder2 a = builder2();
        DurableBatchManifest ma = a.buildWithHash();
        Builder2 b = builder2();
        b.frames = new ArrayList<>(List.of(new DurableFrameRef(
                a.frames.get(0).frameId(), 2L, new TickRange(0L, 1L), HASH,
                "frames/frame-0.json", HASH, 1L,
                List.of(new DurablePayloadRef("world/world-0.bin", HASH, 2L, 0)),
                List.of(payload(1, "players/player-0.bin")))));
        DurableBatchManifest mb = b.buildWithHash();
        assertNotEquals(ma.manifestHash(), mb.manifestHash());
    }

    @Test
    void tamperWorldPayloadPathChangesHash() {
        Builder2 a = builder2();
        DurableBatchManifest ma = a.buildWithHash();
        Builder2 b = builder2();
        b.frames = new ArrayList<>(List.of(new DurableFrameRef(
                a.frames.get(0).frameId(), 2L, new TickRange(0L, 1L), HASH,
                "frames/frame-0.json", HASH, 1L,
                List.of(payload(0, "world/world-renamed.bin")),
                List.of(payload(1, "players/player-0.bin")))));
        DurableBatchManifest mb = b.buildWithHash();
        assertNotEquals(ma.manifestHash(), mb.manifestHash());
    }

    @Test
    void tamperWorldPayloadHashChangesHash() {
        Builder2 a = builder2();
        DurableBatchManifest ma = a.buildWithHash();
        Builder2 b = builder2();
        b.frames = new ArrayList<>(List.of(new DurableFrameRef(
                a.frames.get(0).frameId(), 2L, new TickRange(0L, 1L), HASH,
                "frames/frame-0.json", HASH, 1L,
                List.of(new DurablePayloadRef("world/world-0.bin",
                        "0000000000000000000000000000000000000000000000000000000000000001",
                        1L, 0)),
                List.of(payload(1, "players/player-0.bin")))));
        DurableBatchManifest mb = b.buildWithHash();
        assertNotEquals(ma.manifestHash(), mb.manifestHash());
    }

    @Test
    void tamperWorldPayloadIndexChangesHash() {
        Builder2 a = builder2();
        DurableBatchManifest ma = a.buildWithHash();
        Builder2 b = builder2();
        b.frames = new ArrayList<>(List.of(new DurableFrameRef(
                a.frames.get(0).frameId(), 2L, new TickRange(0L, 1L), HASH,
                "frames/frame-0.json", HASH, 1L,
                List.of(new DurablePayloadRef("world/world-0.bin", HASH, 1L, 5)),
                List.of(payload(1, "players/player-0.bin")))));
        DurableBatchManifest mb = b.buildWithHash();
        assertNotEquals(ma.manifestHash(), mb.manifestHash());
    }

    @Test
    void tamperPlayerPayloadCountChangesHash() {
        Builder2 a = builder2();
        DurableBatchManifest ma = a.buildWithHash();
        Builder2 b = builder2();
        b.frames = new ArrayList<>(List.of(new DurableFrameRef(
                a.frames.get(0).frameId(), 2L, new TickRange(0L, 1L), HASH,
                "frames/frame-0.json", HASH, 1L,
                List.of(payload(0, "world/world-0.bin")),
                List.of())));
        DurableBatchManifest mb = b.buildWithHash();
        assertNotEquals(ma.manifestHash(), mb.manifestHash());
    }

    @Test
    void tamperPlayerPayloadHashChangesHash() {
        Builder2 a = builder2();
        DurableBatchManifest ma = a.buildWithHash();
        Builder2 b = builder2();
        b.frames = new ArrayList<>(List.of(new DurableFrameRef(
                a.frames.get(0).frameId(), 2L, new TickRange(0L, 1L), HASH,
                "frames/frame-0.json", HASH, 1L,
                List.of(payload(0, "world/world-0.bin")),
                List.of(new DurablePayloadRef("players/player-0.bin",
                        "0000000000000000000000000000000000000000000000000000000000000001",
                        1L, 1)))));
        DurableBatchManifest mb = b.buildWithHash();
        assertNotEquals(ma.manifestHash(), mb.manifestHash());
    }

    @Test
    void tamperCreatedAtChangesHash() {
        Builder2 b = builder2();
        DurableBatchManifest a = b.buildWithHash();
        b.createdAt = Instant.parse("2027-01-01T00:00:00Z");
        DurableBatchManifest c = b.buildWithHash();
        assertNotEquals(a.manifestHash(), c.manifestHash());
    }

    @Test
    void rejectRevisionOverflow() {
        Builder2 b = builder2();
        b.baseRevision = Long.MAX_VALUE;
        b.frames = new ArrayList<>(List.of(new DurableFrameRef(
                UUID.randomUUID(), Long.MAX_VALUE, new TickRange(0L, 1L), HASH,
                "frames/frame-0.json", HASH, 1L,
                List.of(payload(0, "world/world-0.bin")),
                List.of(payload(1, "players/player-0.bin")))));
        assertThrows(IllegalArgumentException.class, b::buildWithHash);
    }

    @Test
    void rejectTickOverflow() {
        Builder2 b = builder2();
        b.startTick = Long.MAX_VALUE;
        b.frames = new ArrayList<>(List.of(new DurableFrameRef(
                UUID.randomUUID(), 2L, new TickRange(Long.MAX_VALUE - 1, Long.MAX_VALUE),
                HASH, "frames/frame-0.json", HASH, 1L,
                List.of(payload(0, "world/world-0.bin")),
                List.of(payload(1, "players/player-0.bin")))));
        assertThrows(IllegalArgumentException.class, b::buildWithHash);
    }

    @Test
    void hashDoesNotCoverManifestHashItself() {
        Builder2 a = builder2();
        DurableBatchManifest ma = a.buildWithHash();
        Builder2 b = builder2();
        DurableBatchManifest mb = b.buildWithHash();
        DurableBatchManifest wrong = new DurableBatchManifest(
                mb.protocolVersion(), mb.batchId(), mb.worldId(), mb.shardId(),
                mb.baseSnapshotId(), mb.baseRevision(), mb.endRevision(),
                mb.startTick(), mb.endTick(), mb.previousBatchHash(), mb.frames(),
                mb.createdAt(),
                "0000000000000000000000000000000000000000000000000000000000000001");
        assertEquals(mb.manifestHash(), wrong.withComputedHash().manifestHash());
    }
}