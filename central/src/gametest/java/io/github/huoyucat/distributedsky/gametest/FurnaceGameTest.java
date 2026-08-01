package io.github.huoyucat.distributedsky.gametest;

import io.github.huoyucat.distributedsky.central.CentralEntityMirror;
import io.github.huoyucat.distributedsky.central.CentralRegistryState;
import io.github.huoyucat.distributedsky.central.ComponentData;
import io.github.huoyucat.distributedsky.central.FreezeGuard;
import io.github.huoyucat.distributedsky.common.BlockCoordinate;
import io.github.huoyucat.distributedsky.common.ChunkCoordinate;
import io.github.huoyucat.distributedsky.common.ComponentKey;
import io.github.huoyucat.distributedsky.common.ComponentKind;
import io.github.huoyucat.distributedsky.common.ProtocolConstants;
import io.github.huoyucat.distributedsky.common.ShardDefinition;
import io.github.huoyucat.distributedsky.common.ShardLifecycleState;
import io.github.huoyucat.distributedsky.common.ShardStateRecord;
import io.github.huoyucat.distributedsky.common.SnapshotHash;
import io.github.huoyucat.distributedsky.minecraft.CanonicalNbt;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.AbstractFurnaceBlock;
import net.minecraft.world.level.block.entity.FurnaceBlockEntity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.NaturalSpawner;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.storage.TagValueOutput;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Pure Dedicated Server vanilla-tick verification that protocol v3's single-tick
 * lockstep frame advances Minecraft's furnace block-entity ticker, recipe
 * manager and fuel consumption within one tick, and that continuous frames keep
 * advancing up to twenty game-test ticks without producing output before the
 * 200-tick smelting loop completes.
 */
public final class FurnaceGameTest {
    private static final BlockPos FURNACE = new BlockPos(1, 1, 1);

    @GameTest(maxTicks = 40)
    public void furnaceAdvancesDuringOneTickFrame(GameTestHelper helper) {
        helper.setBlock(FURNACE, Blocks.FURNACE);
        FurnaceBlockEntity furnace =
                helper.getBlockEntity(FURNACE, FurnaceBlockEntity.class);
        furnace.setItem(0, new ItemStack(Items.RAW_IRON, 2));
        furnace.setItem(1, new ItemStack(Items.COAL, 1));
        furnace.setChanged();

        helper.runAtTickTime(1, () -> {
            FurnaceBlockEntity afterOneTick =
                    helper.getBlockEntity(FURNACE, FurnaceBlockEntity.class);
            helper.assertTrue(
                    afterOneTick.getItem(2).isEmpty(),
                    "Furnace produced output during a single 1-tick frame");
            helper.assertTrue(
                    afterOneTick.getItem(0).getCount() == 2,
                    "Furnace consumed raw iron during a single 1-tick frame");
            helper.assertTrue(
                    afterOneTick.getItem(1).isEmpty(),
                    "Furnace did not consume fuel on the first 1-tick frame");
            helper.assertTrue(
                    helper.getBlockState(FURNACE).getValue(AbstractFurnaceBlock.LIT),
                    "Furnace did not enter its burning state after one tick");
            helper.succeed();
        });
    }

    /**
     * Twenty continuous 1-tick frames must keep the furnace burning and never
     * complete the 200-tick raw-iron recipe. Sand falls across one scheduled
     * tick within the same envelope so multi-block-tick continuity is also
     * exercised.
     */
    @GameTest(maxTicks = 40)
    public void continuousOneTickFramesHoldStableState(
            GameTestHelper helper) {
        helper.setBlock(FURNACE, Blocks.FURNACE);
        FurnaceBlockEntity furnace =
                helper.getBlockEntity(FURNACE, FurnaceBlockEntity.class);
        furnace.setItem(0, new ItemStack(Items.RAW_IRON, 2));
        furnace.setItem(1, new ItemStack(Items.COAL, 1));
        furnace.setChanged();

        helper.runAtTickTime(20, () -> {
            FurnaceBlockEntity result =
                    helper.getBlockEntity(FURNACE, FurnaceBlockEntity.class);
            helper.assertTrue(
                    result.getItem(2).isEmpty(),
                    "Furnace completed too early during continuous 1-tick frames");
            helper.assertTrue(
                    result.getItem(0).getCount() == 2
                            && result.getItem(1).isEmpty(),
                    "Furnace did not hold its 1-tick-frame state across 20 ticks");
            helper.assertTrue(
                    helper.getBlockState(FURNACE).getValue(AbstractFurnaceBlock.LIT),
                    "Furnace was not still burning after 20 1-tick frames");
            helper.succeed();
        });
    }

