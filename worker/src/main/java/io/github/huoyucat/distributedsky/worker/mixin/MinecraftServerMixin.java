package io.github.huoyucat.distributedsky.worker.mixin;

import io.github.huoyucat.distributedsky.worker.WorkerBootstrap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.Registry;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.storage.LevelData;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Map;
import java.util.Set;

/**
 * Worker worlds must never construct Nether or End levels. The load focus and
 * temporary respawn are moved to the Region center before initial chunk loading
 * so the Central world's deliberately distant spawn does not load new terrain.
 */
@Mixin(MinecraftServer.class)
public abstract class MinecraftServerMixin {
    @Redirect(
            method = "createLevels",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/core/Registry;entrySet()Ljava/util/Set;"
            )
    )
    private Set<Map.Entry<ResourceKey<LevelStem>, LevelStem>>
            distributedSky$onlyOverworld(Registry<LevelStem> dimensions) {
        LevelStem overworld = dimensions.getValueOrThrow(LevelStem.OVERWORLD);
        return Set.of(Map.entry(LevelStem.OVERWORLD, overworld));
    }

    @Inject(method = "selectLevelLoadFocusPos", at = @At("HEAD"), cancellable = true)
    private void distributedSky$selectWorkerFocus(
            CallbackInfoReturnable<GlobalPos> callback) {
        if (WorkerBootstrap.context() != null
                && WorkerBootstrap.context().hasAssignment()) {
            callback.setReturnValue(GlobalPos.of(Level.OVERWORLD, focus()));
        }
    }

    @Inject(method = "createLevels", at = @At("TAIL"))
    private void distributedSky$setTemporaryRespawn(CallbackInfo callback) {
        if (WorkerBootstrap.context() != null
                && WorkerBootstrap.context().hasAssignment()) {
            MinecraftServer server = (MinecraftServer) (Object) this;
            server.overworld().setRespawnData(LevelData.RespawnData.of(
                    Level.OVERWORLD, focus(), 0.0F, 0.0F));
        }
    }

    private static BlockPos focus() {
        var shard = WorkerBootstrap.context().snapshot().shard();
        return new BlockPos(
                shard.ownedChunk().x() * 16 + 8,
                shard.markerPos().y() + 1,
                shard.ownedChunk().z() * 16 + 8);
    }
}
