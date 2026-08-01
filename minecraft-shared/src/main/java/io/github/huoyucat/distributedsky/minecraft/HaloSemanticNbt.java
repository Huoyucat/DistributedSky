package io.github.huoyucat.distributedsky.minecraft;

import io.github.huoyucat.distributedsky.common.ComponentKind;
import io.github.huoyucat.distributedsky.common.ProtocolConstants;
import net.minecraft.nbt.CompoundTag;

import java.io.IOException;
import java.util.Objects;

/**
 * Stable hash projection for read-only halo verification.
 *
 * <p>Vanilla rewrites {@code LastUpdate} whenever a loaded chunk is saved,
 * even when no gameplay state in that chunk changed. It is storage bookkeeping,
 * not shard-owned state, so hashing it makes an autosave look like an illegal
 * halo mutation. All gameplay-bearing NBT remains covered.</p>
 */
public final class HaloSemanticNbt {
    private HaloSemanticNbt() {
    }

    public static String stateHash(ComponentKind kind, CompoundTag source)
            throws IOException {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(source, "source");
        CompoundTag semantic = source.copy();
        if (kind == ComponentKind.CHUNK) {
            stripChunkSaveBookkeeping(semantic);
            semantic.getCompound("Level")
                    .ifPresent(HaloSemanticNbt::stripChunkSaveBookkeeping);
        }
        return CanonicalNbt.stateHash(semantic);
    }

    public static String stateHash(
            ComponentKind kind, boolean absent, byte[] payload)
            throws IOException {
        if (absent) {
            return ProtocolConstants.ABSENT_HASH;
        }
        return stateHash(kind, CanonicalNbt.decodePayload(payload));
    }

    private static void stripChunkSaveBookkeeping(CompoundTag chunk) {
        chunk.remove("LastUpdate");
    }
}
