package io.github.huoyucat.distributedsky.common;

public record PlayerHotbarPayload(int slot) {
    public PlayerHotbarPayload {
        if (slot < 0 || slot >= 9) {
            throw new IllegalArgumentException("Hotbar slot must be in 0..8");
        }
    }
}
