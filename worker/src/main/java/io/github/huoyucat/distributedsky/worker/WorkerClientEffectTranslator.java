package io.github.huoyucat.distributedsky.worker;

import io.github.huoyucat.distributedsky.common.ClientEffectBatch;
import io.github.huoyucat.distributedsky.common.IntegerEffectPayload;
import io.github.huoyucat.distributedsky.common.JsonCodec;
import io.github.huoyucat.distributedsky.common.PlayerPositionEffectPayload;
import io.github.huoyucat.distributedsky.common.SnapshotHash;
import io.github.huoyucat.distributedsky.common.SoundEffectPayload;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundAnimatePacket;
import net.minecraft.network.protocol.game.ClientboundBlockEventPacket;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundLevelEventPacket;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundSoundEntityPacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.PositionMoveRotation;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * Converts the safe, client-visible subset of captured vanilla packets into
 * process-independent effects. Unknown packets are intentionally ignored;
 * raw packet bytes and Worker-local numeric ids are never forwarded.
 */
public final class WorkerClientEffectTranslator {
    private WorkerClientEffectTranslator() {
    }

    public static ClientEffectBatch translate(
            VirtualPlayerSession session,
            List<Packet<?>> packets,
            List<byte[]> framePayloads) {
        List<ClientEffectBatch.ClientEffect> effects = new ArrayList<>();
        for (Packet<?> packet : packets) {
            if (packet instanceof ClientboundPlayerPositionPacket position) {
                PositionMoveRotation change = position.change();
                add(
                        effects,
                        framePayloads,
                        ClientEffectBatch.PLAYER_POSITION,
                        null,
                        null,
                        new PlayerPositionEffectPayload(
                                change.position().x(),
                                change.position().y(),
                                change.position().z(),
                                change.deltaMovement().x(),
                                change.deltaMovement().y(),
                                change.deltaMovement().z(),
                                change.yRot(),
                                change.xRot(),
                                position.relatives().stream()
                                        .map(Enum::name)
                                        .sorted(Comparator.naturalOrder())
                                        .toList()));
            } else if (packet instanceof ClientboundSoundPacket sound) {
                add(
                        effects,
                        framePayloads,
                        ClientEffectBatch.POSITIONAL_SOUND,
                        null,
                        null,
                        soundPayload(
                                sound.getSound().value().location().toString(),
                                sound.getSource().name(),
                                sound.getX(),
                                sound.getY(),
                                sound.getZ(),
                                sound.getVolume(),
                                sound.getPitch(),
                                sound.getSeed()));
            } else if (packet instanceof ClientboundSoundEntityPacket sound) {
                Entity entity = session.player().level().getEntity(sound.getId());
                if (entity != null) {
                    add(
                            effects,
                            framePayloads,
                            ClientEffectBatch.ENTITY_SOUND,
                            entity.getUUID(),
                            null,
                            soundPayload(
                                    sound.getSound().value().location().toString(),
                                    sound.getSource().name(),
                                    0.0,
                                    0.0,
                                    0.0,
                                    sound.getVolume(),
                                    sound.getPitch(),
                                    sound.getSeed()));
                }
            } else if (packet instanceof ClientboundAnimatePacket animation) {
                Entity entity =
                        session.player().level().getEntity(animation.getId());
                if (entity != null) {
                    add(
                            effects,
                            framePayloads,
                            ClientEffectBatch.ENTITY_ANIMATION,
                            entity.getUUID(),
                            null,
                            new IntegerEffectPayload(
                                    animation.getAction(), 0, null));
                }
            } else if (packet instanceof ClientboundBlockEventPacket blockEvent) {
                add(
                        effects,
                        framePayloads,
                        ClientEffectBatch.BLOCK_EVENT,
                        null,
                        blockEvent.getPos(),
                        new IntegerEffectPayload(
                                blockEvent.getB0(),
                                blockEvent.getB1(),
                                BuiltInRegistries.BLOCK
                                        .getKey(blockEvent.getBlock())
                                        .toString()));
            } else if (packet instanceof ClientboundBlockUpdatePacket update) {
                addBlockUpdate(
                        effects,
                        framePayloads,
                        update.getPos(),
                        update.getBlockState());
            } else if (packet
                    instanceof ClientboundSectionBlocksUpdatePacket updates) {
                updates.runUpdates((pos, state) -> addBlockUpdate(
                        effects, framePayloads, pos, state));
            } else if (packet
                    instanceof ClientboundBlockEntityDataPacket blockEntity) {
                try {
                    addRaw(
                            effects,
                            framePayloads,
                            ClientEffectBatch.BLOCK_ENTITY_UPDATE,
                            null,
                            blockEntity.getPos(),
                            io.github.huoyucat.distributedsky.minecraft
                                    .BlockEntityEffectCodec.encode(
                                            blockEntity.getType(),
                                            blockEntity.getTag()));
                } catch (java.io.IOException exception) {
                    throw new IllegalStateException(
                            "Could not encode block-entity effect",
                            exception);
                }
            } else if (packet instanceof ClientboundLevelEventPacket levelEvent) {
                add(
                        effects,
                        framePayloads,
                        ClientEffectBatch.LEVEL_EVENT,
                        null,
                        levelEvent.getPos(),
                        new IntegerEffectPayload(
                                levelEvent.getType(),
                                levelEvent.getData(),
                                Boolean.toString(levelEvent.isGlobalEvent())));
            }
        }
        return new ClientEffectBatch(effects);
    }

    private static void addBlockUpdate(
            List<ClientEffectBatch.ClientEffect> effects,
            List<byte[]> framePayloads,
            BlockPos pos,
            net.minecraft.world.level.block.state.BlockState state) {
        try {
            addRaw(
                    effects,
                    framePayloads,
                    ClientEffectBatch.BLOCK_UPDATE,
                    null,
                    pos,
                    io.github.huoyucat.distributedsky.minecraft
                            .BlockStateEffectCodec.encode(state));
        } catch (java.io.IOException exception) {
            throw new IllegalStateException(
                    "Could not encode block-state effect",
                    exception);
        }
    }

    private static SoundEffectPayload soundPayload(
            String soundId,
            String source,
            double x,
            double y,
            double z,
            float volume,
            float pitch,
            long seed) {
        return new SoundEffectPayload(
                soundId, source, x, y, z, volume, pitch, seed);
    }

    private static void add(
            List<ClientEffectBatch.ClientEffect> effects,
            List<byte[]> framePayloads,
            String kind,
            UUID entityUuid,
            BlockPos pos,
            Object payloadValue) {
        byte[] payload = JsonCodec.toJsonBytes(payloadValue);
        addRaw(effects, framePayloads, kind, entityUuid, pos, payload);
    }

    private static void addRaw(
            List<ClientEffectBatch.ClientEffect> effects,
            List<byte[]> framePayloads,
            String kind,
            UUID entityUuid,
            BlockPos pos,
            byte[] payload) {
        int payloadIndex = framePayloads.size();
        framePayloads.add(payload);
        effects.add(new ClientEffectBatch.ClientEffect(
                kind,
                entityUuid,
                pos == null ? 0 : pos.getX(),
                pos == null ? 0 : pos.getY(),
                pos == null ? 0 : pos.getZ(),
                SnapshotHash.sha256(payload),
                payloadIndex,
                payload.length));
    }
}
