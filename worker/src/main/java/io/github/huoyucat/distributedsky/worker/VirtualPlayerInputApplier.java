package io.github.huoyucat.distributedsky.worker;

import io.github.huoyucat.distributedsky.common.JsonCodec;
import io.github.huoyucat.distributedsky.common.PlayerAbilitiesPayload;
import io.github.huoyucat.distributedsky.common.PlayerControlsPayload;
import io.github.huoyucat.distributedsky.common.PlayerHotbarPayload;
import io.github.huoyucat.distributedsky.common.PlayerIdentity;
import io.github.huoyucat.distributedsky.common.PlayerInput;
import io.github.huoyucat.distributedsky.common.PlayerInputPayloads;
import io.github.huoyucat.distributedsky.common.PlayerMovePayload;
import io.github.huoyucat.distributedsky.common.PlayerActionPayload;
import io.github.huoyucat.distributedsky.common.UseItemOnPayload;
import io.github.huoyucat.distributedsky.common.UseItemPayload;
import io.github.huoyucat.distributedsky.common.EntityInteractionPayload;
import io.github.huoyucat.distributedsky.common.ContainerClickPayload;
import io.github.huoyucat.distributedsky.common.ContainerClosePayload;
import io.github.huoyucat.distributedsky.common.ProtocolException;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import net.minecraft.network.HashedStack;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerAbilitiesPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerInputPacket;
import net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemPacket;
import net.minecraft.network.protocol.game.ServerboundAttackPacket;
import net.minecraft.network.protocol.game.ServerboundInteractPacket;
import net.minecraft.network.protocol.game.ServerboundSetCreativeModeSlotPacket;
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket;
import net.minecraft.network.protocol.game.ServerboundContainerClosePacket;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Abilities;
import net.minecraft.world.entity.player.Input;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.inventory.ContainerInput;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Applies already ordered Central inputs through vanilla packet handlers and
 * retains a 64-entry replay window for idempotent retransmission detection.
 */
public final class VirtualPlayerInputApplier {
    private static final int REPLAY_WINDOW = 64;
    private static final Set<String> MOVE_FIELDS = Set.of(
            "hasPosition", "hasRotation", "x", "y", "z",
            "yaw", "pitch", "onGround", "horizontalCollision");
    private static final Set<String> CONTROL_FIELDS = Set.of(
            "forward", "backward", "left", "right",
            "jump", "shift", "sprint");
    private static final Set<String> ABILITY_FIELDS = Set.of("flying");
    private static final Set<String> HOTBAR_FIELDS = Set.of("slot");
    private static final Set<String> ACTION_FIELDS = Set.of(
            "action", "x", "y", "z", "face", "sequence");
    private static final Set<String> USE_ON_FIELDS = Set.of(
            "hand", "blockX", "blockY", "blockZ", "face",
            "hitX", "hitY", "hitZ", "inside", "worldBorderHit", "sequence");
    private static final Set<String> USE_FIELDS = Set.of(
            "hand", "sequence", "yaw", "pitch");

    private static final Set<String> ENTITY_FIELDS = Set.of(
            "entityId", "action", "hand",
            "locationX", "locationY", "locationZ", "secondaryAction");
    private static final Set<String> CONTAINER_CLICK_FIELDS = Set.of(
            "menuSessionId", "stateId", "slot", "button", "input");
    private static final Set<String> CONTAINER_CLOSE_FIELDS =
            Set.of("menuSessionId");

    private final Map<Long, ReplayEntry> replayHashes =
            new LinkedHashMap<>(REPLAY_WINDOW + 1, 0.75F, false);
    private PlayerIdentity identity;
    private long lastAppliedSeq;

