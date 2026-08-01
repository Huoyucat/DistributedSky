package io.github.huoyucat.distributedsky.common;

import java.util.Objects;

/**
 * Registry-addressed sound. Entity-attached sounds use ClientEffect.entityUuid;
 * positional sounds use the coordinates in this payload.
 */
public record SoundEffectPayload(
        String soundId,
        String source,
        double x,
        double y,
        double z,
        float volume,
        float pitch,
        long seed
) {
    public SoundEffectPayload {
        Objects.requireNonNull(soundId, "soundId");
        Objects.requireNonNull(source, "source");
        if (soundId.isBlank() || source.isBlank()
                || !Double.isFinite(x) || !Double.isFinite(y)
                || !Double.isFinite(z) || !Float.isFinite(volume)
                || !Float.isFinite(pitch)) {
            throw new IllegalArgumentException("Invalid sound effect");
        }
    }
}
