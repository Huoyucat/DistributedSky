package io.github.huoyucat.distributedsky.common;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DurablePayloadRefTest {

    private static final String VALID_HASH =
            "cf45448965c7c9754ed5e1f74c79c4cd112ebee7d505673ea2bc3ca21953b905";
    private static final String VALID_PATH = "region/r.0.0.mca";

    private static DurablePayloadRef ref(int index, String path) {
        return new DurablePayloadRef(path, VALID_HASH, 1L, index);
    }

    @Test
    void acceptsValidReference() {
        DurablePayloadRef value = new DurablePayloadRef(VALID_PATH, VALID_HASH, 1L, 0);
        assertEquals(VALID_PATH, value.relativePath());
        assertEquals(VALID_HASH, value.payloadHash());
        assertEquals(1L, value.payloadLength());
        assertEquals(0, value.payloadIndex());
    }

    @Test
    void sortsByIndexThenByPath() {
        List<DurablePayloadRef> refs = new ArrayList<>(List.of(
                ref(2, "alpha"),
                ref(0, "zeta"),
                ref(0, "alpha"),
                ref(1, "beta"),
                ref(0, "beta")
        ));
        Collections.shuffle(refs);
        Collections.sort(refs);
        assertEquals(List.of(
                ref(0, "alpha"),
                ref(0, "beta"),
                ref(0, "zeta"),
                ref(1, "beta"),
                ref(2, "alpha")
        ), refs);
    }

    @Test
    void rejectsAbsolutePath() {
        assertThrows(IllegalArgumentException.class,
                () -> new DurablePayloadRef("/region/r.0.0.mca", VALID_HASH, 1L, 0));
    }

    @Test
    void rejectsBackslash() {
        assertThrows(IllegalArgumentException.class,
                () -> new DurablePayloadRef("region\\r.0.0.mca", VALID_HASH, 1L, 0));
    }

    @Test
    void rejectsEmptySegment() {
        assertThrows(IllegalArgumentException.class,
                () -> new DurablePayloadRef("region//r.0.0.mca", VALID_HASH, 1L, 0));
    }

    @Test
    void rejectsLeadingEmptySegment() {
        assertThrows(IllegalArgumentException.class,
                () -> new DurablePayloadRef("/region", VALID_HASH, 1L, 0));
    }

    @Test
    void rejectsTrailingEmptySegment() {
        assertThrows(IllegalArgumentException.class,
                () -> new DurablePayloadRef("region/", VALID_HASH, 1L, 0));
    }

    @Test
    void rejectsEmptyPath() {
        assertThrows(IllegalArgumentException.class,
                () -> new DurablePayloadRef("", VALID_HASH, 1L, 0));
    }

    @Test
    void rejectsDotSegment() {
        assertThrows(IllegalArgumentException.class,
                () -> new DurablePayloadRef("region/./r.0.0.mca", VALID_HASH, 1L, 0));
    }

    @Test
    void rejectsDotDotSegment() {
        assertThrows(IllegalArgumentException.class,
                () -> new DurablePayloadRef("region/../r.0.0.mca", VALID_HASH, 1L, 0));
    }

    @Test
    void rejectsControlCharacter() {
        assertThrows(IllegalArgumentException.class,
                () -> new DurablePayloadRef("region\t r.0.0.mca", VALID_HASH, 1L, 0));
    }

    @Test
    void rejectsUppercaseHash() {
        assertThrows(IllegalArgumentException.class,
                () -> new DurablePayloadRef(VALID_PATH,
                        "CF45448965C7C9754ED5E1F74C79C4CD112EBEE7D505673EA2BC3CA21953B905",
                        1L, 0));
    }

    @Test
    void rejectsTooShortHash() {
        assertThrows(IllegalArgumentException.class,
                () -> new DurablePayloadRef(VALID_PATH, "cf45448965c7c975", 1L, 0));
    }

    @Test
    void rejectsZeroLength() {
        assertThrows(IllegalArgumentException.class,
                () -> new DurablePayloadRef(VALID_PATH, VALID_HASH, 0L, 0));
    }

    @Test
    void rejectsNegativeLength() {
        assertThrows(IllegalArgumentException.class,
                () -> new DurablePayloadRef(VALID_PATH, VALID_HASH, -1L, 0));
    }

    @Test
    void rejectsLengthOverMax() {
        long over = (long) ProtocolConstants.MAX_WIRE_PAYLOAD_BYTES + 1L;
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> new DurablePayloadRef(VALID_PATH, VALID_HASH, over, 0));
        assertTrue(ex.getMessage().contains("payloadLength"));
    }

    @Test
    void acceptsLengthAtMax() {
        new DurablePayloadRef(VALID_PATH, VALID_HASH,
                (long) ProtocolConstants.MAX_WIRE_PAYLOAD_BYTES, 0);
    }

    @Test
    void rejectsNegativeIndex() {
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> new DurablePayloadRef(VALID_PATH, VALID_HASH, 1L, -1));
        assertTrue(ex.getMessage().contains("payloadIndex"));
    }

    @Test
    void rejectsIndexAtMax() {
        int over = ProtocolConstants.MAX_WIRE_PAYLOADS;
        assertThrows(IllegalArgumentException.class,
                () -> new DurablePayloadRef(VALID_PATH, VALID_HASH, 1L, over));
    }

    @Test
    void acceptsIndexAtMaxMinusOne() {
        int maxIndex = ProtocolConstants.MAX_WIRE_PAYLOADS - 1;
        new DurablePayloadRef(VALID_PATH, VALID_HASH, 1L, maxIndex);
    }
}