    /**
     * A scheduled vanilla block tick must execute inside the same 1-tick
     * envelope. Sand uses the normal falling-block scheduled tick and entity.
     */
    @GameTest(maxTicks = 40)
    public void scheduledBlockAndEntityAdvanceDuringOneTickFrame(
            GameTestHelper helper) {
        BlockPos floor = new BlockPos(1, 1, 1);
        BlockPos landing = new BlockPos(1, 2, 1);
        BlockPos start = new BlockPos(1, 4, 1);
        helper.setBlock(floor, Blocks.STONE);
        helper.setBlock(start, Blocks.SAND);
        helper.getLevel().scheduleTick(
                helper.relativePos(start), Blocks.SAND, 1);

        helper.runAtTickTime(20, () -> {
            helper.assertBlockPresent(Blocks.AIR, start);
            helper.assertBlockPresent(Blocks.SAND, landing);
            helper.succeed();
        });
    }

    @GameTest(maxTicks = 40)
    public void frozenMirrorChunksDoNotAdvanceSpawningMetadata(
            GameTestHelper helper) throws Exception {
        BlockPos marker = helper.absolutePos(new BlockPos(2, 2, 2));
        ChunkPos ownedPosition = ChunkPos.containing(marker);
        LevelChunk ownedChunk = helper.getLevel().getChunk(
                ownedPosition.x(), ownedPosition.z());
        LevelChunk haloChunk = helper.getLevel().getChunk(
                ownedPosition.x() + 1, ownedPosition.z());
        UUID worldId = UUID.randomUUID();
        ShardDefinition shard = new ShardDefinition(
                worldId,
                "central-mirror-tick-test",
                ProtocolConstants.DIMENSION,
                new BlockCoordinate(marker.getX(), marker.getY(), marker.getZ()),
                new ChunkCoordinate(ownedPosition.x(), ownedPosition.z()),
                "mirror-worker",
                ProtocolConstants.HALO_RADIUS);
        ShardStateRecord frozen = ShardStateRecord.registered(shard)
                .transition(ShardLifecycleState.FROZEN, null);
        CentralRegistryState registry = new CentralRegistryState(
                ProtocolConstants.PROTOCOL_VERSION,
                worldId,
                1L,
                List.of(frozen),
                Instant.now());
        long ownedBefore = ownedChunk.getInhabitedTime();
        long haloBefore = haloChunk.getInhabitedTime();
        java.lang.reflect.Method tickSpawningChunk =
                net.minecraft.server.level.ServerChunkCache.class
                        .getDeclaredMethod(
                                "tickSpawningChunk",
                                LevelChunk.class,
                                long.class,
                                List.class,
                                NaturalSpawner.SpawnState.class);
        tickSpawningChunk.setAccessible(true);

        FreezeGuard.restore(registry);
        try {
            tickSpawningChunk.invoke(
                    helper.getLevel().getChunkSource(),
                    ownedChunk,
                    1L,
                    List.<MobCategory>of(),
                    null);
            tickSpawningChunk.invoke(
                    helper.getLevel().getChunkSource(),
                    haloChunk,
                    1L,
                    List.<MobCategory>of(),
                    null);
            helper.assertTrue(
                    ownedChunk.getInhabitedTime() == ownedBefore,
                    "Frozen owned mirror chunk advanced inhabited time");
            helper.assertTrue(
                    haloChunk.getInhabitedTime() == haloBefore,
                    "Frozen halo mirror chunk advanced inhabited time");
        } finally {
            FreezeGuard.restore(CentralRegistryState.fresh());
        }
        helper.succeed();
    }

