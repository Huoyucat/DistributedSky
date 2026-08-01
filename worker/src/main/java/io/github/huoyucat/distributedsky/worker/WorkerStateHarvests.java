package io.github.huoyucat.distributedsky.worker;

import io.github.huoyucat.distributedsky.common.ComponentKind;
import io.github.huoyucat.distributedsky.common.ComponentKey;
import io.github.huoyucat.distributedsky.common.ProtocolConstants;
import io.github.huoyucat.distributedsky.common.ProtocolException;
import io.github.huoyucat.distributedsky.common.ShardDefinition;
import io.github.huoyucat.distributedsky.common.SnapshotComponent;
import io.github.huoyucat.distributedsky.common.SnapshotHash;
import io.github.huoyucat.distributedsky.minecraft.CanonicalNbt;
import io.github.huoyucat.distributedsky.worker.mixin.WorkerSectionStorageStateAccessor;
import net.minecraft.core.SectionPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.RegistryOps;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.storage.SerializableChunkData;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.entity.ai.village.poi.PoiSection;

import java.io.IOException;
import java.util.EnumMap;
import java.util.Map;
import java.util.Optional;

/**
 * In-memory state harvest abstraction introduced in protocol v3 to remove the
 * per-Tick {@code server.saveEverything} + region flush hot path. The default
 * implementation captures the live owned CHUNK NBT via
 * {@link SerializableChunkData#copyOf} without issuing any disk flush; POI and
 * ENTITY reads still go through the region-store cache because they do not
 * change without a visit player. Halo is read through the region-store cache as
 * before; tickFrame halo is never mutated by {@link WorkerGuard}.
 */
public final class WorkerStateHarvests {
    private WorkerStateHarvests() {
    }

    public static Map<ComponentKind, WorkerComponentData> harvestOwned(
            ServerLevel level, ShardDefinition shard
    ) throws IOException, ProtocolException {
        EnumMap<ComponentKind, WorkerComponentData> result =
                new EnumMap<>(WorkerComponentStorage.readOwned(level, shard));
        ChunkPos ownedPos = new ChunkPos(shard.ownedChunk().x(), shard.ownedChunk().z());
        ComponentKey ownedKey = new ComponentKey(ComponentKind.CHUNK, shard.ownedChunk());
        result.put(ComponentKind.CHUNK, harvestOwnedChunk(level, ownedKey, ownedPos));
        result.put(
                ComponentKind.ENTITY,
                harvestOwnedEntities(
                        level,
                        new ComponentKey(
                                ComponentKind.ENTITY,
                                shard.ownedChunk()),
                        ownedPos));
        result.put(
                ComponentKind.POI,
                harvestOwnedPoi(
                        level,
                        new ComponentKey(
                                ComponentKind.POI,
                                shard.ownedChunk()),
                        ownedPos));
        return Map.copyOf(result);
    }

    public static String harvestHaloHash(ServerLevel level, ShardDefinition shard)
            throws IOException, ProtocolException {
        return WorkerComponentStorage.readHaloHash(level, shard);
    }

    public static java.util.List<SnapshotComponent> harvestHaloComponents(
            ServerLevel level, ShardDefinition shard
    ) throws IOException, ProtocolException {
        return WorkerComponentStorage.readHaloComponents(level, shard);
    }

    private static WorkerComponentData harvestOwnedChunk(
            ServerLevel level, ComponentKey key, ChunkPos pos
    ) throws IOException, ProtocolException {
        LevelChunk live = level.getChunk(pos.x(), pos.z());
        if (live == null || live.isEmpty()) {
            return new WorkerComponentData(
                    key,
                    ProtocolConstants.ABSENT_HASH,
                    ProtocolConstants.ABSENT_HASH,
                    new byte[0],
                    true);
        }
        SerializableChunkData data = SerializableChunkData.copyOf(level, live);
        CompoundTag tag = data.write();
        byte[] payload = CanonicalNbt.encodePayload(tag);
        return new WorkerComponentData(
                key,
                CanonicalNbt.stateHash(tag),
                SnapshotHash.sha256(payload),
                payload,
                false);
    }

    private static WorkerComponentData harvestOwnedEntities(
            ServerLevel level,
            ComponentKey key,
            ChunkPos pos) throws IOException {
        ListTag entities = new ListTag();
        for (Entity entity : level.getAllEntities()) {
            if (!pos.equals(entity.chunkPosition())) {
                continue;
            }
            TagValueOutput output = TagValueOutput.createWithContext(
                    ProblemReporter.DISCARDING,
                    entity.registryAccess());
            if (entity.save(output)) {
                entities.add(output.buildResult());
            }
        }
        if (entities.isEmpty()) {
            return new WorkerComponentData(
                    key,
                    ProtocolConstants.ABSENT_HASH,
                    ProtocolConstants.ABSENT_HASH,
                    new byte[0],
                    true);
        }
        CompoundTag root =
                NbtUtils.addCurrentDataVersion(new CompoundTag());
        root.put("Entities", entities);
        root.store("Position", ChunkPos.CODEC, pos);
        byte[] payload = CanonicalNbt.encodePayload(root);
        return new WorkerComponentData(
                key,
                CanonicalNbt.stateHash(root),
                SnapshotHash.sha256(payload),
                payload,
                false);
    }

    private static WorkerComponentData harvestOwnedPoi(
            ServerLevel level,
            ComponentKey key,
            ChunkPos pos) throws IOException, ProtocolException {
        var sections =
                ((WorkerSectionStorageStateAccessor)
                        level.getPoiManager())
                        .distributedSky$getLoadedSections();
        CompoundTag encodedSections = new CompoundTag();
        RegistryOps<Tag> ops = RegistryOps.create(
                NbtOps.INSTANCE, level.registryAccess());
        for (int sectionY = level.getMinSectionY();
             sectionY <= level.getMaxSectionY();
             sectionY++) {
            long sectionKey = SectionPos.asLong(
                    pos.x(), sectionY, pos.z());
            Optional<?> stored = sections.get(sectionKey);
            if (stored == null || stored.isEmpty()) {
                continue;
            }
            if (!(stored.get() instanceof PoiSection section)) {
                throw new ProtocolException(
                        "Loaded POI section has an unexpected type");
            }
            Tag encoded = PoiSection.Packed.CODEC
                    .encodeStart(ops, section.pack())
                    .getOrThrow();
            encodedSections.put(
                    Integer.toString(sectionY), encoded);
        }
        if (encodedSections.isEmpty()) {
            return new WorkerComponentData(
                    key,
                    ProtocolConstants.ABSENT_HASH,
                    ProtocolConstants.ABSENT_HASH,
                    new byte[0],
                    true);
        }
        CompoundTag root =
                NbtUtils.addCurrentDataVersion(new CompoundTag());
        root.put("Sections", encodedSections);
        byte[] payload = CanonicalNbt.encodePayload(root);
        return new WorkerComponentData(
                key,
                CanonicalNbt.stateHash(root),
                SnapshotHash.sha256(payload),
                payload,
                false);
    }
}