    public AppliedPlayerInputs apply(
            PlayerIdentity requestIdentity,
            long minSeqExpected,
            List<PlayerInput> inputs,
            List<byte[]> payloads,
            VirtualPlayerSession session) throws ProtocolException {
        PlayerInputPayloads.validate(requestIdentity, inputs, payloads);
        bind(requestIdentity, minSeqExpected, session);

        List<Long> applied = new ArrayList<>();
        List<Long> rejected = new ArrayList<>();
        for (PlayerInput input : inputs) {
            if (input.seq() <= lastAppliedSeq) {
                ReplayEntry replay = replayHashes.get(input.seq());
                if (replay == null || !replay.inputHash().equals(input.inputHash())) {
                    throw new ProtocolException(
                            "Replayed input is outside the window or hash-mismatched: "
                                    + input.seq());
                }
                (replay.rejected() ? rejected : applied).add(input.seq());
                continue;
            }
            if (input.seq() != Math.addExact(lastAppliedSeq, 1L)) {
                throw new ProtocolException(
                        "PlayerInput sequence gap: expected "
                                + (lastAppliedSeq + 1) + " but received " + input.seq());
            }
            if (input.payloadIndex() < 0) {
                throw new ProtocolException(
                        "Player input type requires a payload: " + input.type());
            }
            boolean accepted =
                    applyOne(input, payloads.get(input.payloadIndex()), session);
            lastAppliedSeq = input.seq();
            replayHashes.put(
                    input.seq(), new ReplayEntry(input.inputHash(), !accepted));
            trimReplayWindow();
            (accepted ? applied : rejected).add(input.seq());
        }
        return new AppliedPlayerInputs(
                lastAppliedSeq,
                applied.stream().mapToLong(Long::longValue).toArray(),
                rejected.stream().mapToLong(Long::longValue).toArray());
    }

    public long lastAppliedSeq() {
        return lastAppliedSeq;
    }

    private void bind(
            PlayerIdentity requestIdentity,
            long minSeqExpected,
            VirtualPlayerSession session) throws ProtocolException {
        if (!requestIdentity.playerId().equals(session.player().getUUID())) {
            throw new ProtocolException(
                    "PlayerIdentity UUID does not match VirtualPlayer");
        }
        if (identity == null) {
            if (minSeqExpected < 1) {
                throw new ProtocolException("First PlayerInput sequence must start at 1 or later");
            }
            identity = requestIdentity;
            lastAppliedSeq = minSeqExpected - 1;
            return;
        }
        if (!identity.equals(requestIdentity)) {
            throw new ProtocolException(
                    "Player identity/session/ownership changed without transfer");
        }
        if (minSeqExpected != Math.addExact(lastAppliedSeq, 1L)) {
            throw new ProtocolException(
                    "Central minSeqExpected does not match Worker input head");
        }
    }

    private static boolean applyOne(
            PlayerInput input,
            byte[] payload,
            VirtualPlayerSession session) throws ProtocolException {
        return switch (input.type()) {
            case MOVE -> applyMove(payload, session);
            case PLAYER_CONTROLS -> {
                applyControls(payload, session);
                yield true;
            }
            case ABILITIES -> {
                applyAbilities(payload, session);
                yield true;
            }
            case SET_CARRIED_ITEM -> {
                applyHotbar(payload, session);
                yield true;
            }
            case PLAYER_ACTION -> {
                applyPlayerAction(payload, session);
                yield true;
            }
            case USE_ITEM_ON -> {
                applyUseItemOn(payload, session);
                yield true;
            }
            case USE_ITEM -> {
                applyUseItem(payload, session);
                yield true;
            }
            case ATTACK_ENTITY, INTERACT_ENTITY ->
                    applyEntityInteraction(payload, session);
            case SET_CREATIVE_SLOT -> {
                applyCreativeSlot(payload, session);
                yield true;
            }
            case CONTAINER_CLICK -> applyContainerClick(payload, session);
            case CONTAINER_CLOSE -> {
                applyContainerClose(payload, session);
                yield true;
            }
            default -> throw new ProtocolException(
                    "Player input type is not implemented by this Worker build: "
                            + input.type());
        };
    }

