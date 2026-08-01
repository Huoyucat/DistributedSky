package io.github.huoyucat.distributedsky.common;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DurableFrameRefTest {

    private static final String HASH =
            "cf45448965c7c9754ed5e1f74c79c4cd112ebee7d505673ea2bc3ca21953b905";
    private static final UUID FRAME_ID = UUID.randomUUID();
    private static final TickRange TICK = new TickRange(100L, 101L);
    private static final String METADATA_PATH = "metadata/frame.json";

    private static DurablePayloadRef payload(int index, String path) {
        return new DurablePayloadRef(path, HASH, 1L, index);
    }

    private static Builder builder() {
        return new Builder();
    }

    static class Builder {
        UUID frameId = FRAME_ID;
        long stateRevision = 2L;
        TickRange tickRange = TICK;
        String frameHash = HASH;
        String metadataPath = METADATA_PATH;
        String metadataHash = HASH;
        long metadataLength = 1L;
        List<DurablePayloadRef> worldPayloads = new ArrayList<>();
        List<DurablePayloadRef> playerPayloads = new ArrayList<>();

        DurableFrameRef build() {
            return new DurableFrameRef(frameId, stateRevision, tickRange, frameHash,
                    metadataPath, metadataHash, metadataLength, worldPayloads, playerPayloads);
        }
    }

    @Test
    void acceptsValidFrame() {
        Builder b = builder();
        b.worldPayloads.add(payload(0, "region/r.0.0.mca"));
        b.worldPayloads.add(payload(1, "entities/r.0.0.mca"));
        b.playerPayloads.add(payload(2, "players/a.json"));
        DurableFrameRef frame = b.build();
        assertEquals(2, frame.worldPayloads().size());
        assertEquals(1, frame.playerPayloads().size());
    }

    @Test
    void defensiveCopiesInputs() {
        Builder b = builder();
        List<DurablePayloadRef> world = new ArrayList<>();
        world.add(payload(0, "region/r.0.0.mca"));
        List<DurablePayloadRef> player = new ArrayList<>();
        DurableFrameRef frame = new DurableFrameRef(FRAME_ID, 2L, TICK, HASH,
                METADATA_PATH, HASH, 1L, world, player);
        world.add(payload(1, "entities/r.0.0.mca"));
        assertEquals(1, frame.worldPayloads().size());
    }

    @Test
    void returnsImmutableLists() {
        Builder b = builder();
        b.worldPayloads.add(payload(0, "region/r.0.0.mca"));
        DurableFrameRef frame = b.build();
        assertThrows(UnsupportedOperationException.class,
                () -> frame.worldPayloads().add(payload(1, "entities/r.0.0.mca")));
        assertThrows(UnsupportedOperationException.class,
                () -> frame.playerPayloads().add(payload(1, "entities/r.0.0.mca")));
    }

    @Test
    void rejectsUnsortedWorldPayloads() {
        Builder b = builder();
        b.worldPayloads.add(payload(1, "entities/r.0.0.mca"));
        b.worldPayloads.add(payload(0, "region/r.0.0.mca"));
        assertThrows(IllegalArgumentException.class, b::build);
    }

    @Test
    void rejectsUnsortedPlayerPayloads() {
        Builder b = builder();
        b.playerPayloads.add(payload(1, "players/b.json"));
        b.playerPayloads.add(payload(0, "players/a.json"));
        assertThrows(IllegalArgumentException.class, b::build);
    }

    @Test
    void rejectsDuplicatePathAcrossLists() {
        Builder b = builder();
        b.worldPayloads.add(payload(0, "shared/data.bin"));
        b.playerPayloads.add(payload(1, "shared/data.bin"));
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, b::build);
        assertTrue(ex.getMessage().contains("duplicate relativePath"));
    }

    @Test
    void rejectsDuplicateIndexAcrossLists() {
        Builder b = builder();
        b.worldPayloads.add(payload(0, "region/r.0.0.mca"));
        b.playerPayloads.add(payload(0, "players/a.json"));
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, b::build);
        assertTrue(ex.getMessage().contains("duplicate payloadIndex"));
    }

    @Test
    void rejectsDuplicatePathWithinList() {
        Builder b = builder();
        b.worldPayloads.add(payload(0, "region/r.0.0.mca"));
        b.worldPayloads.add(payload(1, "region/r.0.0.mca"));
        assertThrows(IllegalArgumentException.class, b::build);
    }

    @Test
    void rejectsDuplicateIndexWithinList() {
        Builder b = builder();
        b.worldPayloads.add(payload(0, "region/r.0.0.mca"));
        b.worldPayloads.add(payload(0, "entities/r.0.0.mca"));
        assertThrows(IllegalArgumentException.class, b::build);
    }

    @Test
    void rejectsStateRevisionBelowTwo() {
        Builder b = builder();
        b.stateRevision = 1L;
        assertThrows(IllegalArgumentException.class, b::build);
    }

    @Test
    void rejectsTickRangeTooLong() {
        Builder b = builder();
        b.tickRange = new TickRange(100L, 102L);
        assertThrows(IllegalArgumentException.class, b::build);
    }

    @Test
    void rejectsNullFrameId() {
        assertThrows(NullPointerException.class,
                () -> new DurableFrameRef(null, 2L, TICK, HASH, METADATA_PATH, HASH, 1L,
                        List.of(), List.of()));
    }

    @Test
    void rejectsNullTickRange() {
        assertThrows(NullPointerException.class,
                () -> new DurableFrameRef(FRAME_ID, 2L, null, HASH, METADATA_PATH, HASH, 1L,
                        List.of(), List.of()));
    }

    @Test
    void rejectsNullFrameHash() {
        assertThrows(NullPointerException.class,
                () -> new DurableFrameRef(FRAME_ID, 2L, TICK, null, METADATA_PATH, HASH, 1L,
                        List.of(), List.of()));
    }

    @Test
    void rejectsBadFrameHash() {
        Builder b = builder();
        b.frameHash = "CF45448965C7C9754ED5E1F74C79C4CD112EBEE7D505673EA2BC3CA21953B905";
        assertThrows(IllegalArgumentException.class, b::build);
    }

    @Test
    void rejectsNullMetadataPath() {
        assertThrows(NullPointerException.class,
                () -> new DurableFrameRef(FRAME_ID, 2L, TICK, HASH, null, HASH, 1L,
                        List.of(), List.of()));
    }

    @Test
    void rejectsMetadataPathNotJson() {
        Builder b = builder();
        b.metadataPath = "metadata/frame.bin";
        assertThrows(IllegalArgumentException.class, b::build);
    }

    @Test
    void rejectsMetadataAbsolutePath() {
        Builder b = builder();
        b.metadataPath = "/metadata/frame.json";
        assertThrows(IllegalArgumentException.class, b::build);
    }

    @Test
    void rejectsMetadataBackslashPath() {
        Builder b = builder();
        b.metadataPath = "metadata\\frame.json";
        assertThrows(IllegalArgumentException.class, b::build);
    }

    @Test
    void rejectsMetadataDotSegment() {
        Builder b = builder();
        b.metadataPath = "metadata/./frame.json";
        assertThrows(IllegalArgumentException.class, b::build);
    }

    @Test
    void rejectsBadMetadataHash() {
        Builder b = builder();
        b.metadataHash = "CF45448965C7C9754ED5E1F74C79C4CD112EBEE7D505673EA2BC3CA21953B905";
        assertThrows(IllegalArgumentException.class, b::build);
    }

    @Test
    void rejectsZeroMetadataLength() {
        Builder b = builder();
        b.metadataLength = 0L;
        assertThrows(IllegalArgumentException.class, b::build);
    }

    @Test
    void rejectsMetadataLengthOverMax() {
        Builder b = builder();
        b.metadataLength = (long) ProtocolConstants.MAX_WIRE_METADATA_BYTES + 1L;
        assertThrows(IllegalArgumentException.class, b::build);
    }

    @Test
    void acceptsMetadataLengthAtMax() {
        Builder b = builder();
        b.metadataLength = (long) ProtocolConstants.MAX_WIRE_METADATA_BYTES;
        b.build();
    }

    @Test
    void rejectsNullWorldPayloads() {
        assertThrows(NullPointerException.class,
                () -> new DurableFrameRef(FRAME_ID, 2L, TICK, HASH, METADATA_PATH, HASH, 1L,
                        null, List.of()));
    }

    @Test
    void rejectsNullPlayerPayloads() {
        assertThrows(NullPointerException.class,
                () -> new DurableFrameRef(FRAME_ID, 2L, TICK, HASH, METADATA_PATH, HASH, 1L,
                        List.of(), null));
    }
}