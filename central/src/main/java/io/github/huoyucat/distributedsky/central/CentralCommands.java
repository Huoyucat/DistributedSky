package io.github.huoyucat.distributedsky.central;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import net.minecraft.core.BlockPos;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;

public final class CentralCommands {
    private CentralCommands() {
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("island")
                .then(Commands.literal("visit")
                        .then(Commands.argument(
                                        "shardId",
                                        StringArgumentType.word())
                                .executes(context -> controller().visitShard(
                                        context.getSource(),
                                        StringArgumentType.getString(
                                                context,
                                                "shardId"))))));
        dispatcher.register(Commands.literal("dsky")
                .requires(Commands.hasPermission(Commands.LEVEL_OWNERS))
                .then(Commands.literal("status")
                        .executes(context -> controller().status(context.getSource(), null))
                        .then(Commands.argument("shardId", StringArgumentType.word())
                                .executes(context -> controller().status(
                                        context.getSource(),
                                        StringArgumentType.getString(context, "shardId")))))
                .then(Commands.literal("shard")
                        .then(Commands.literal("register")
                                .then(Commands.argument("shardId", StringArgumentType.word())
                                        .then(Commands.argument(
                                                        "workerId",
                                                        StringArgumentType.word())
                                                .executes(context -> controller().register(
                                                        context.getSource(),
                                                        StringArgumentType.getString(
                                                                context, "shardId"),
                                                        StringArgumentType.getString(
                                                                context, "workerId"))))))
                        .then(Commands.literal("registerAt")
                                .then(Commands.argument("shardId", StringArgumentType.word())
                                        .then(Commands.argument("workerId", StringArgumentType.word())
                                                .then(Commands.argument("x", IntegerArgumentType.integer())
                                                        .then(Commands.argument("y", IntegerArgumentType.integer())
                                                                .then(Commands.argument("z", IntegerArgumentType.integer())
                                                                        .executes(context -> controller().registerAt(
                                                                                context.getSource(),
                                                                                StringArgumentType.getString(context, "shardId"),
                                                                                StringArgumentType.getString(context, "workerId"),
                                                                                new BlockPos(
                                                                                        IntegerArgumentType.getInteger(context, "x"),
                                                                                        IntegerArgumentType.getInteger(context, "y"),
                                                                                        IntegerArgumentType.getInteger(context, "z"))))))))))
                        .then(oneShard("start", CentralController::startShard))
                        .then(oneShard("resume", CentralController::startShard))
                        .then(oneShard("pause", CentralController::pauseShard))
                        .then(oneShard("snapshot", CentralController::snapshotShard))
                        .then(Commands.literal("recover")
                                .then(Commands.argument(
                                                "shardId",
                                                StringArgumentType.word())
                                        .then(Commands.literal("confirm")
                                                .executes(context -> controller().recoverShard(
                                                        context.getSource(),
                                                        StringArgumentType.getString(
                                                                context,
                                                                "shardId"))))))
                        .then(Commands.literal("remove")
                                .then(Commands.argument("shardId", StringArgumentType.word())
                                        .then(Commands.literal("confirm")
                                                .executes(context -> controller().removeShard(
                                                        context.getSource(),
                                                        StringArgumentType.getString(
                                                                context, "shardId"))))))));
    }

    private static com.mojang.brigadier.builder.LiteralArgumentBuilder<CommandSourceStack>
            oneShard(String name, ShardCommand command) {
        return Commands.literal(name)
                .then(Commands.argument("shardId", StringArgumentType.word())
                        .executes(context -> command.run(
                                controller(),
                                context.getSource(),
                                StringArgumentType.getString(context, "shardId"))));
    }

    private static CentralController controller() {
        CentralController current = DistributedSkyCentral.controller();
        if (current == null) {
            throw new IllegalStateException("DistributedSky Central is not ready");
        }
        return current;
    }

    @FunctionalInterface
    private interface ShardCommand {
        int run(CentralController controller, CommandSourceStack source, String shardId);
    }
}
