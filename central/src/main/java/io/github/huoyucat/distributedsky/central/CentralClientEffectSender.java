package io.github.huoyucat.distributedsky.central;

import io.github.huoyucat.distributedsky.common.ClientEffectBatch;
import io.github.huoyucat.distributedsky.common.IntegerEffectPayload;
import io.github.huoyucat.distributedsky.common.JsonCodec;
import io.github.huoyucat.distributedsky.common.PlayerPositionEffectPayload;
import io.github.huoyucat.distributedsky.common.ProtocolException;
import io.github.huoyucat.distributedsky.common.ShardDefinition;
import io.github.huoyucat.distributedsky.common.SoundEffectPayload;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.protocol.game.ClientboundAnimatePacket;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.network.protocol.game.ClientboundBlockEventPacket;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundLevelEventPacket;
import net.minecraft.network.protocol.game.ClientboundSoundEntityPacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.PositionMoveRotation;
import net.minecraft.world.entity.Relative;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.phys.Vec3;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * Reconstructs vanilla clientbound packets using Central-local entity and
 * teleport ids. It never accepts opaque packet bytes from a Worker.
 */
public final class CentralClientEffectSender {
    private static final Set<String> POSITION_FIELDS = Set.of(
            "x", "y", "z", "velocityX", "velocityY", "velocityZ",
            "yaw", "pitch", "relatives");
    private static final Set<String> SOUND_FIELDS = Set.of(
            "soundId", "source", "x", "y", "z", "volume", "pitch", "seed");
    private static final Set<String> INTEGER_FIELDS =
            Set.of("first", "second", "registryId");

    private CentralClientEffectSender() {
    }

    /**
     * Parses every effect and resolves all semantic registry/UUID references
     * without emitting packets. Central calls this before committing a frame.
     */
    public static void validate(
            ServerPlayer player,
            ShardDefinition shard,
            ClientEffectBatch batch,
            List<byte[]> payloads) throws ProtocolException {
        if (batch == null) {
            return;
        }
        for (ClientEffectBatch.ClientEffect effect : batch.effects()) {
            byte[] payload = payload(effect, payloads);
            switch (effect.kind()) {
                case ClientEffectBatch.PLAYER_POSITION -> {
                    PlayerPositionEffectPayload position =
                            JsonCodec.fromJsonStrict(
                                    payload,
                                    PlayerPositionEffectPayload.class,
                                    POSITION_FIELDS);
                    requireOwned(
                            shard,
                            position.x(),
                            position.z(),
                            "player correction");
                    for (String value : position.relatives()) {
                        try {
                            Relative.valueOf(value);
                        } catch (IllegalArgumentException exception) {
                            throw new ProtocolException(
                                    "Unknown relative position flag: " + value,
                                    exception);
                        }
                    }
                }
                case ClientEffectBatch.POSITIONAL_SOUND -> {
                    SoundEffectPayload sound = decodeSound(payload);
                    requireOwned(
                            shard,
                            sound.x(),
                            sound.z(),
                            "positional sound");
                    sound(sound.soundId());
                    source(sound.source());
                }
                case ClientEffectBatch.ENTITY_SOUND -> {
                    requireEntity(player, effect);
                    SoundEffectPayload sound = decodeSound(payload);
                    sound(sound.soundId());
                    source(sound.source());
                }
                case ClientEffectBatch.ENTITY_ANIMATION -> {
                    requireEntity(player, effect);
                    requireAnimation(decodeInteger(payload).first());
                }
                case ClientEffectBatch.BLOCK_EVENT -> {
                    IntegerEffectPayload event = decodeInteger(payload);
                    ownedBlockPos(shard, effect);
                    if (event.registryId() == null
                            || BuiltInRegistries.BLOCK
                            .get(Identifier.parse(event.registryId()))
                            .isEmpty()) {
                        throw new ProtocolException(
                                "Unknown block registry id: "
                                        + event.registryId());
                    }
                }
                case ClientEffectBatch.LEVEL_EVENT -> {
                    IntegerEffectPayload event = decodeInteger(payload);
                    ownedBlockPos(shard, effect);
                    if (!"true".equals(event.registryId())
                            && !"false".equals(event.registryId())) {
                        throw new ProtocolException(
                                "Level event carries an invalid global flag");
                    }
                }
                case ClientEffectBatch.BLOCK_UPDATE -> {
                    ownedBlockPos(shard, effect);
                    try {
                        io.github.huoyucat.distributedsky.minecraft
                                .BlockStateEffectCodec.decode(payload);
                    } catch (java.io.IOException exception) {
                        throw new ProtocolException(
                                "Invalid block-state effect payload",
                                exception);
                    }
                }
                case ClientEffectBatch.BLOCK_ENTITY_UPDATE -> {
                    ownedBlockPos(shard, effect);
                    try {
                        io.github.huoyucat.distributedsky.minecraft
                                .BlockEntityEffectCodec.decode(payload);
                    } catch (java.io.IOException exception) {
                        throw new ProtocolException(
                                "Invalid block-entity effect payload",
                                exception);
                    }
                }
                default -> throw new ProtocolException(
                        "Worker sent an unsupported client effect: "
                                + effect.kind());
            }
        }
    }

