package io.github.huoyucat.distributedsky.central;

import io.github.huoyucat.distributedsky.common.ProtocolException;
import io.github.huoyucat.distributedsky.common.ShardDefinition;
import io.github.huoyucat.distributedsky.minecraft.CanonicalNbt;
import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityProcessor;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.storage.TagValueInput;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Decodes a full owned-chunk entity component before commit, then replaces the
 * non-ticking Central mirror after commit. UUID is the protocol identity. An
 * existing same-type entity is updated in place so its Central-local numeric
 * entity id remains stable for vanilla client tracking and inbound attacks.
 */
public final class CentralEntityMirror {
    private CentralEntityMirror() {
    }

    public static DecodedEntities decode(
            ShardDefinition shard,
            ComponentData component) throws ProtocolException {
        if (component.absent()) {
            return new DecodedEntities(List.of());
        }
        try {
            CompoundTag root =
                    CanonicalNbt.decodePayload(component.payload());
            ChunkPos position = root.read("Position", ChunkPos.CODEC)
                    .orElseThrow(() -> new ProtocolException(
                            "Entity component omitted Position"));
            if (!shard.owns(position.x(), position.z())) {
                throw new ProtocolException(
                        "Entity component belongs to another chunk");
            }
            ListTag entities = root.getListOrEmpty("Entities");
            List<CompoundTag> result =
                    new ArrayList<>(entities.size());
            Set<UUID> seen = new HashSet<>();
            for (int index = 0; index < entities.size(); index++) {
                CompoundTag tag =
                        entities.getCompoundOrEmpty(index).copy();
                int[] rawUuid = tag.getIntArray("UUID")
                        .orElseThrow(() -> new ProtocolException(
                                "Entity payload omitted UUID"));
                UUID uuid = UUIDUtil.uuidFromIntArray(rawUuid);
                if (!seen.add(uuid)) {
                    throw new ProtocolException(
                            "Entity payload duplicated UUID " + uuid);
                }
                ListTag pos = tag.getListOrEmpty("Pos");
                if (pos.size() != 3) {
                    throw new ProtocolException(
                            "Entity payload omitted position");
                }
                double x = pos.getDoubleOr(0, Double.NaN);
                double z = pos.getDoubleOr(2, Double.NaN);
                if (!Double.isFinite(x)
                        || !Double.isFinite(z)
                        || !shard.owns(
                        Math.floorDiv((int) Math.floor(x), 16),
                        Math.floorDiv((int) Math.floor(z), 16))) {
                    throw new ProtocolException(
                            "Entity payload crosses the owned-chunk boundary");
                }
                result.add(tag);
            }
            return new DecodedEntities(result);
        } catch (ProtocolException exception) {
            throw exception;
        } catch (IOException | RuntimeException exception) {
            throw new ProtocolException(
                    "Invalid canonical entity component",
                    exception);
        }
    }

    public static void apply(
            ServerLevel level,
            ShardDefinition shard,
            DecodedEntities decoded) throws Exception {
        FreezeGuard.withMirrorApply(() -> {
            Map<UUID, Entity> existing = new HashMap<>();
            for (Entity entity : level.getAllEntities()) {
                if (!(entity instanceof ServerPlayer)
                        && shard.owns(
                        entity.chunkPosition().x(),
                        entity.chunkPosition().z())) {
                    existing.put(entity.getUUID(), entity);
                }
            }
            for (CompoundTag tag : decoded.entities) {
                UUID uuid = UUIDUtil.uuidFromIntArray(
                        tag.getIntArray("UUID").orElseThrow());
                Entity current = existing.remove(uuid);
                String encodedType = tag.getStringOr("id", "");
                boolean canUpdateInPlace = current != null
                        && EntityType.getKey(current.getType()).toString()
                        .equals(encodedType)
                        && current.getPassengers().isEmpty()
                        && !tag.contains("Passengers");
                if (canUpdateInPlace) {
                    current.load(TagValueInput.create(
                            ProblemReporter.DISCARDING,
                            level.registryAccess(),
                            tag));
                    continue;
                }
                if (current != null) {
                    current.discard();
                }
                Entity entity = EntityType.loadEntityRecursive(
                        TagValueInput.create(
                                ProblemReporter.DISCARDING,
                                level.registryAccess(),
                                tag),
                        level,
                        EntitySpawnReason.LOAD,
                        EntityProcessor.NOP);
                if (entity == null
                        || !level.tryAddFreshEntityWithPassengers(
                        entity)) {
                    throw new ProtocolException(
                            "Could not create Central entity mirror");
                }
            }
            existing.values().forEach(Entity::discard);
            return null;
        });
    }

    public record DecodedEntities(List<CompoundTag> entities) {
        public DecodedEntities {
            entities = entities.stream()
                    .map(CompoundTag::copy)
                    .toList();
        }

        @Override
        public List<CompoundTag> entities() {
            return entities.stream()
                    .map(CompoundTag::copy)
                    .toList();
        }
    }
}
