package io.github.huoyucat.distributedsky.central;

import io.github.huoyucat.distributedsky.central.mixin.ChunkMapAccessor;
import io.github.huoyucat.distributedsky.central.mixin.EntityStorageAccessor;
import io.github.huoyucat.distributedsky.central.mixin.IOWorkerAccessor;
import io.github.huoyucat.distributedsky.central.mixin.PersistentEntitySectionManagerAccessor;
import io.github.huoyucat.distributedsky.central.mixin.RegionFileStorageAccessor;
import io.github.huoyucat.distributedsky.central.mixin.SectionStorageAccessor;
import io.github.huoyucat.distributedsky.central.mixin.ServerChunkCacheInvoker;
import io.github.huoyucat.distributedsky.central.mixin.ServerLevelAccessor;
import io.github.huoyucat.distributedsky.central.mixin.SimpleRegionStorageAccessor;
import io.github.huoyucat.distributedsky.common.ProtocolException;
import io.github.huoyucat.distributedsky.common.ShardDefinition;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.EntityStorage;
import net.minecraft.world.level.chunk.storage.IOWorker;
import net.minecraft.world.level.chunk.storage.RegionFile;
import net.minecraft.world.level.chunk.storage.RegionFileStorage;
import net.minecraft.world.level.chunk.storage.SimpleRegionStorage;
import net.minecraft.world.level.entity.EntityPersistentStorage;
import net.minecraft.world.level.entity.PersistentEntitySectionManager;

import java.io.IOException;
import java.util.HashSet;
import java.util.Set;

/**
 * Flushes the three storage queues and removes only RegionFile handles and
 * caches touched by one shard's 5x5 halo. Whole MCA files are never replaced.
 */
public final class RegionStorageBridge {
    private RegionStorageBridge() {
    }

    public static void evict(ServerLevel level, ShardDefinition shard)
            throws IOException, ProtocolException {
        ChunkMap chunkMap = level.getChunkSource().chunkMap;
        chunkMap.synchronize(true).join();

        SectionStorageAccessor poiAccessor = (SectionStorageAccessor) level.getPoiManager();
        SimpleRegionStorage poiStorage = poiAccessor.distributedSky$getSimpleRegionStorage();
        poiStorage.synchronize(true).join();
        clearPoiCache(level, poiAccessor, shard);

        PersistentEntitySectionManager<?> entityManager =
                ((ServerLevelAccessor) level).distributedSky$getEntityManager();
        EntityPersistentStorage<?> permanentStorage =
                ((PersistentEntitySectionManagerAccessor) entityManager)
                        .distributedSky$getPermanentStorage();
        if (!(permanentStorage instanceof EntityStorage entityStorage)) {
            throw new ProtocolException("Unexpected entity storage implementation: "
                    + permanentStorage.getClass().getName());
        }
        entityStorage.flush(true);
        EntityStorageAccessor entityAccessor = (EntityStorageAccessor) entityStorage;
        forEachChunk(shard, (x, z, packed) ->
                entityAccessor.distributedSky$getEmptyChunks().remove(packed));

        evictSimple(chunkMap, shard);
        evictSimple(poiStorage, shard);
        evictSimple(entityAccessor.distributedSky$getSimpleRegionStorage(), shard);

        forEachChunk(shard, (x, z, packed) ->
                ((ChunkMapAccessor) chunkMap).distributedSky$getChunkTypeCache().remove(packed));
        ((ServerChunkCacheInvoker) level.getChunkSource()).distributedSky$clearCache();
    }

    private static void clearPoiCache(
            ServerLevel level, SectionStorageAccessor accessor, ShardDefinition shard) {
        forEachChunk(shard, (x, z, packed) -> {
            accessor.distributedSky$getLoadedChunks().remove(packed);
            accessor.distributedSky$getDirtyChunks().remove(packed);
            synchronized (accessor.distributedSky$getLoadLock()) {
                accessor.distributedSky$getPendingLoads().remove(packed);
            }
            for (int y = level.getMinSectionY(); y <= level.getMaxSectionY(); y++) {
                accessor.distributedSky$getStorage().remove(SectionPos.asLong(x, y, z));
            }
        });
    }

    private static void evictSimple(SimpleRegionStorage simple, ShardDefinition shard)
            throws IOException {
        simple.synchronize(true).join();
        IOWorker worker = ((SimpleRegionStorageAccessor) simple).distributedSky$getWorker();
        IOWorkerAccessor workerAccessor = (IOWorkerAccessor) worker;
        RegionFileStorage storage = workerAccessor.distributedSky$getStorage();
        for (long regionKey : regionKeys(shard)) {
            synchronized (workerAccessor.distributedSky$getRegionCacheForBlender()) {
                workerAccessor.distributedSky$getRegionCacheForBlender().remove(regionKey);
            }
            RegionFile removed = ((RegionFileStorageAccessor) (Object) storage)
                    .distributedSky$getRegionCache().remove(regionKey);
            if (removed != null) {
                removed.close();
            }
        }
    }

    private static Set<Long> regionKeys(ShardDefinition shard) {
        Set<Long> result = new HashSet<>();
        forEachChunk(shard, (x, z, packed) -> result.add(ChunkPos.pack(
                Math.floorDiv(x, 32), Math.floorDiv(z, 32))));
        return result;
    }

    private static void forEachChunk(ShardDefinition shard, ChunkConsumer consumer) {
        for (int x = shard.ownedChunk().x() - shard.haloRadius();
             x <= shard.ownedChunk().x() + shard.haloRadius(); x++) {
            for (int z = shard.ownedChunk().z() - shard.haloRadius();
                 z <= shard.ownedChunk().z() + shard.haloRadius(); z++) {
                consumer.accept(x, z, ChunkPos.pack(x, z));
            }
        }
    }

    @FunctionalInterface
    private interface ChunkConsumer {
        void accept(int x, int z, long packed);
    }
}