    public static void send(
            ServerPlayer player,
            ClientEffectBatch batch,
            List<byte[]> payloads) throws ProtocolException {
        if (batch == null) {
            return;
        }
        for (ClientEffectBatch.ClientEffect effect : batch.effects()) {
            byte[] payload = payload(effect, payloads);
            switch (effect.kind()) {
                case ClientEffectBatch.PLAYER_POSITION ->
                        sendPosition(player, payload);
                case ClientEffectBatch.POSITIONAL_SOUND ->
                        sendPositionalSound(player, payload);
                case ClientEffectBatch.ENTITY_SOUND ->
                        sendEntitySound(player, effect, payload);
                case ClientEffectBatch.ENTITY_ANIMATION ->
                        sendAnimation(player, effect, payload);
                case ClientEffectBatch.BLOCK_EVENT ->
                        sendBlockEvent(player, effect, payload);
                case ClientEffectBatch.LEVEL_EVENT ->
                        sendLevelEvent(player, effect, payload);
                case ClientEffectBatch.BLOCK_UPDATE ->
                        sendBlockUpdate(player, effect, payload);
                case ClientEffectBatch.BLOCK_ENTITY_UPDATE ->
                        sendBlockEntityUpdate(player, effect, payload);
                default -> throw new ProtocolException(
                        "Worker sent an unsupported client effect: "
                                + effect.kind());
            }
        }
    }

    private static void sendPosition(
            ServerPlayer player, byte[] payload) throws ProtocolException {
        PlayerPositionEffectPayload position = JsonCodec.fromJsonStrict(
                payload,
                PlayerPositionEffectPayload.class,
                POSITION_FIELDS);
        EnumSet<Relative> relatives = EnumSet.noneOf(Relative.class);
        for (String value : position.relatives()) {
            try {
                relatives.add(Relative.valueOf(value));
            } catch (IllegalArgumentException exception) {
                throw new ProtocolException(
                        "Unknown relative position flag: " + value,
                        exception);
            }
        }
        player.connection.teleport(
                new PositionMoveRotation(
                        new Vec3(position.x(), position.y(), position.z()),
                        new Vec3(
                                position.velocityX(),
                                position.velocityY(),
                                position.velocityZ()),
                        position.yaw(),
                        position.pitch()),
                relatives);
    }

    private static void sendPositionalSound(
            ServerPlayer player, byte[] payload) throws ProtocolException {
        SoundEffectPayload sound = decodeSound(payload);
        player.connection.send(new ClientboundSoundPacket(
                sound(sound.soundId()),
                source(sound.source()),
                sound.x(),
                sound.y(),
                sound.z(),
                sound.volume(),
                sound.pitch(),
                sound.seed()));
    }