    private static boolean applyMove(
            byte[] payload, VirtualPlayerSession session) throws ProtocolException {
        PlayerMovePayload move = JsonCodec.fromJsonStrict(
                payload, PlayerMovePayload.class, MOVE_FIELDS);
        if (move.hasPosition()) {
            net.minecraft.server.level.ServerPlayer player = session.player();
            net.minecraft.world.phys.AABB target = player.getBoundingBox().move(
                    move.x() - player.getX(),
                    move.y() - player.getY(),
                    move.z() - player.getZ());
            if (!WorkerGuard.allowsOwnedBox(target)) {
                // The real client has already predicted this movement. Keep
                // the authoritative player at its last valid position and
                // emit a semantic absolute correction for Central.
                session.captureCurrentPositionCorrection();
                return false;
            }
        }
        ServerboundMovePlayerPacket packet;
        if (move.hasPosition() && move.hasRotation()) {
            packet = new ServerboundMovePlayerPacket.PosRot(
                    move.x(), move.y(), move.z(), move.yaw(), move.pitch(),
                    move.onGround(), move.horizontalCollision());
        } else if (move.hasPosition()) {
            packet = new ServerboundMovePlayerPacket.Pos(
                    move.x(), move.y(), move.z(),
                    move.onGround(), move.horizontalCollision());
        } else if (move.hasRotation()) {
            packet = new ServerboundMovePlayerPacket.Rot(
                    move.yaw(), move.pitch(),
                    move.onGround(), move.horizontalCollision());
        } else {
            packet = new ServerboundMovePlayerPacket.StatusOnly(
                    move.onGround(), move.horizontalCollision());
        }
        session.listener().handleMovePlayer(packet);
        return true;
    }

    private static void applyControls(
            byte[] payload, VirtualPlayerSession session) throws ProtocolException {
        PlayerControlsPayload controls = JsonCodec.fromJsonStrict(
                payload, PlayerControlsPayload.class, CONTROL_FIELDS);
        session.listener().handlePlayerInput(
                new ServerboundPlayerInputPacket(new Input(
                        controls.forward(),
                        controls.backward(),
                        controls.left(),
                        controls.right(),
                        controls.jump(),
                        controls.shift(),
                        controls.sprint())));
    }

    private static void applyAbilities(
            byte[] payload, VirtualPlayerSession session) throws ProtocolException {
        PlayerAbilitiesPayload abilitiesPayload = JsonCodec.fromJsonStrict(
                payload, PlayerAbilitiesPayload.class, ABILITY_FIELDS);
        Abilities abilities = new Abilities();
        abilities.flying = abilitiesPayload.flying();
        session.listener().handlePlayerAbilities(
                new ServerboundPlayerAbilitiesPacket(abilities));
    }

    private static void applyHotbar(
            byte[] payload, VirtualPlayerSession session) throws ProtocolException {
        PlayerHotbarPayload hotbar = JsonCodec.fromJsonStrict(
                payload, PlayerHotbarPayload.class, HOTBAR_FIELDS);
        session.listener().handleSetCarriedItem(
                new ServerboundSetCarriedItemPacket(hotbar.slot()));
    }

    private static void applyPlayerAction(
            byte[] payload, VirtualPlayerSession session) throws ProtocolException {
        PlayerActionPayload action = JsonCodec.fromJsonStrict(
                payload, PlayerActionPayload.class, ACTION_FIELDS);
        session.listener().handlePlayerAction(
                new ServerboundPlayerActionPacket(
                        ServerboundPlayerActionPacket.Action.valueOf(
                                action.action().name()),
                        new BlockPos(action.x(), action.y(), action.z()),
                        Direction.valueOf(action.face().name()),
                        action.sequence()));
    }

    private static void applyUseItemOn(
            byte[] payload, VirtualPlayerSession session) throws ProtocolException {
        UseItemOnPayload use = JsonCodec.fromJsonStrict(
                payload, UseItemOnPayload.class, USE_ON_FIELDS);
        BlockHitResult hit = new BlockHitResult(
                new Vec3(use.hitX(), use.hitY(), use.hitZ()),
                Direction.valueOf(use.face().name()),
                new BlockPos(use.blockX(), use.blockY(), use.blockZ()),
                use.inside(),
                use.worldBorderHit());
        session.listener().handleUseItemOn(
                new ServerboundUseItemOnPacket(
                        InteractionHand.valueOf(use.hand().name()),
                        hit,
                        use.sequence()));
    }

    private static void applyUseItem(
            byte[] payload, VirtualPlayerSession session) throws ProtocolException {
        UseItemPayload use = JsonCodec.fromJsonStrict(
                payload, UseItemPayload.class, USE_FIELDS);
        session.listener().handleUseItem(
                new ServerboundUseItemPacket(
                        InteractionHand.valueOf(use.hand().name()),
                        use.sequence(),
                        use.yaw(),
                        use.pitch()));
    }

