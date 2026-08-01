package io.github.huoyucat.distributedsky.worker;

import io.github.huoyucat.distributedsky.common.ComponentKey;
import io.github.huoyucat.distributedsky.common.ComponentKind;
import io.github.huoyucat.distributedsky.common.ProtocolConstants;
import io.github.huoyucat.distributedsky.common.ProtocolException;
import io.github.huoyucat.distributedsky.common.ShardDefinition;
import io.github.huoyucat.distributedsky.common.SnapshotHash;
import io.github.huoyucat.distributedsky.common.ProtocolHashes;
import io.github.huoyucat.distributedsky.common.SnapshotComponent;
import io.github.huoyucat.distributedsky.minecraft.CanonicalNbt;
import io.github.huoyucat.distributedsky.minecraft.HaloSemanticNbt;
import io.github.huoyucat.distributedsky.worker.mixin.WorkerEntityStorageAccessor;
import io.github.huoyucat.distributedsky.worker.mixin.WorkerPersistentEntitySectionManagerAccessor;
import io.github.huoyucat.distributedsky.worker.mixin.WorkerSectionStorageAccessor;
import io.github.huoyucat.distributedsky.worker.mixin.WorkerServerLevelAccessor;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.EntityStorage;
import net.minecraft.world.level.chunk.storage.SimpleRegionStorage;
import net.minecraft.world.level.entity.EntityPersistentStorage;
import net.minecraft.world.level.entity.PersistentEntitySectionManager;

import java.io.IOException;
import java.util.EnumMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletionException;

public final class WorkerComponentStorage {
    private WorkerComponentStorage() {
    }

    public static Map<ComponentKind, WorkerComponentData> readOwned(
            ServerLevel level, ShardDefinition shard) throws IOException, ProtocolException {
        Map<ComponentKind, WorkerComponentData> result = new EnumMap<>(ComponentKind.class);
        for (ComponentKind kind : ComponentKind.values()) {
            ComponentKey key = new ComponentKey(kind, shard.ownedChunk());
            Optional<CompoundTag> tag;
            try {
                tag = storage(level, kind).read(new ChunkPos(
                        shard.ownedChunk().x(), shard.ownedChunk().z())).join();
            } catch (CompletionException exception) {
                throw new IOException("Could not read Worker component " + key,
                        exception.getCause());
            }
            if (tag.isEmpty()) {
                result.put(kind, new WorkerComponentData(
                        key, ProtocolConstants.ABSENT_HASH,
                        ProtocolConstants.ABSENT_HASH, new byte[0], true));
            } else {
                byte[] payload = CanonicalNbt.encodePayload(tag.get());
                result.put(kind, new WorkerComponentData(
                        key, CanonicalNbt.stateHash(tag.get()),
                        SnapshotHash.sha256(payload), payload, false));
            }
        }
        return Map.copyOf(result);
    }

    public static void synchronize(ServerLevel level) throws IOException, ProtocolException {
        try {
            for (ComponentKind kind : ComponentKind.values()) {
                storage(level, kind).synchronize(true).join();
            }
        } catch (CompletionException exception) {
            throw new IOException("Could not synchronize Worker storage", exception.getCause());
        }
    }

    public static String readHaloHash(ServerLevel level, ShardDefinition shard)
            throws IOException, ProtocolException {
        java.util.List<SnapshotComponent> components = readHaloComponents(level, shard);
        return ProtocolHashes.componentSetHash(components);
    }

    public static java.util.List<SnapshotComponent> readHaloComponents(
            ServerLevel level, ShardDefinition shard)
            throws IOException, ProtocolException {
        java.util.List<SnapshotComponent> components = new java.util.ArrayList<>();
        for (int x = shard.ownedChunk().x() - shard.haloRadius();
             x <= shard.ownedChunk().x() + shard.haloRadius(); x++) {
            for (int z = shard.ownedChunk().z() - shard.haloRadius();
                 z <= shard.ownedChunk().z() + shard.haloRadius(); z++) {
                if (shard.owns(x, z)) {
                    continue;
                }
                for (ComponentKind kind : ComponentKind.values()) {
                    ComponentKey key = new ComponentKey(
                            kind,
                            new io.github.huoyucat.distributedsky.common.ChunkCoordinate(x, z));
                    Optional<CompoundTag> tag;
                    try {
                        tag = storage(level, kind).read(new ChunkPos(x, z)).join();
                    } catch (CompletionException exception) {
                        throw new IOException("Could not read halo component " + key,
                                exception.getCause());
                    }
                    String stateHash = tag.isEmpty()
                            ? ProtocolConstants.ABSENT_HASH
                            : HaloSemanticNbt.stateHash(kind, tag.get());
                    components.add(new SnapshotComponent(
                            key, stateHash, ProtocolConstants.ABSENT_HASH,
                            0, 0, false));
                }
            }
        }
        components.sort(java.util.Comparator.naturalOrder());
        return components;
    }

    private static SimpleRegionStorage storage(ServerLevel level, ComponentKind kind)
            throws ProtocolException {
        if (kind == ComponentKind.CHUNK) {
            return level.getChunkSource().chunkMap;
        }
        if (kind == ComponentKind.POI) {
            return ((WorkerSectionStorageAccessor) level.getPoiManager())
                    .distributedSky$getSimpleRegionStorage();
        }
        PersistentEntitySectionManager<?> manager =
                ((WorkerServerLevelAccessor) level).distributedSky$getEntityManager();
        EntityPersistentStorage<?> permanent =
                ((WorkerPersistentEntitySectionManagerAccessor) manager)
                        .distributedSky$getPermanentStorage();
        if (!(permanent instanceof EntityStorage storage)) {
            throw new ProtocolException("Unexpected Worker entity storage");
        }
        return ((WorkerEntityStorageAccessor) storage)
                .distributedSky$getSimpleRegionStorage();
    }
}