    private static void sendEntitySound(
            ServerPlayer player,
            ClientEffectBatch.ClientEffect effect,
            byte[] payload) throws ProtocolException {
        Entity entity = requireEntity(player, effect);
        SoundEffectPayload sound = decodeSound(payload);
        player.connection.send(new ClientboundSoundEntityPacket(
                sound(sound.soundId()),
                source(sound.source()),
                entity,
                sound.volume(),
                sound.pitch(),
                sound.seed()));
    }

    private static void sendAnimation(
            ServerPlayer player,
            ClientEffectBatch.ClientEffect effect,
            byte[] payload) throws ProtocolException {
        IntegerEffectPayload animation = decodeInteger(payload);
        requireAnimation(animation.first());
        player.connection.send(new ClientboundAnimatePacket(
                requireEntity(player, effect), animation.first()));
    }

    private static void sendBlockEvent(
            ServerPlayer player,
            ClientEffectBatch.ClientEffect effect,
            byte[] payload) throws ProtocolException {
        IntegerEffectPayload event = decodeInteger(payload);
        if (event.registryId() == null) {
            throw new ProtocolException("Block event omitted block registry id");
        }
        Block block = BuiltInRegistries.BLOCK
                .get(Identifier.parse(event.registryId()))
                .orElseThrow(() -> new ProtocolException(
                        "Unknown block registry id: " + event.registryId()))
                .value();
        player.connection.send(new ClientboundBlockEventPacket(
                blockPos(effect), block, event.first(), event.second()));
    }

    private static void sendLevelEvent(
            ServerPlayer player,
            ClientEffectBatch.ClientEffect effect,
            byte[] payload) throws ProtocolException {
        IntegerEffectPayload event = decodeInteger(payload);
        boolean global;
        if ("true".equals(event.registryId())) {
            global = true;
        } else if ("false".equals(event.registryId())) {
            global = false;
        } else {
            throw new ProtocolException(
                    "Level event carries an invalid global flag");
        }
        player.connection.send(new ClientboundLevelEventPacket(
                event.first(), blockPos(effect), event.second(), global));
    }

    private static void sendBlockUpdate(
            ServerPlayer player,
            ClientEffectBatch.ClientEffect effect,
            byte[] payload) throws ProtocolException {
        BlockPos pos = blockPos(effect);
        net.minecraft.world.level.block.state.BlockState state;
        try {
            state = io.github.huoyucat.distributedsky.minecraft
                    .BlockStateEffectCodec.decode(payload);
            FreezeGuard.withMirrorApply(() -> {
                player.level().getChunkAt(pos).setBlockState(pos, state, 0);
                return null;
            });
        } catch (Exception exception) {
            throw new ProtocolException(
                    "Could not apply block-state mirror update", exception);
        }
        player.connection.send(
                new ClientboundBlockUpdatePacket(pos, state));
    }

    private static void sendBlockEntityUpdate(
            ServerPlayer player,
            ClientEffectBatch.ClientEffect effect,
            byte[] payload) throws ProtocolException {
        BlockPos pos = blockPos(effect);
        io.github.huoyucat.distributedsky.minecraft
                .BlockEntityEffectCodec.Decoded decoded;
        try {
            decoded = io.github.huoyucat.distributedsky.minecraft
                    .BlockEntityEffectCodec.decode(payload);
            BlockEntity blockEntity = FreezeGuard.withMirrorApply(() ->
                    player.level()
                            .getChunkAt(pos)
                            .getBlockEntity(
                                    pos,
                                    LevelChunk.EntityCreationType.IMMEDIATE));
            if (blockEntity == null
                    || blockEntity.getType()
                    != BuiltInRegistries.BLOCK_ENTITY_TYPE
                    .getValue(decoded.typeId())) {
                throw new ProtocolException(
                        "Block-entity effect type does not match mirror block");
            }
            FreezeGuard.withMirrorApply(() -> {
                blockEntity.loadWithComponents(TagValueInput.create(
                        net.minecraft.util.ProblemReporter.DISCARDING,
                        player.level().registryAccess(),
                        decoded.tag()));
                return null;
            });
            player.connection.send(ClientboundBlockEntityDataPacket.create(
                    blockEntity,
                    (ignored, registryAccess) -> decoded.tag()));
        } catch (ProtocolException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new ProtocolException(
                    "Could not apply block-entity mirror update",
                    exception);
        }
    }