    private static boolean applyEntityInteraction(
            byte[] payload, VirtualPlayerSession session) throws ProtocolException {
        EntityInteractionPayload interaction = JsonCodec.fromJsonStrict(
                payload, EntityInteractionPayload.class, ENTITY_FIELDS);
        Entity target = session.player().level()
                .getEntityInAnyDimension(interaction.entityId());
        if (target == null
                || !WorkerGuard.allowsPosition(target.getX(), target.getZ())) {
            return false;
        }
        if (interaction.action() == EntityInteractionPayload.Action.ATTACK) {
            session.listener().handleAttack(
                    new ServerboundAttackPacket(target.getId()));
            return true;
        }
        Vec3 location = interaction.action()
                == EntityInteractionPayload.Action.INTERACT_AT
                ? new Vec3(
                interaction.locationX(),
                interaction.locationY(),
                interaction.locationZ())
                : null;
        session.listener().handleInteract(
                new ServerboundInteractPacket(
                        target.getId(),
                        InteractionHand.valueOf(interaction.hand().name()),
                        location,
                        interaction.secondaryAction()));
        return true;
    }

    private static void applyCreativeSlot(
            byte[] payload, VirtualPlayerSession session) throws ProtocolException {
        try {
            io.github.huoyucat.distributedsky.minecraft.CreativeSlotPayloadCodec
                    .CreativeSlotMutation mutation =
                    io.github.huoyucat.distributedsky.minecraft
                            .CreativeSlotPayloadCodec.decode(
                                    session.player().level().getServer(),
                                    payload);
            session.listener().handleSetCreativeModeSlot(
                    new ServerboundSetCreativeModeSlotPacket(
                            mutation.slot(), mutation.stack()));
        } catch (java.io.IOException | IllegalArgumentException exception) {
            throw new ProtocolException(
                    "Invalid creative-slot payload", exception);
        }
    }

    private static boolean applyContainerClick(
            byte[] payload, VirtualPlayerSession session) throws ProtocolException {
        ContainerClickPayload click = JsonCodec.fromJsonStrict(
                payload, ContainerClickPayload.class, CONTAINER_CLICK_FIELDS);
        if (!click.menuSessionId().equals(session.menuSessionId())) {
            // A menu may close or be replaced on the Worker while an already
            // transmitted client click is still in flight. This is a normal
            // vanilla race, not shard corruption. Reject the stale semantic
            // session and capture a full correction for Central to mirror.
            session.player().containerMenu.sendAllDataToRemote();
            return false;
        }
        // Deliberately pass the client state id through unchanged. Vanilla's
        // handler still applies the click, detects a stale state id itself and
        // broadcasts the full menu state. Treating this recoverable prediction
        // mismatch as a fatal protocol error used to stop the whole Worker.
        session.listener().handleContainerClick(
                new ServerboundContainerClickPacket(
                        session.player().containerMenu.containerId,
                        click.stateId(),
                        (short) click.slot(),
                        (byte) click.button(),
                        ContainerInput.valueOf(click.input().name()),
                        new Int2ObjectOpenHashMap<>(),
                        HashedStack.EMPTY));
        return true;
    }

    private static void applyContainerClose(
            byte[] payload, VirtualPlayerSession session) throws ProtocolException {
        ContainerClosePayload close = JsonCodec.fromJsonStrict(
                payload, ContainerClosePayload.class, CONTAINER_CLOSE_FIELDS);
        if (!close.menuSessionId().equals(session.menuSessionId())) {
            throw new ProtocolException(
                    "Container close references a stale menu session");
        }
        session.listener().handleContainerClose(
                new ServerboundContainerClosePacket(
                        session.player().containerMenu.containerId));
    }

    private void trimReplayWindow() {
        while (replayHashes.size() > REPLAY_WINDOW) {
            Long oldest = replayHashes.keySet().iterator().next();
            replayHashes.remove(oldest);
        }
    }

    private record ReplayEntry(String inputHash, boolean rejected) {
    }
}
