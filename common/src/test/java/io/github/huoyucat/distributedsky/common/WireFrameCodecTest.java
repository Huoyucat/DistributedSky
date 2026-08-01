package io.github.huoyucat.distributedsky.common;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class WireFrameCodecTest {
    @Test
    void roundTripsLengthPrefixedMetadataAndBinaryPayloads() throws Exception {
        WireFrame expected = new WireFrame(
                WireMessageType.TICK_RESULT,
                UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa"),
                "{\"frame\":1}".getBytes(java.nio.charset.StandardCharsets.UTF_8),
                List.of(new byte[]{1, 2, 3}, new byte[]{4, 5}));
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        WireFrameCodec.write(bytes, expected);
        WireFrame actual = WireFrameCodec.read(
                new ByteArrayInputStream(bytes.toByteArray()));
        assertEquals(expected.type(), actual.type());
        assertEquals(expected.correlationId(), actual.correlationId());
        assertArrayEquals(expected.metadata(), actual.metadata());
        assertArrayEquals(expected.payloads().get(0), actual.payloads().get(0));
        assertArrayEquals(expected.payloads().get(1), actual.payloads().get(1));
    }

    @Test
    void rejectsBadMagicAndTruncatedPayload() throws Exception {
        assertThrows(ProtocolException.class, () -> WireFrameCodec.read(
                new ByteArrayInputStream(new byte[]{0, 0, 0, 0})));

        WireFrame frame = new WireFrame(
                WireMessageType.SNAPSHOT,
                UUID.randomUUID(),
                new byte[0],
                List.of(new byte[]{1, 2, 3}));
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        WireFrameCodec.write(bytes, frame);
        byte[] truncated = java.util.Arrays.copyOf(
                bytes.toByteArray(), bytes.size() - 1);
        assertThrows(EOFException.class, () ->
                WireFrameCodec.read(new ByteArrayInputStream(truncated)));
    }
}
