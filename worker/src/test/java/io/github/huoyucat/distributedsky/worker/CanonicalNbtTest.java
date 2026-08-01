package io.github.huoyucat.distributedsky.worker;

import io.github.huoyucat.distributedsky.minecraft.CanonicalNbt;
import io.github.huoyucat.distributedsky.minecraft.HaloSemanticNbt;
import io.github.huoyucat.distributedsky.common.ComponentKind;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CanonicalNbtTest {
    @Test
    void compoundKeysAndEntityRecordsHaveStableOrder() throws Exception {
        CompoundTag first = new CompoundTag();
        first.putInt("z", 9);
        first.putString("a", "value");
        CompoundTag second = new CompoundTag();
        second.putString("a", "value");
        second.putInt("z", 9);
        assertEquals(CanonicalNbt.stateHash(first), CanonicalNbt.stateHash(second));

        CompoundTag entityA = new CompoundTag();
        entityA.putString("UUID", "00000000-0000-0000-0000-000000000001");
        CompoundTag entityB = new CompoundTag();
        entityB.putString("UUID", "00000000-0000-0000-0000-000000000002");
        ListTag forward = new ListTag();
        forward.add(entityA);
        forward.add(entityB);
        ListTag reverse = new ListTag();
        reverse.add(entityB.copy());
        reverse.add(entityA.copy());
        CompoundTag forwardRoot = new CompoundTag();
        forwardRoot.put("Entities", forward);
        CompoundTag reverseRoot = new CompoundTag();
        reverseRoot.put("Entities", reverse);
        assertEquals(
                CanonicalNbt.stateHash(forwardRoot),
                CanonicalNbt.stateHash(reverseRoot));
    }

    @Test
    void haloSemanticHashIgnoresOnlyChunkSaveTimestamp() throws Exception {
        CompoundTag first = new CompoundTag();
        first.putLong("LastUpdate", 100L);
        first.putLong("InhabitedTime", 40L);
        first.putString("Status", "minecraft:full");
        CompoundTag second = first.copy();
        second.putLong("LastUpdate", 900L);

        assertEquals(
                HaloSemanticNbt.stateHash(ComponentKind.CHUNK, first),
                HaloSemanticNbt.stateHash(ComponentKind.CHUNK, second));

        second.putLong("InhabitedTime", 41L);
        org.junit.jupiter.api.Assertions.assertNotEquals(
                HaloSemanticNbt.stateHash(ComponentKind.CHUNK, first),
                HaloSemanticNbt.stateHash(ComponentKind.CHUNK, second));
        org.junit.jupiter.api.Assertions.assertNotEquals(
                HaloSemanticNbt.stateHash(ComponentKind.ENTITY, first),
                HaloSemanticNbt.stateHash(ComponentKind.ENTITY, second));
    }
}
