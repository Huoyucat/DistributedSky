package io.github.huoyucat.distributedsky.minecraft;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.world.level.block.state.BlockState;

import java.io.IOException;
import java.util.Set;

/**
 * Stable NBT payload for a single mirror block-state update.
 */
public final class BlockStateEffectCodec {
    private static final int FORMAT_VERSION = 1;
    private static final Set<String> FIELDS =
            Set.of("formatVersion", "state");

    private BlockStateEffectCodec() {
    }

    public static byte[] encode(BlockState state) throws IOException {
        CompoundTag root = new CompoundTag();
        root.putInt("formatVersion", FORMAT_VERSION);
        root.put("state", BlockState.CODEC
                .encodeStart(NbtOps.INSTANCE, state)
                .getOrThrow());
        return CanonicalNbt.encodePayload(root);
    }

    public static BlockState decode(byte[] payload) throws IOException {
        CompoundTag root = CanonicalNbt.decodePayload(payload);
        if (!root.keySet().equals(FIELDS)
                || root.getIntOr("formatVersion", -1) != FORMAT_VERSION) {
            throw new IOException("Invalid block-state effect schema");
        }
        Tag state = root.get("state");
        if (state == null) {
            throw new IOException("Block-state effect omitted state");
        }
        return BlockState.CODEC.parse(NbtOps.INSTANCE, state).getOrThrow();
    }
}
