package io.github.huoyucat.distributedsky.central;

import io.github.huoyucat.distributedsky.central.mixin.EntityStorageAccessor;
import io.github.huoyucat.distributedsky.central.mixin.PersistentEntitySectionManagerAccessor;
import io.github.huoyucat.distributedsky.central.mixin.SectionStorageAccessor;
import io.github.huoyucat.distributedsky.central.mixin.ServerLevelAccessor;
import io.github.huoyucat.distributedsky.common.ChunkCoordinate;
import io.github.huoyucat.distributedsky.common.ComponentKey;
import io.github.huoyucat.distributedsky.common.ComponentKind;
import io.github.huoyucat.distributedsky.common.ProtocolConstants;
import io.github.huoyucat.distributedsky.common.ProtocolException;
import io.github.huoyucat.distributedsky.common.ShardDefinition;
import io.github.huoyucat.distributedsky.common.SnapshotHash;
import io.github.huoyucat.distributedsky.minecraft.CanonicalNbt;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.EntityStorage;
import net.minecraft.world.level.chunk.storage.SimpleRegionStorage;
import net.minecraft.world.level.entity.EntityPersistentStorage;
import net.minecraft.world.level.entity.PersistentEntitySectionManager;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletionException;

public final class ShardComponentStorage {
    private ShardComponentStorage() {
    }

    public static List<ComponentData> readHalo(ServerLevel level, ShardDefinition shard)
            throws IOException, ProtocolException {
        List<ComponentData> result = new ArrayList<>();
        for (int x = shard.ownedChunk().x() - shard.haloRadius();
             x <= shard.ownedChunk().x() + shard.haloRadius(); x++) {
            for (int z = shard.ownedChunk().z() - shard.haloRadius();
                 z <= shard.ownedChunk().z() + shard.haloRadius(); z++) {
                ChunkCoordinate chunk = new ChunkCoordinate(x, z);
                for (ComponentKind kind : ComponentKind.values()) {
                    result.add(read(level, new ComponentKey(kind, chunk)));
                }
            }
        }
        result.sort(Comparator.naturalOrder());
        return List.copyOf(result);
    }

    public static Map<ComponentKind, ComponentData> readOwned(
            ServerLevel level, ShardDefinition shard) throws IOException, ProtocolException {
        Map<ComponentKind, ComponentData> result = new EnumMap<>(ComponentKind.class);
        for (ComponentKind kind : ComponentKind.values()) {
            ComponentData data = read(level, new ComponentKey(kind, shard.ownedChunk()));
            result.put(kind, data);
        }
        return Map.copyOf(result);
    }

    public static ComponentData read(ServerLevel level, ComponentKey key)
            throws IOException, ProtocolException {
        Optional<CompoundTag> tag;
        try {
            tag = storage(level, key.kind()).read(
                    new ChunkPos(key.chunk().x(), key.chunk().z())).join();
        } catch (CompletionException exception) {
            throw new IOException("Could not read " + key, exception.getCause());
        }
        if (tag.isEmpty()) {
            return new ComponentData(
                    key,
                    ProtocolConstants.ABSENT_HASH,
                    ProtocolConstants.ABSENT_HASH,
                    new byte[0],
                    true);
        }
        byte[] payload = CanonicalNbt.encodePayload(tag.get());
        return new ComponentData(
                key,
                CanonicalNbt.stateHash(tag.get()),
                SnapshotHash.sha256(payload),
                payload,
                false);
    }

    public static void write(
            ServerLevel level, ComponentData data) throws IOException, ProtocolException {
        CompoundTag tag = data.absent() ? null : CanonicalNbt.decodePayload(data.payload());
        try {
            storage(level, data.key().kind())
                    .write(new ChunkPos(data.key().chunk().x(), data.key().chunk().z()), tag)
                    .join();
        } catch (CompletionException exception) {
            throw new IOException("Could not write " + data.key(), exception.getCause());
        }
    }

    public static void synchronize(ServerLevel level) throws IOException, ProtocolException {
        try {
            for (ComponentKind kind : ComponentKind.values()) {
                storage(level, kind).synchronize(true).join();
            }
        } catch (CompletionException exception) {
            throw new IOException("Could not synchronize shard storage", exception.getCause());
        }
    }

    private static SimpleRegionStorage storage(ServerLevel level, ComponentKind kind)
            throws ProtocolException {
        if (kind == ComponentKind.CHUNK) {
            ChunkMap chunkMap = level.getChunkSource().chunkMap;
            return chunkMap;
        }
        if (kind == ComponentKind.POI) {
            return ((SectionStorageAccessor) level.getPoiManager())
                    .distributedSky$getSimpleRegionStorage();
        }
        PersistentEntitySectionManager<?> entityManager =
                ((ServerLevelAccessor) level).distributedSky$getEntityManager();
        EntityPersistentStorage<?> permanent =
                ((PersistentEntitySectionManagerAccessor) entityManager)
                        .distributedSky$getPermanentStorage();
        if (!(permanent instanceof EntityStorage entityStorage)) {
            throw new ProtocolException("Unexpected entity storage: "
                    + permanent.getClass().getName());
        }
        return ((EntityStorageAccessor) entityStorage)
                .distributedSky$getSimpleRegionStorage();
    }
}