    private static SoundEffectPayload decodeSound(byte[] payload)
            throws ProtocolException {
        return JsonCodec.fromJsonStrict(
                payload, SoundEffectPayload.class, SOUND_FIELDS);
    }

    private static IntegerEffectPayload decodeInteger(byte[] payload)
            throws ProtocolException {
        return JsonCodec.fromJsonStrict(
                payload, IntegerEffectPayload.class, INTEGER_FIELDS);
    }

    private static Holder<SoundEvent> sound(String id)
            throws ProtocolException {
        return BuiltInRegistries.SOUND_EVENT
                .get(Identifier.parse(id))
                .orElseThrow(() -> new ProtocolException(
                        "Unknown sound registry id: " + id));
    }

    private static SoundSource source(String value)
            throws ProtocolException {
        try {
            return SoundSource.valueOf(value);
        } catch (IllegalArgumentException exception) {
            throw new ProtocolException(
                    "Unknown sound source: " + value, exception);
        }
    }

    private static void requireAnimation(int animation)
            throws ProtocolException {
        if (animation != ClientboundAnimatePacket.SWING_MAIN_HAND
                && animation != ClientboundAnimatePacket.WAKE_UP
                && animation != ClientboundAnimatePacket.SWING_OFF_HAND
                && animation != ClientboundAnimatePacket.CRITICAL_HIT
                && animation != ClientboundAnimatePacket.MAGIC_CRITICAL_HIT) {
            throw new ProtocolException(
                    "Unsupported entity animation id: " + animation);
        }
    }

    private static Entity requireEntity(
            ServerPlayer player,
            ClientEffectBatch.ClientEffect effect) throws ProtocolException {
        if (effect.entityUuid() == null) {
            throw new ProtocolException(
                    effect.kind() + " omitted entity UUID");
        }
        Entity entity = player.level().getEntityInAnyDimension(
                effect.entityUuid());
        if (entity == null) {
            throw new ProtocolException(
                    "Client effect references an unknown mirror entity: "
                            + effect.entityUuid());
        }
        return entity;
    }

    private static BlockPos blockPos(
            ClientEffectBatch.ClientEffect effect) throws ProtocolException {
        try {
            return new BlockPos(
                    Math.toIntExact(effect.posX()),
                    Math.toIntExact(effect.posY()),
                    Math.toIntExact(effect.posZ()));
        } catch (ArithmeticException exception) {
            throw new ProtocolException(
                    "Client effect block position is outside integer range",
                    exception);
        }
    }

    private static BlockPos ownedBlockPos(
            ShardDefinition shard,
            ClientEffectBatch.ClientEffect effect) throws ProtocolException {
        BlockPos pos = blockPos(effect);
        if (!shard.owns(
                Math.floorDiv(pos.getX(), 16),
                Math.floorDiv(pos.getZ(), 16))) {
            throw new ProtocolException(
                    effect.kind() + " targets outside the owned chunk");
        }
        return pos;
    }

    private static void requireOwned(
            ShardDefinition shard,
            double x,
            double z,
            String description) throws ProtocolException {
        if (!shard.owns(
                Math.floorDiv((int) Math.floor(x), 16),
                Math.floorDiv((int) Math.floor(z), 16))) {
            throw new ProtocolException(
                    description + " targets outside the owned chunk");
        }
    }

    private static byte[] payload(
            ClientEffectBatch.ClientEffect effect,
            List<byte[]> payloads) throws ProtocolException {
        int index = effect.payloadIndex();
        if (index < 0 || index >= payloads.size()) {
            throw new ProtocolException(
                    "Client effect omitted its semantic payload");
        }
        return payloads.get(index);
    }
}
