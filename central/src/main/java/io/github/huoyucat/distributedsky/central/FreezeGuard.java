package io.github.huoyucat.distributedsky.central;

import io.github.huoyucat.distributedsky.common.ShardDefinition;
import io.github.huoyucat.distributedsky.common.ShardStateRecord;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;

import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicReference;

public final class FreezeGuard {
    public static final String PLAYER_MESSAGE = "该岛正在由远程 Worker 计算。";
    private static final AtomicReference<Map<String, ShardDefinition>> FROZEN =
            new AtomicReference<>(Map.of());
    private static final ThreadLocal<Integer> ADMIN_BYPASS =
            ThreadLocal.withInitial(() -> 0);
    private static final ThreadLocal<Integer> VIEWER_LOAD =
            ThreadLocal.withInitial(() -> 0);
    private static final ThreadLocal<Integer> MIRROR_APPLY =
            ThreadLocal.withInitial(() -> 0);
    private static final ThreadLocal<Integer> ATOMIC_TELEPORT =
            ThreadLocal.withInitial(() -> 0);

    private FreezeGuard() {
    }

    public static void restore(CentralRegistryState state) {
        TreeMap<String, ShardDefinition> frozen = new TreeMap<>();
        for (ShardStateRecord shard : state.shards()) {
            if (shard.state().freezesHalo()) {
                frozen.put(shard.shard().shardId(), shard.shard());
            }
        }
        FROZEN.set(Map.copyOf(frozen));
    }

    public static Map<String, ShardDefinition> frozenShards() {
        return FROZEN.get();
    }

    public static boolean blocksChunk(int chunkX, int chunkZ) {
        if (ADMIN_BYPASS.get() > 0
                || VIEWER_LOAD.get() > 0
                || MIRROR_APPLY.get() > 0
                || ATOMIC_TELEPORT.get() > 0) {
            return false;
        }
        return FROZEN.get().values().stream()
                .anyMatch(shard -> shard.containsHalo(chunkX, chunkZ));
    }

    /**
     * Central needs a narrowly scoped load to verify the marker before a
     * resume. The bypass is thread-local, nestable, and always removed in
     * finally; network and asynchronous callers remain guarded.
     */
    public static <T> T withAdministrativeBypass(CheckedSupplier<T> action)
            throws Exception {
        return withScope(ADMIN_BYPASS, action);
    }

    public static <T> T withViewerLoad(CheckedSupplier<T> action)
            throws Exception {
        return withScope(VIEWER_LOAD, action);
    }

    public static <T> T withMirrorApply(CheckedSupplier<T> action)
            throws Exception {
        return withScope(MIRROR_APPLY, action);
    }

    public static <T> T withAtomicTeleport(CheckedSupplier<T> action)
            throws Exception {
        return withScope(ATOMIC_TELEPORT, action);
    }

    private static <T> T withScope(
            ThreadLocal<Integer> scope,
            CheckedSupplier<T> action) throws Exception {
        scope.set(scope.get() + 1);
        try {
            return action.get();
        } finally {
            int remaining = scope.get() - 1;
            if (remaining == 0) {
                scope.remove();
            } else {
                scope.set(remaining);
            }
        }
    }

    public static boolean blocksPackedChunk(long packed) {
        ChunkPos position = ChunkPos.unpack(packed);
        return blocksChunk(position.x(), position.z());
    }

    public static boolean blocksBlock(ResourceKey<Level> dimension, BlockPos position) {
        return dimension == Level.OVERWORLD
                && blocksChunk(
                Math.floorDiv(position.getX(), 16), Math.floorDiv(position.getZ(), 16));
    }

    public static boolean blocksPosition(ResourceKey<Level> dimension, double x, double z) {
        return dimension == Level.OVERWORLD
                && blocksChunk(floorChunk(x), floorChunk(z));
    }

    public static boolean crossesInto(ResourceKey<Level> dimension, AABB before, AABB after) {
        return dimension == Level.OVERWORLD
                && shardAt(before).isEmpty()
                && shardAt(after).isPresent();
    }

    public static Optional<ShardDefinition> shardAt(AABB box) {
        int minChunkX = floorChunk(box.minX);
        int minChunkZ = floorChunk(box.minZ);
        int maxChunkX = floorChunk(Math.nextDown(box.maxX));
        int maxChunkZ = floorChunk(Math.nextDown(box.maxZ));
        return FROZEN.get().values().stream()
                .filter(shard -> {
                    for (int x = minChunkX; x <= maxChunkX; x++) {
                        for (int z = minChunkZ; z <= maxChunkZ; z++) {
                            if (shard.containsHalo(x, z)) {
                                return true;
                            }
                        }
                    }
                    return false;
                })
                .findFirst();
    }

    private static int floorChunk(double block) {
        return Math.floorDiv((int) Math.floor(block), 16);
    }

    @FunctionalInterface
    public interface CheckedSupplier<T> {
        T get() throws Exception;
    }
}