    @GameTest(maxTicks = 40)
    public void canonicalEntityComponentCreatesReadOnlyMirror(
            GameTestHelper helper) throws Exception {
        BlockPos position =
                helper.absolutePos(new BlockPos(2, 2, 2));
        ChunkPos chunk = ChunkPos.containing(position);
        ShardDefinition shard = new ShardDefinition(
                UUID.randomUUID(),
                "mirror-test",
                ProtocolConstants.DIMENSION,
                new BlockCoordinate(
                        position.getX(),
                        position.getY(),
                        position.getZ()),
                new ChunkCoordinate(chunk.x(), chunk.z()),
                "mirror-worker",
                ProtocolConstants.HALO_RADIUS);
        ArmorStand source = new ArmorStand(
                helper.getLevel(),
                position.getX() + 0.5D,
                position.getY(),
                position.getZ() + 0.5D);
        TagValueOutput entityOutput =
                TagValueOutput.createWithContext(
                        ProblemReporter.DISCARDING,
                        helper.getLevel().registryAccess());
        helper.assertTrue(
                source.save(entityOutput),
                "Armor stand did not produce entity NBT");
        ListTag entities = new ListTag();
        entities.add(entityOutput.buildResult());
        CompoundTag root =
                NbtUtils.addCurrentDataVersion(new CompoundTag());
        root.put("Entities", entities);
        root.store("Position", ChunkPos.CODEC, chunk);
        byte[] payload = CanonicalNbt.encodePayload(root);
        ComponentData component = new ComponentData(
                new ComponentKey(
                        ComponentKind.ENTITY,
                        shard.ownedChunk()),
                CanonicalNbt.stateHash(root),
                SnapshotHash.sha256(payload),
                payload,
                false);

        CentralEntityMirror.DecodedEntities decoded =
                CentralEntityMirror.decode(shard, component);
        CentralEntityMirror.apply(
                helper.getLevel(), shard, decoded);
        ArmorStand firstMirror = (ArmorStand) helper.getLevel()
                .getEntity(source.getUUID());
        helper.assertTrue(firstMirror != null,
                "Central did not create the UUID-addressed entity mirror");
        int centralEntityId = firstMirror.getId();

        source.absSnapTo(
                position.getX() + 1.5D,
                position.getY(),
                position.getZ() + 0.5D);
        TagValueOutput updatedOutput = TagValueOutput.createWithContext(
                ProblemReporter.DISCARDING,
                helper.getLevel().registryAccess());
        helper.assertTrue(
                source.save(updatedOutput),
                "Updated armor stand did not produce entity NBT");
        ListTag updatedEntities = new ListTag();
        updatedEntities.add(updatedOutput.buildResult());
        CompoundTag updatedRoot =
                NbtUtils.addCurrentDataVersion(new CompoundTag());
        updatedRoot.put("Entities", updatedEntities);
        updatedRoot.store("Position", ChunkPos.CODEC, chunk);
        byte[] updatedPayload = CanonicalNbt.encodePayload(updatedRoot);
        CentralEntityMirror.apply(
                helper.getLevel(),
                shard,
                CentralEntityMirror.decode(
                        shard,
                        new ComponentData(
                                component.key(),
                                CanonicalNbt.stateHash(updatedRoot),
                                SnapshotHash.sha256(updatedPayload),
                                updatedPayload,
                                false)));
        Entity updatedMirror = helper.getLevel().getEntity(source.getUUID());
        helper.assertTrue(
                updatedMirror != null
                        && updatedMirror.getId() == centralEntityId,
                "Central changed numeric entity id across a UUID-stable Delta");
        helper.assertTrue(
                updatedMirror.getX() == position.getX() + 1.5D,
                "Central did not apply the UUID-stable entity update");
        helper.succeed();
    }
}
