package com.tico.mineagent.permission;

import com.tico.mineagent.server.AgentPipeline;
import com.tico.mineagent.server.ServerAgentRouter;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.level.ServerPlayer;

/** All commands remain operator-only. Listener, unrestricted edit and server policy are separate privileges. */
public final class MineAgentPermissions {
    private MineAgentPermissions() { }
    public static boolean canBuild(CommandSourceStack source) { return source.hasPermission(2); }
    public static boolean canBuild(ServerPlayer player) { return canBuild(player.createCommandSourceStack()); }
    public static boolean canWrite(CommandSourceStack source) {
        return canBuild(source) && (!(source.getEntity() instanceof ServerPlayer player)
                || !com.tico.mineagent.sandbox.SandboxSessions.get(player).isFullAccess() || canUseFullAccess(player));
    }
    public static boolean canManageHost(CommandSourceStack source) { return source.hasPermission(3); }
    public static boolean canManageHost(ServerPlayer player) { return canManageHost(player.createCommandSourceStack()); }
    public static boolean canManageServer(CommandSourceStack source) { return source.hasPermission(4); }
    public static boolean canManageServer(ServerPlayer player) { return canManageServer(player.createCommandSourceStack()); }
    public static boolean canUseFullAccess(ServerPlayer player) { return canManageHost(player); }
    public static boolean canConfigurePersonal(ServerPlayer player) {
        return canBuild(player) && ServerAgentRouter.pipeline(player) == AgentPipeline.PLAYER_CONFIGURED;
    }
    public static boolean canUseHostTools(ServerPlayer player) {
        return canManageHost(player) && (!player.level().getServer().isDedicatedServer() || ServerAgentRouter.hostToolsEnabled());
    }
    public static void requireBuild(ServerPlayer player) {
        if (!canBuild(player)) throw new IllegalStateException("MineAgent requires operator permission level 2; access has been revoked.");
        if (com.tico.mineagent.sandbox.SandboxSessions.get(player).isFullAccess() && !canUseFullAccess(player))
            throw new IllegalStateException("MineAgent full access requires operator permission level 3; choose a bounded sandbox mode.");
    }
    public static void requireHost(ServerPlayer player) {
        if (!canManageHost(player)) throw new IllegalStateException("MineAgent host administration requires operator permission level 3.");
    }
}
