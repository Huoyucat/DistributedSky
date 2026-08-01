package io.github.huoyucat.distributedsky.common;

/**
 * Compact payload for vanilla effects whose semantic data is one or two
 * integers, such as entity animation and level/block events.
 */
public record IntegerEffectPayload(int first, int second, String registryId) {
    public IntegerEffectPayload {
        if (registryId != null && registryId.isBlank()) {
            throw new IllegalArgumentException("registryId cannot be blank");
        }
    }
}
