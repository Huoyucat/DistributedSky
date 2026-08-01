package io.github.huoyucat.distributedsky.minecraft;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.RegistryOps;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.ItemStack;

import java.io.IOException;
import java.util.Set;

/**
 * Canonical NBT wire payload for a creative inventory slot mutation.
 */
public final class CreativeSlotPayloadCodec {
    private static final int FORMAT_VERSION = 1;
    private static final Set<String> FIELDS =
            Set.of("formatVersion", "slot", "stack");

    private CreativeSlotPayloadCodec() {
    }

    public static byte[] encode(
            MinecraftServer server, int slot, ItemStack stack)
            throws IOException {
        requireSlot(slot);
        RegistryOps<Tag> ops =
                RegistryOps.create(NbtOps.INSTANCE, server.registryAccess());
        CompoundTag root = new CompoundTag();
        root.putInt("formatVersion", FORMAT_VERSION);
        root.putInt("slot", slot);
        root.put("stack", ItemStack.OPTIONAL_CODEC
                .encodeStart(ops, stack)
                .getOrThrow());
        return CanonicalNbt.encodePayload(root);
    }

    /** Matches the slot predicate used by vanilla's creative packet handler. */
    public static boolean isMutableSlot(int slot) {
        return slot == -1 || (slot >= 1 && slot <= 45);
    }

    public static CreativeSlotMutation decode(
            MinecraftServer server, byte[] payload)
            throws IOException {
        CompoundTag root = CanonicalNbt.decodePayload(payload);
        if (!root.keySet().equals(FIELDS)
                || root.getIntOr("formatVersion", -1) != FORMAT_VERSION) {
            throw new IOException(
                    "Invalid creative-slot payload schema");
        }
        int slot = root.getIntOr("slot", Integer.MIN_VALUE);
        requireSlot(slot);
        Tag item = root.get("stack");
        if (item == null) {
            throw new IOException("Creative-slot payload omitted stack");
        }
        RegistryOps<Tag> ops =
                RegistryOps.create(NbtOps.INSTANCE, server.registryAccess());
        ItemStack stack = ItemStack.OPTIONAL_CODEC
                .parse(ops, item)
                .getOrThrow();
        return new CreativeSlotMutation(slot, stack);
    }

    private static void requireSlot(int slot) {
        if (!isMutableSlot(slot)) {
            throw new IllegalArgumentException(
                    "Creative slot must be -1 or in 1..45");
        }
    }

    public record CreativeSlotMutation(int slot, ItemStack stack) {
        public CreativeSlotMutation {
            stack = stack.copy();
        }

        @Override
        public ItemStack stack() {
            return stack.copy();
        }
    }
}
