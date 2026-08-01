package io.github.huoyucat.distributedsky.worker.gametest;

import io.github.huoyucat.distributedsky.common.BlockCoordinate;
import io.github.huoyucat.distributedsky.common.ChunkCoordinate;
import io.github.huoyucat.distributedsky.common.JsonCodec;
import io.github.huoyucat.distributedsky.common.PlayerAbilitiesPayload;
import io.github.huoyucat.distributedsky.common.PlayerControlsPayload;
import io.github.huoyucat.distributedsky.common.PlayerHotbarPayload;
import io.github.huoyucat.distributedsky.common.PlayerIdentity;
import io.github.huoyucat.distributedsky.common.PlayerInput;
import io.github.huoyucat.distributedsky.common.PlayerMovePayload;
import io.github.huoyucat.distributedsky.common.PlayerActionPayload;
import io.github.huoyucat.distributedsky.common.ProtocolConstants;
import io.github.huoyucat.distributedsky.common.ShardDefinition;
import io.github.huoyucat.distributedsky.common.SnapshotHash;
import io.github.huoyucat.distributedsky.common.UseItemOnPayload;
import io.github.huoyucat.distributedsky.common.EntityInteractionPayload;
import io.github.huoyucat.distributedsky.common.ContainerClickPayload;
import io.github.huoyucat.distributedsky.common.ContainerClosePayload;
import io.github.huoyucat.distributedsky.common.ClientEffectBatch;
import io.github.huoyucat.distributedsky.common.ComponentKind;
import io.github.huoyucat.distributedsky.minecraft.CanonicalNbt;
import io.github.huoyucat.distributedsky.minecraft.BlockEntityEffectCodec;
import io.github.huoyucat.distributedsky.minecraft.CreativeSlotPayloadCodec;
import io.github.huoyucat.distributedsky.minecraft.PlayerStateCodec;
import io.github.huoyucat.distributedsky.worker.EncodedPlayerState;
import io.github.huoyucat.distributedsky.worker.VirtualPlayerRegistry;
import io.github.huoyucat.distributedsky.worker.VirtualPlayerSession;
import io.github.huoyucat.distributedsky.worker.WorkerGuard;
import io.github.huoyucat.distributedsky.worker.WorkerClientEffectTranslator;
import io.github.huoyucat.distributedsky.worker.WorkerStateHarvests;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundAnimatePacket;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.NaturalSpawner;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.MobCategory;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Dedicated Server proof that a Worker can host a real vanilla ServerPlayer
 * lifecycle without accepting a Netty client connection.
 */
