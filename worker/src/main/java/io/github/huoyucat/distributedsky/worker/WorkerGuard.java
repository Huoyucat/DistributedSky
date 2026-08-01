package io.github.huoyucat.distributedsky.worker;

import io.github.huoyucat.distributedsky.common.ShardDefinition;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.AABB;

import java.util.Objects;

public final class WorkerGuard {
    public enum Phase {
        IDLE,
        LOADING,
        PAUSED,
        COUNTING,
        WAITING_ACK,
        FAILED
    }

    private static volatile Phase phase = Phase.IDLE;
    private static volatile ShardDefinition shard;

    private WorkerGuard() {
    }

    public static void configure(ShardDefinition value) {
        shard = Objects.requireNonNull(value, "value");
        phase = Phase.LOADING;
    }

    public static ShardDefinition shard() {
        return shard;
    }

    public static Phase phase() {
        return phase;
    }

    public static void setPhase(Phase value) {
        phase = Objects.requireNonNull(value, "value");
    }

    public static boolean blocksTicket(long packed) {
        ShardDefinition current = shard;
        return current != null && !current.containsHalo(
                ChunkPos.getX(packed), ChunkPos.getZ(packed));
    }

    public static boolean allowsOwnedChunk(int chunkX, int chunkZ) {
        ShardDefinition current = shard;
        return current != null && current.owns(chunkX, chunkZ);
    }

    public static boolean allowsBlock(int blockX, int blockZ) {
        return allowsOwnedChunk(Math.floorDiv(blockX, 16), Math.floorDiv(blockZ, 16));
    }

    public static boolean allowsPosition(double x, double z) {
        return allowsOwnedChunk(
                Math.floorDiv((int) Math.floor(x), 16),
                Math.floorDiv((int) Math.floor(z), 16));
    }

    /**
     * Players and entities must fit completely inside the owned chunk. A
     * center point alone is insufficient because vanilla collision boxes can
     * otherwise overlap the read-only halo.
     */
    public static boolean allowsOwnedBox(AABB box) {
        Objects.requireNonNull(box, "box");
        return fullyInsideOwned(box);
    }

    public static boolean crossesOwnedBoundary(AABB before, AABB after) {
        return intersectsOwned(before) && !fullyInsideOwned(after);
    }

    public static boolean pausesOverworld() {
        return phase != Phase.LOADING && phase != Phase.COUNTING;
    }

    public static boolean simulationActive() {
        return phase == Phase.COUNTING;
    }

    public static boolean enforcesReadOnlyHalo() {
        return shard != null && phase != Phase.LOADING;
    }

    private static boolean intersectsOwned(AABB box) {
        ShardDefinition current = shard;
        if (current == null) {
            return false;
        }
        double minX = current.ownedChunk().x() * 16.0;
        double minZ = current.ownedChunk().z() * 16.0;
        return box.maxX > minX && box.minX < minX + 16.0
                && box.maxZ > minZ && box.minZ < minZ + 16.0;
    }

    private static boolean fullyInsideOwned(AABB box) {
        ShardDefinition current = shard;
        if (current == null) {
            return false;
        }
        double minX = current.ownedChunk().x() * 16.0;
        double minZ = current.ownedChunk().z() * 16.0;
        return box.minX >= minX && box.maxX <= minX + 16.0
                && box.minZ >= minZ && box.maxZ <= minZ + 16.0;
    }
}
