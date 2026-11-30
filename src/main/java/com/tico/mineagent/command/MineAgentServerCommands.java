package com.tico.mineagent.command;

import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.tico.mineagent.agent.AgentConfigStore;
import com.tico.mineagent.agent.AgentProviderType;
import com.tico.mineagent.agent.AgentRuntime;
import com.tico.mineagent.permission.MineAgentPermissions;
import com.tico.mineagent.server.AgentPipeline;
import com.tico.mineagent.server.AgentRoutingPolicy;
import com.tico.mineagent.server.ServerAgentRouter;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

import java.util.UUID;

/** Administrator controls are usable from the server console and require operator level 4. */
public final class MineAgentServerCommands {
    private MineAgentServerCommands() { }
    public static LiteralArgumentBuilder<CommandSourceStack> server() {
        return Commands.literal("server").requires(MineAgentPermissions::canManageServer)
                .executes(MineAgentServerCommands::status)
                .then(Commands.literal("status").executes(MineAgentServerCommands::status))
                .then(Commands.literal("route").then(Commands.argument("player_uuid", StringArgumentType.word())
                        .then(Commands.argument("profile", StringArgumentType.word()).executes(context -> route(context, AgentPipeline.SERVER_MANAGED)))))
                .then(Commands.literal("personal").then(Commands.argument("player_uuid", StringArgumentType.word())
                        .executes(context -> route(context, AgentPipeline.PLAYER_CONFIGURED))))
                .then(Commands.literal("reset").then(Commands.argument("player_uuid", StringArgumentType.word()).executes(context -> mutate(context, () -> {
                    UUID id = playerId(context); ServerAgentRouter.clearRoute(id); stopPlayer(context, id);
                }))))
                .then(Commands.literal("default")
                        .then(Commands.literal("player_configured").executes(context -> mutate(context, () -> {
                            ServerAgentRouter.setDefault(AgentPipeline.PLAYER_CONFIGURED, ""); stopAll();
                        })))
                        .then(Commands.literal("server_managed").then(Commands.argument("profile", StringArgumentType.word()).executes(context -> mutate(context, () -> {
                            ServerAgentRouter.setDefault(AgentPipeline.SERVER_MANAGED, string(context, "profile")); stopAll();
                        })))))
                .then(Commands.literal("profile").then(Commands.argument("profile", StringArgumentType.word())
                        .then(Commands.argument("provider", StringArgumentType.word())
                                .suggests((context, builder) -> SharedSuggestionProvider.suggest(new String[]{"openai", "claude"}, builder))
                                .then(Commands.argument("model", StringArgumentType.word())
                                        .then(Commands.argument("key_environment", StringArgumentType.word()).executes(context -> mutate(context, () -> {
                                            ServerAgentRouter.putProfile(new AgentRoutingPolicy.Profile(string(context, "profile"), AgentProviderType.byId(string(context, "provider")),
                                                    string(context, "model"), string(context, "key_environment"), "")); stopAll();
                                        })))))))
                .then(Commands.literal("limits").then(Commands.argument("total", IntegerArgumentType.integer(1, 8))
                        .then(Commands.argument("per_profile", IntegerArgumentType.integer(1, 8)).executes(context -> mutate(context, () -> {
                            ServerAgentRouter.setLimits(IntegerArgumentType.getInteger(context, "total"), IntegerArgumentType.getInteger(context, "per_profile")); stopAll();
                        })))))
                .then(Commands.literal("host_tools").then(Commands.argument("enabled", BoolArgumentType.bool()).executes(context -> mutate(context, () -> {
                    ServerAgentRouter.setHostToolsEnabled(BoolArgumentType.getBool(context, "enabled")); stopAll();
                }))))
                .then(Commands.literal("reload").executes(context -> mutate(context, () -> {
                    stopAll(); ServerAgentRouter.initialize(context.getSource().getServer());
                })));
    }
    private static int status(CommandContext<CommandSourceStack> context) {
        context.getSource().sendSuccess(() -> Component.literal("MineAgent server routing: " + ServerAgentRouter.serverSummary()), false);
        return 1;
    }
    private static int route(CommandContext<CommandSourceStack> context, AgentPipeline pipeline) {
        return mutate(context, () -> {
            UUID id = playerId(context);
            ServerAgentRouter.setRoute(id, pipeline, pipeline == AgentPipeline.SERVER_MANAGED ? string(context, "profile") : "");
            stopPlayer(context, id);
        });
    }
    private static void stopPlayer(CommandContext<CommandSourceStack> context, UUID id) {
        AgentConfigStore.clear(id);
        ServerPlayer player = context.getSource().getServer().getPlayerList().getPlayer(id);
        if (player != null) {
            AgentRuntime.instance().stop(player);
            com.tico.mineagent.network.MineAgentNetworking.sendAgentState(player);
        }
    }
    private static void stopAll() { AgentRuntime.instance().stopAll(); AgentConfigStore.clearAll(); }
    private static UUID playerId(CommandContext<CommandSourceStack> context) { return UUID.fromString(string(context, "player_uuid")); }
    private static String string(CommandContext<CommandSourceStack> context, String name) { return StringArgumentType.getString(context, name); }
    private static int mutate(CommandContext<CommandSourceStack> context, Change change) {
        if (!MineAgentPermissions.canManageServer(context.getSource())) return 0;
        try {
            change.apply();
            context.getSource().sendSuccess(() -> Component.literal("MineAgent routing policy updated. Changed routes cancel existing runs. " + ServerAgentRouter.serverSummary()), false);
            return 1;
        } catch (Exception exception) {
            context.getSource().sendFailure(Component.literal("MineAgent routing update failed: " + exception.getMessage()));
            return 0;
        }
    }
    @FunctionalInterface private interface Change { void apply() throws Exception; }
}
