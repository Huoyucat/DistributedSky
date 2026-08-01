package io.github.huoyucat.distributedsky.common;

public enum ShardLifecycleState {
    REGISTERED,
    FROZEN,
    LEASED,
    COMMITTING,
    PAUSED,
    FAILED;

    public boolean freezesHalo() {
        return this == FROZEN || this == LEASED || this == COMMITTING || this == FAILED;
    }
}
