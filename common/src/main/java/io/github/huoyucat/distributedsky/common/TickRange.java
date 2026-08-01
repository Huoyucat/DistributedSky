package io.github.huoyucat.distributedsky.common;

public record TickRange(long fromInclusive, long toExclusive) {
    public TickRange {
        if (fromInclusive < 0 || toExclusive <= fromInclusive) {
            throw new IllegalArgumentException("Invalid tick range");
        }
    }

    public long length() {
        return toExclusive - fromInclusive;
    }

    public void requireFrameLength() throws ProtocolException {
        if (length() != ProtocolConstants.FRAME_TICKS) {
            throw new ProtocolException("TickFrame must contain exactly "
                    + ProtocolConstants.FRAME_TICKS + " ticks");
        }
    }
}
