package io.github.huoyucat.distributedsky.common;

public final class BuildFingerprint {
    private BuildFingerprint() {
    }

    public static String current() {
        return SnapshotHash.sha256(
                "distributed-sky-protocol=" + ProtocolConstants.PROTOCOL_VERSION
                        + ";minecraft=26.2"
                        + ";fabric-loader=0.19.3"
                        + ";fabric-api=0.154.2+26.2"
                        + ";mod=" + ProtocolConstants.VERSION);
    }
}
