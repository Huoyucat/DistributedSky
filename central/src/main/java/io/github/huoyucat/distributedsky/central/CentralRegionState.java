package io.github.huoyucat.distributedsky.central;

public enum CentralRegionState {
    ACTIVE,
    PREPARING,
    FROZEN,
    EXPORTED,
    IMPORTING,
    FAILED;

    public boolean blocksRegion() {
        return this == FROZEN || this == EXPORTED || this == IMPORTING || this == FAILED;
    }
}
