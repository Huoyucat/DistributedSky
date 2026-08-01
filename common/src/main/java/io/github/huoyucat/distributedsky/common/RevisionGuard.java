package io.github.huoyucat.distributedsky.common;

import java.util.UUID;

public final class RevisionGuard {
    private RevisionGuard() {
    }

    public static void requireCurrent(UUID expectedJob,
                                      long expectedRevision,
                                      UUID actualJob,
                                      long actualRevision) throws ProtocolException {
        if (!expectedJob.equals(actualJob)) {
            throw new ProtocolException("Wrong jobId: expected " + expectedJob + ", got " + actualJob);
        }
        if (expectedRevision != actualRevision) {
            throw new ProtocolException("Stale revision: expected " + expectedRevision
                    + ", got " + actualRevision);
        }
    }
}