public final class VirtualPlayerGameTest {
    @GameTest(maxTicks = 40)
    public void virtualPlayerUsesVanillaLifecycleWithoutNetwork(
            GameTestHelper helper) throws Exception {
        ServerLevel level = helper.getLevel();
        BlockPos spawn = helper.absolutePos(new BlockPos(1, 2, 1));
        helper.setBlock(new BlockPos(1, 1, 1), Blocks.BEDROCK);
        int chunkX = Math.floorDiv(spawn.getX(), 16);
        int chunkZ = Math.floorDiv(spawn.getZ(), 16);
        UUID playerId = UUID.randomUUID();
        ShardDefinition shard = new ShardDefinition(
                UUID.randomUUID(),
                "gametest-shard",
                "minecraft:overworld",
                new BlockCoordinate(spawn.getX(), spawn.getY(), spawn.getZ()),
                new ChunkCoordinate(chunkX, chunkZ),
                "gametest-worker",
                ProtocolConstants.HALO_RADIUS);

        WorkerGuard.configure(shard);
        WorkerGuard.setPhase(WorkerGuard.Phase.COUNTING);
        try (VirtualPlayerSession session = VirtualPlayerSession.open(
                level.getServer(),
                level,
                playerId,
                "DskyVirtual",
                spawn.getX() + 0.5,
                spawn.getY(),
                spawn.getZ() + 0.5,
                0.0F,
                0.0F)) {
            helper.assertTrue(
                    session.player().level() == level,
                    "Virtual player was attached to the wrong level");
            helper.assertTrue(
                    level.getServer().getPlayerList().getPlayer(playerId)
                            == session.player(),
                    "Virtual player was not registered in vanilla PlayerList");
            helper.assertTrue(
                    VirtualPlayerRegistry.isVirtual(session.player()),
                    "Virtual player marker was not registered");
            helper.assertTrue(
                    session.player().gameMode.getGameModeForPlayer()
                            == GameType.CREATIVE,
                    "Virtual player did not enter creative mode");
            helper.assertTrue(
                    session.capturedPacketCount() == 0,
                    "Initial login packets leaked into frame effect capture");

            LevelChunk ownedChunk = level.getChunk(chunkX, chunkZ);
            LevelChunk haloChunk = level.getChunk(chunkX + 1, chunkZ);
            long ownedInhabitedBefore = ownedChunk.getInhabitedTime();
            long haloInhabitedBefore = haloChunk.getInhabitedTime();
            java.lang.reflect.Method tickSpawningChunk =
                    net.minecraft.server.level.ServerChunkCache.class
                            .getDeclaredMethod(
                                    "tickSpawningChunk",
                                    LevelChunk.class,
                                    long.class,
                                    List.class,
                                    NaturalSpawner.SpawnState.class);
            tickSpawningChunk.setAccessible(true);
            tickSpawningChunk.invoke(
                    level.getChunkSource(), ownedChunk, 1L,
                    List.<MobCategory>of(), null);
            tickSpawningChunk.invoke(
                    level.getChunkSource(), haloChunk, 1L,
                    List.<MobCategory>of(), null);
            helper.assertTrue(
                    ownedChunk.getInhabitedTime()
                            == ownedInhabitedBefore + 1L,
                    "Owned chunk spawning metadata did not advance");
            helper.assertTrue(
                    haloChunk.getInhabitedTime() == haloInhabitedBefore,
                    "Read-only halo spawning metadata advanced");

            EncodedPlayerState first = session.encodeState();
            EncodedPlayerState repeated = session.encodeState();
            PlayerStateCodec.EncodedPlayerState shared =
                    PlayerStateCodec.encode(
                            level.getServer(),
                            session.player(),
                            session.menuSessionId());
            helper.assertTrue(
                    first.stateHash().equals(repeated.stateHash()),
                    "Unchanged virtual player state was not canonical");
            helper.assertTrue(
                    first.stateHash().equals(shared.stateHash())
                            && first.payloadHash().equals(
                            shared.payloadHash()),
                    "Worker and shared canonical player encoders diverged");
            helper.assertTrue(
                    CanonicalNbt.decodePayload(first.payload())
                            .getCompoundOrEmpty("inventory")
                            .getIntOr("selectedSlot", -1) >= 0,
                    "Canonical player payload omitted inventory state");

            session.player().getInventory().setItem(
                    0, new ItemStack(Items.DIAMOND, 7));
            EncodedPlayerState changed = session.encodeState();
            helper.assertTrue(
                    !first.stateHash().equals(changed.stateHash()),
                    "Inventory mutation did not change the player state hash");

            PlayerIdentity identity = new PlayerIdentity(
                    playerId, "DskyVirtual", UUID.randomUUID(), 1);
            List<byte[]> inputPayloads = new ArrayList<>();
            List<PlayerInput> inputs = List.of(
                    input(identity, 1, PlayerInput.PlayerInputType.SET_CARRIED_ITEM,
                            new PlayerHotbarPayload(2), inputPayloads),
                    input(identity, 2, PlayerInput.PlayerInputType.ABILITIES,
                            new PlayerAbilitiesPayload(true), inputPayloads),
                    input(identity, 3, PlayerInput.PlayerInputType.MOVE,
                            new PlayerMovePayload(
                                    true, true,
                                    spawn.getX() + 1.5,
                                    spawn.getY(),
                                    spawn.getZ() + 0.5,
                                    45.0F, 0.0F,
                                    true, false),
                            inputPayloads),
                    input(identity, 4, PlayerInput.PlayerInputType.PLAYER_CONTROLS,
                            new PlayerControlsPayload(
                                    true, false, false, false,
                                    false, false, true),
                            inputPayloads));
            helper.assertTrue(
                    session.applyInputs(identity, 1, inputs, inputPayloads)
                            .lastAppliedSeq() == 4,
                    "Worker did not apply a contiguous input sequence");
            helper.assertTrue(
                    session.player().getInventory().getSelectedSlot() == 2,
                    "Vanilla hotbar handler was not used");
            helper.assertTrue(
                    session.player().getAbilities().flying,
                    "Vanilla abilities handler was not used");
            helper.assertTrue(
                    Math.abs(session.player().getX() - (spawn.getX() + 1.5)) < 0.01,
                    "Vanilla movement handler was not used");

            PlayerInput replay = remapPayload(inputs.getLast(), 0);
            helper.assertTrue(
                    session.applyInputs(
                            identity,
                            5,
                            List.of(replay),
                            List.of(inputPayloads.getLast()))
                            .lastAppliedSeq() == 4,
                    "Identical replay was not deduplicated");

            int ownedMinX = chunkX * 16;
            int ownedMaxX = ownedMinX + 15;
            int targetX = spawn.getX() + 3 <= ownedMaxX
                    ? spawn.getX() + 3 : spawn.getX() - 3;
            BlockPos support =
                    new BlockPos(targetX, spawn.getY() - 1, spawn.getZ());
            BlockPos placed = support.above();
            level.setBlockAndUpdate(support, Blocks.BEDROCK.defaultBlockState());
            session.player().getInventory().setItem(
                    2, new ItemStack(Items.STONE, 64));

            List<byte[]> placePayloads = new ArrayList<>();
            PlayerInput place = input(
                    identity,
                    5,
                    PlayerInput.PlayerInputType.USE_ITEM_ON,
                    new UseItemOnPayload(
                            UseItemOnPayload.Hand.MAIN_HAND,
                            support.getX(),
                            support.getY(),
                            support.getZ(),
                            PlayerActionPayload.Face.UP,
                            support.getX() + 0.5,
                            support.getY() + 1.0,
                            support.getZ() + 0.5,
                            false,
                            false,
                            1),
                    placePayloads);
            session.applyInputs(
                    identity, 5, List.of(place), placePayloads);
            helper.assertTrue(
                    level.getBlockState(placed).is(Blocks.STONE),
                    "Vanilla use-item-on handler did not place a block");

            List<byte[]> breakPayloads = new ArrayList<>();
            PlayerInput destroy = input(
                    identity,
                    6,
                    PlayerInput.PlayerInputType.PLAYER_ACTION,
                    new PlayerActionPayload(
                            PlayerActionPayload.Action.START_DESTROY_BLOCK,
                            placed.getX(),
                            placed.getY(),
                            placed.getZ(),
                            PlayerActionPayload.Face.UP,
                            2),
                    breakPayloads);
            session.applyInputs(
                    identity, 6, List.of(destroy), breakPayloads);
            helper.assertTrue(
                    level.getBlockState(placed).isAir(),
                    "Vanilla player-action handler did not break a creative block");

            ArmorStand target = new ArmorStand(
                    level,
                    support.getX() + 0.5,
                    spawn.getY(),
                    support.getZ() + 0.5);
            helper.assertTrue(
                    level.addFreshEntity(target),
                    "Could not add attack target inside owned chunk");
            List<byte[]> attackPayloads = new ArrayList<>();
            List<PlayerInput> attacks = List.of(
                    input(
                            identity,
                            7,
                            PlayerInput.PlayerInputType.ATTACK_ENTITY,
                            attack(target.getUUID()),
                            attackPayloads),
                    input(
                            identity,
                            8,
                            PlayerInput.PlayerInputType.ATTACK_ENTITY,
                            attack(target.getUUID()),
                            attackPayloads));
            session.applyInputs(identity, 7, attacks, attackPayloads);
            helper.assertTrue(
                    target.isRemoved(),
                    "Vanilla attack handler did not affect the UUID-selected entity");

            List<byte[]> missingPayloads = new ArrayList<>();
            PlayerInput missing = input(
                    identity,
                    9,
                    PlayerInput.PlayerInputType.ATTACK_ENTITY,
                    attack(UUID.randomUUID()),
                    missingPayloads);
            helper.assertTrue(
                    session.applyInputs(
                            identity, 9, List.of(missing), missingPayloads)
                            .rejectedSeqs().length == 1,
                    "Missing UUID target was not rejected without failing the session");

            ArmorStand persisted = new ArmorStand(
                    level,
                    support.getX() + 0.5,
                    spawn.getY(),
                    support.getZ() + 0.5);
            helper.assertTrue(
                    level.addFreshEntity(persisted),
                    "Could not add entity-harvest target");
            var harvestedEntities =
                    WorkerStateHarvests.harvestOwned(level, shard)
                            .get(ComponentKind.ENTITY);
            helper.assertTrue(
                    !harvestedEntities.absent()
                            && CanonicalNbt.decodePayload(
                            harvestedEntities.payload())
                            .getListOrEmpty("Entities")
                            .compoundStream()
                            .anyMatch(tag -> tag
                                    .getIntArray("UUID")
                                    .map(net.minecraft.core.UUIDUtil
                                            ::uuidFromIntArray)
                                    .filter(persisted.getUUID()::equals)
                                    .isPresent()),
                    "Live entity state was not harvested without a disk save");
            persisted.discard();

            byte[] creativePayload = CreativeSlotPayloadCodec.encode(
                    level.getServer(),
                    38,
                    new ItemStack(Items.DIAMOND, 13));
            PlayerInput creativeSlot = new PlayerInput(
                    10,
                    10,
                    "0".repeat(64),
                    PlayerInput.PlayerInputType.SET_CREATIVE_SLOT,
                    SnapshotHash.sha256(creativePayload),
                    creativePayload.length,
                    0).withComputedHash(identity);
            session.applyInputs(
                    identity,
                    10,
                    List.of(creativeSlot),
                    List.of(creativePayload));
            helper.assertTrue(
                    session.player().getInventory().getItem(2)
                            .is(Items.DIAMOND)
                            && session.player().getInventory().getItem(2)
                            .getCount() == 13,
                    "Vanilla creative-slot handler did not update the hotbar");

            level.setBlockAndUpdate(placed, Blocks.CHEST.defaultBlockState());
            helper.assertTrue(
                    level.getBlockEntity(placed) instanceof ChestBlockEntity,
                    "Could not create the test chest");
            ChestBlockEntity chest =
                    (ChestBlockEntity) level.getBlockEntity(placed);
            chest.setItem(0, new ItemStack(Items.GOLD_INGOT, 5));

            List<byte[]> openPayloads = new ArrayList<>();
            PlayerInput openChest = input(
                    identity,
                    11,
                    PlayerInput.PlayerInputType.USE_ITEM_ON,
                    new UseItemOnPayload(
                            UseItemOnPayload.Hand.MAIN_HAND,
                            placed.getX(),
                            placed.getY(),
                            placed.getZ(),
                            PlayerActionPayload.Face.UP,
                            placed.getX() + 0.5,
                            placed.getY() + 0.5,
                            placed.getZ() + 0.5,
                            false,
                            false,
                            3),
                    openPayloads);
            session.applyInputs(
                    identity, 11, List.of(openChest), openPayloads);
            helper.assertTrue(
                    session.player().containerMenu
                            != session.player().inventoryMenu,
                    "Vanilla use-item-on handler did not open the chest");
            UUID chestSession = session.menuSessionId();

            List<byte[]> clickPayloads = new ArrayList<>();
            PlayerInput clickChest = input(
                    identity,
                    12,
                    PlayerInput.PlayerInputType.CONTAINER_CLICK,
                    new ContainerClickPayload(
                            chestSession,
                            session.player().containerMenu.getStateId() + 1,
                            0,
                            0,
                            ContainerClickPayload.Input.PICKUP),
                    clickPayloads);
            session.applyInputs(
                    identity, 12, List.of(clickChest), clickPayloads);
            helper.assertTrue(
                    session.player().containerMenu.getCarried()
                            .is(Items.GOLD_INGOT)
                            && session.player().containerMenu.getCarried()
                            .getCount() == 5,
                    "Vanilla container-click handler did not recover from a stale stateId");

            List<byte[]> closePayloads = new ArrayList<>();
            PlayerInput closeChest = input(
                    identity,
                    13,
                    PlayerInput.PlayerInputType.CONTAINER_CLOSE,
                    new ContainerClosePayload(chestSession),
                    closePayloads);
            session.applyInputs(
                    identity, 13, List.of(closeChest), closePayloads);
            helper.assertTrue(
                    session.player().containerMenu
                            == session.player().inventoryMenu,
                    "Vanilla container-close handler did not close the menu");
            helper.assertTrue(
                    !session.menuSessionId().equals(chestSession),
                    "Menu session UUID was not rotated after close");

            List<byte[]> statusPayloads = new ArrayList<>();
            PlayerInput statusOnly = input(
                    identity,
                    14,
                    PlayerInput.PlayerInputType.MOVE,
                    new PlayerMovePayload(
                            false, false,
                            session.player().getX(),
                            session.player().getY(),
                            session.player().getZ(),
                            session.player().getYRot(),
                            session.player().getXRot(),
                            true, false),
                    statusPayloads);
            helper.assertTrue(
                    session.applyInputs(
                            identity, 14, List.of(statusOnly), statusPayloads)
                            .lastAppliedSeq() == 14,
                    "Vanilla status-only movement packet was not applied");

            session.drainPackets();
            List<byte[]> boundaryPayloads = new ArrayList<>();
            PlayerInput outsideMove = input(
                    identity,
                    15,
                    PlayerInput.PlayerInputType.MOVE,
                    new PlayerMovePayload(
                            true, false,
                            chunkX * 16.0 - 0.01,
                            session.player().getY(),
                            session.player().getZ(),
                            session.player().getYRot(),
                            session.player().getXRot(),
                            true, false),
                    boundaryPayloads);
            helper.assertTrue(
                    session.applyInputs(
                            identity, 15, List.of(outsideMove), boundaryPayloads)
                            .rejectedSeqs().length == 1,
                    "Owned-chunk boundary did not reject an absolute movement packet");
            helper.assertTrue(
                    WorkerGuard.allowsOwnedBox(
                            session.player().getBoundingBox()),
                    "Rejected absolute movement moved the authoritative player");
            helper.assertTrue(
                    session.drainPackets().stream().anyMatch(
                            ClientboundPlayerPositionPacket.class::isInstance),
                    "Rejected boundary movement omitted the client correction");

            session.listener().teleport(
                    spawn.getX() + 1.5,
                    spawn.getY(),
                    spawn.getZ() + 0.5,
                    45.0F,
                    0.0F);
            List<Packet<?>> correctionPackets =
                    new ArrayList<>(session.drainPackets());
            helper.assertTrue(
                    !correctionPackets.isEmpty(),
                    "Vanilla outbound correction packet was not captured");
            correctionPackets.add(new ClientboundAnimatePacket(
                    session.player(),
                    ClientboundAnimatePacket.SWING_MAIN_HAND));
            correctionPackets.add(new ClientboundBlockUpdatePacket(
                    placed, Blocks.CHEST.defaultBlockState()));
            correctionPackets.add(
                    ClientboundBlockEntityDataPacket.create(chest));
            BlockPos bulkPlaced = placed.offset(1, 0, 0);
            level.setBlockAndUpdate(
                    bulkPlaced, Blocks.GOLD_BLOCK.defaultBlockState());
            it.unimi.dsi.fastutil.shorts.ShortSet bulkPositions =
                    new it.unimi.dsi.fastutil.shorts.ShortOpenHashSet();
            bulkPositions.add(SectionPos.sectionRelativePos(bulkPlaced));
            correctionPackets.add(new ClientboundSectionBlocksUpdatePacket(
                    SectionPos.of(bulkPlaced),
                    bulkPositions,
                    level.getChunkAt(bulkPlaced).getSection(
                            level.getSectionIndex(bulkPlaced.getY()))));
            List<byte[]> effectPayloads = new ArrayList<>();
            ClientEffectBatch effects = WorkerClientEffectTranslator.translate(
                    session, correctionPackets, effectPayloads);
            helper.assertTrue(
                    effects.effects().stream().anyMatch(effect ->
                            ClientEffectBatch.PLAYER_POSITION
                                    .equals(effect.kind())),
                    "Position correction was not translated semantically");
            helper.assertTrue(
                    effects.effects().stream().anyMatch(effect ->
                            ClientEffectBatch.ENTITY_ANIMATION
                                    .equals(effect.kind())
                                    && playerId.equals(effect.entityUuid())),
                    "Animation did not replace the Worker entity id with UUID");
            helper.assertTrue(
                    effects.effects().stream().anyMatch(effect ->
                            ClientEffectBatch.BLOCK_UPDATE
                                    .equals(effect.kind())
                                    && effect.posX() == placed.getX()
                                    && effect.posY() == placed.getY()
                                    && effect.posZ() == placed.getZ()),
                    "Block update was not translated to stable state NBT");
            helper.assertTrue(
                    effects.effects().stream().anyMatch(effect ->
                            ClientEffectBatch.BLOCK_UPDATE
                                    .equals(effect.kind())
                                    && effect.posX() == bulkPlaced.getX()
                                    && effect.posY() == bulkPlaced.getY()
                                    && effect.posZ() == bulkPlaced.getZ()),
                    "Section block updates were not expanded semantically");
            ClientEffectBatch.ClientEffect blockEntityEffect =
                    effects.effects().stream()
                            .filter(effect ->
                                    ClientEffectBatch.BLOCK_ENTITY_UPDATE
                                            .equals(effect.kind()))
                            .findFirst()
                            .orElseThrow();
            BlockEntityEffectCodec.Decoded blockEntity =
                    BlockEntityEffectCodec.decode(
                            effectPayloads.get(
                                    blockEntityEffect.payloadIndex()));
            helper.assertTrue(
                    "minecraft:chest".equals(
                            blockEntity.typeId().toString()),
                    "Block-entity update did not use a registry identifier");
            helper.assertTrue(
                    effects.effects().size() == effectPayloads.size(),
                    "Effect payload references were not one-to-one");
        }

        helper.assertTrue(
                level.getServer().getPlayerList().getPlayer(playerId) == null,
                "Virtual player was not removed from vanilla PlayerList");
        helper.assertTrue(
                !VirtualPlayerRegistry.contains(playerId),
                "Virtual player marker leaked after session close");
        WorkerGuard.setPhase(WorkerGuard.Phase.LOADING);
        helper.succeed();
    }

