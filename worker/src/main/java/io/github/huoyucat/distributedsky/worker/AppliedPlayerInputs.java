package io.github.huoyucat.distributedsky.worker;

import java.util.Arrays;

public record AppliedPlayerInputs(
        long lastAppliedSeq,
        long[] appliedSeqs,
        long[] rejectedSeqs
) {
    public AppliedPlayerInputs {
        appliedSeqs = Arrays.copyOf(appliedSeqs, appliedSeqs.length);
        rejectedSeqs = Arrays.copyOf(rejectedSeqs, rejectedSeqs.length);
    }

    @Override
    public long[] appliedSeqs() {
        return Arrays.copyOf(appliedSeqs, appliedSeqs.length);
    }

    @Override
    public long[] rejectedSeqs() {
        return Arrays.copyOf(rejectedSeqs, rejectedSeqs.length);
    }
}
