package io.github.huoyucat.distributedsky.minecraft;

import io.github.huoyucat.distributedsky.common.SnapshotHash;
import net.minecraft.nbt.CollectionTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Protocol-v2 NBT canonicalization. Compounds are ordered by key. Lists retain
 * vanilla order except well-known unordered entity/POI/block-entity records,
 * which are ordered by their recursively canonical bytes.
 */
public final class CanonicalNbt {
    private CanonicalNbt() {
    }

    public static byte[] encodePayload(CompoundTag tag) throws IOException {
        try (ByteArrayOutputStream bytes = new ByteArrayOutputStream();
             DataOutputStream output = new DataOutputStream(bytes)) {
            NbtIo.write(tag, output);
            output.flush();
            return bytes.toByteArray();
        }
    }

    public static CompoundTag decodePayload(byte[] payload) throws IOException {
        try (DataInputStream input = new DataInputStream(new ByteArrayInputStream(payload))) {
            return NbtIo.read(input);
        }
    }

    public static String stateHash(CompoundTag tag) throws IOException {
        try (ByteArrayOutputStream bytes = new ByteArrayOutputStream();
             DataOutputStream output = new DataOutputStream(bytes)) {
            writeCanonical(tag, output, "");
            output.flush();
            return SnapshotHash.sha256(bytes.toByteArray());
        }
    }

    private static void writeCanonical(Tag tag, DataOutputStream output, String path)
            throws IOException {
        output.writeByte(tag.getId());
        if (tag instanceof CompoundTag compound) {
            List<String> keys = compound.keySet().stream().sorted().toList();
            output.writeInt(keys.size());
            for (String key : keys) {
                output.writeUTF(key);
                writeCanonical(compound.get(key), output, path + "/" + key);
            }
            return;
        }
        if (tag instanceof CollectionTag collection) {
            List<Tag> values = new ArrayList<>(collection.size());
            for (Tag value : collection) {
                values.add(value);
            }
            if (isUnorderedRecordList(path) && values.stream()
                    .allMatch(CompoundTag.class::isInstance)) {
                values.sort(Comparator
                        .comparing((Tag value) ->
                                recordSortKey(path, (CompoundTag) value))
                        .thenComparing(
                                CanonicalNbt::uncheckedCanonicalBytes,
                                CanonicalNbt::compareUnsigned));
            }
            output.writeInt(values.size());
            for (Tag value : values) {
                writeCanonical(value, output, path + "[]");
            }
            return;
        }
        tag.write(output);
    }

    private static boolean isUnorderedRecordList(String path) {
        return path.endsWith("/Entities")
                || path.endsWith("/entities")
                || path.endsWith("/block_entities")
                || path.endsWith("/Records");
    }

    private static String recordSortKey(String path, CompoundTag record) {
        if (path.endsWith("/Entities") || path.endsWith("/entities")) {
            int[] uuid = record.getIntArray("UUID").orElse(new int[0]);
            if (uuid.length > 0) {
                return "uuid:" + java.util.Arrays.stream(uuid)
                        .mapToObj(value -> "%08x".formatted(value))
                        .collect(java.util.stream.Collectors.joining());
            }
            return "uuid:" + record.getStringOr("UUID", "");
        }
        if (path.endsWith("/Records")) {
            int[] position = record.getIntArray("pos").orElse(new int[0]);
            if (position.length > 0) {
                return "pos:" + java.util.Arrays.toString(position);
            }
            return "pos:" + record.getLongOr("pos", Long.MIN_VALUE);
        }
        return "block:"
                + record.getIntOr("x", Integer.MIN_VALUE) + ":"
                + record.getIntOr("y", Integer.MIN_VALUE) + ":"
                + record.getIntOr("z", Integer.MIN_VALUE);
    }

    private static byte[] uncheckedCanonicalBytes(Tag tag) {
        try (ByteArrayOutputStream bytes = new ByteArrayOutputStream();
             DataOutputStream output = new DataOutputStream(bytes)) {
            writeCanonical(tag, output, "");
            output.flush();
            return bytes.toByteArray();
        } catch (IOException exception) {
            throw new IllegalStateException("Could not canonicalize in-memory NBT", exception);
        }
    }

    private static int compareUnsigned(byte[] left, byte[] right) {
        int length = Math.min(left.length, right.length);
        for (int index = 0; index < length; index++) {
            int order = Integer.compare(Byte.toUnsignedInt(left[index]),
                    Byte.toUnsignedInt(right[index]));
            if (order != 0) {
                return order;
            }
        }
        return Integer.compare(left.length, right.length);
    }
}