    @GameTest(maxTicks = 40)
    public void virtualPlayerRestoresCanonicalCentralBaseline(
            GameTestHelper helper) throws Exception {
        ServerLevel level = helper.getLevel();
        BlockPos spawn = helper.absolutePos(new BlockPos(2, 2, 2));
        UUID playerId = UUID.randomUUID();
        EncodedPlayerState baseline;
        try (VirtualPlayerSession source = VirtualPlayerSession.open(
                level.getServer(),
                level,
                playerId,
                "DskyRestore",
                spawn.getX() + 0.5,
                spawn.getY(),
                spawn.getZ() + 0.5,
                35.0F,
                -12.0F)) {
            source.player().getInventory().setItem(
                    4, new ItemStack(Items.DIAMOND, 23));
            source.player().getInventory().setSelectedSlot(4);
            source.player().setHealth(13.0F);
            source.player().experienceLevel = 7;
            source.player().addEffect(new MobEffectInstance(
                    MobEffects.SPEED, 200, 1, false, true, true));
            baseline = source.encodeState();
        }

        PlayerStateCodec.DecodedPlayerState decoded =
                PlayerStateCodec.decode(
                        level.getServer(),
                        playerId,
                        baseline.payload(),
                        baseline.stateHash());
        PlayerStateCodec.EncodedPlayerState relocated =
                PlayerStateCodec.relocate(
                        playerId,
                        baseline.payload(),
                        baseline.stateHash(),
                        spawn.getX() + 0.25D,
                        spawn.getY() + 3.0D,
                        spawn.getZ() + 0.75D,
                        90.0F,
                        5.0F);
        PlayerStateCodec.DecodedPlayerState relocatedState =
                PlayerStateCodec.decode(
                        level.getServer(),
                        playerId,
                        relocated.payload(),
                        relocated.stateHash());
        helper.assertTrue(
                relocatedState.x() == spawn.getX() + 0.25D
                        && relocatedState.y() == spawn.getY() + 3.0D
                        && relocatedState.inventory().get(4)
                        .is(Items.DIAMOND),
                "Relocation changed inventory or failed to move transform");
        try (VirtualPlayerSession restored = VirtualPlayerSession.open(
                level.getServer(),
                level,
                playerId,
                "DskyRestore",
                spawn.getX() + 0.5,
                spawn.getY(),
                spawn.getZ() + 0.5,
                0.0F,
                0.0F)) {
            restored.restoreState(decoded);
            helper.assertTrue(
                    restored.player().getInventory().getItem(4).is(Items.DIAMOND)
                            && restored.player().getInventory()
                            .getItem(4).getCount() == 23,
                    "Canonical recovery did not restore inventory");
            helper.assertTrue(
                    restored.player().getInventory().getSelectedSlot() == 4,
                    "Canonical recovery did not restore selected slot");
            helper.assertTrue(
                    restored.player().getHealth() == 13.0F
                            && restored.player().experienceLevel == 7,
                    "Canonical recovery did not restore player vitals");
            helper.assertTrue(
                    restored.player().hasEffect(MobEffects.SPEED)
                            && restored.player().getEffect(MobEffects.SPEED)
                            .getAmplifier() == 1,
                    "Canonical recovery did not restore status effects");
            helper.assertTrue(
                    restored.menuSessionId().equals(
                            decoded.menuSessionId()),
                    "Canonical recovery changed the semantic menu session");
        }
        helper.succeed();
    }

    private static PlayerInput remapPayload(
            PlayerInput input, int payloadIndex) {
        return new PlayerInput(
                input.seq(),
                input.clientSequence(),
                input.inputHash(),
                input.type(),
                input.payloadHash(),
                input.payloadLength(),
                payloadIndex);
    }

    private static EntityInteractionPayload attack(UUID entityId) {
        return new EntityInteractionPayload(
                entityId,
                EntityInteractionPayload.Action.ATTACK,
                UseItemOnPayload.Hand.MAIN_HAND,
                0.0,
                0.0,
                0.0,
                false);
    }

    private static PlayerInput input(
            PlayerIdentity identity,
            long sequence,
            PlayerInput.PlayerInputType type,
            Object payloadValue,
            List<byte[]> payloads) {
        byte[] payload = JsonCodec.toJsonBytes(payloadValue);
        int payloadIndex = payloads.size();
        payloads.add(payload);
        return new PlayerInput(
                sequence,
                sequence,
                "0".repeat(64),
                type,
                SnapshotHash.sha256(payload),
                payload.length,
                payloadIndex).withComputedHash(identity);
    }
}
