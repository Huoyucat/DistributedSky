package io.github.huoyucat.distributedsky.minecraft;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.entity.BlockEntityType;

import java.io.IOException;
import java.util.Set;

/**
 * Process-independent payload for a vanilla block-entity update packet.
 * Numeric registry ids and raw packet bytes are deliberately excluded.
 */
public final class BlockEntityEffectCodec {
    private static final int FORMAT_VERSION = 1;
    private static final Set<String> FIELDS =
            Set.of("formatVersion", "type", "tag");

    private BlockEntityEffectCodec() {
    }

    public static byte[] encode(
            BlockEntityType<?> type, CompoundTag tag) throws IOException {
        Identifier typeId = BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(type);
        if (typeId == null) {
            throw new IOException("Unregistered block-entity type");
        }
        CompoundTag root = new CompoundTag();
        root.putInt("formatVersion", FORMAT_VERSION);
        root.putString("type", typeId.toString());
        root.put("tag", tag.copy());
        return CanonicalNbt.encodePayload(root);
    }

    public static Decoded decode(byte[] payload) throws IOException {
        CompoundTag root = CanonicalNbt.decodePayload(payload);
        if (!root.keySet().equals(FIELDS)
                || root.getIntOr("formatVersion", -1) != FORMAT_VERSION) {
            throw new IOException("Invalid block-entity effect schema");
        }
        String typeId = root.getStringOr("type", "");
        Identifier identifier = Identifier.tryParse(typeId);
        if (identifier == null
                || BuiltInRegistries.BLOCK_ENTITY_TYPE
                .getOptional(identifier)
                .isEmpty()) {
            throw new IOException(
                    "Unknown block-entity effect type: " + typeId);
        }
        CompoundTag tag = root.getCompound("tag")
                .orElseThrow(() -> new IOException(
                        "Block-entity effect omitted tag"));
        return new Decoded(identifier, tag);
    }

    public record Decoded(Identifier typeId, CompoundTag tag) {
        public Decoded {
            tag = tag.copy();
        }

        @Override
        public CompoundTag tag() {
            return tag.copy();
        }
    }
}
