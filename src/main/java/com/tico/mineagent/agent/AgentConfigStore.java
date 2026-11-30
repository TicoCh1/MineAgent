package com.tico.mineagent.agent;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import net.minecraft.server.level.ServerPlayer;
import com.tico.mineagent.permission.MineAgentPermissions;
import com.tico.mineagent.server.ServerAgentRouter;

public final class AgentConfigStore {
	private static final Map<UUID, AgentCredentials> PLAYER_CREDENTIALS = new ConcurrentHashMap<>();

	private AgentConfigStore() {
	}

	public static void clearAll() {
		PLAYER_CREDENTIALS.clear();
	}

	public static void configure(ServerPlayer player, AgentCredentials credentials) {
		if (!MineAgentPermissions.canConfigurePersonal(player)) {
			throw new IllegalStateException("Personal API configuration requires operator level 2 and the player_configured pipeline. Ask the server administrator to change your route.");
		}
		AgentRuntime.instance().stop(player);
		PLAYER_CREDENTIALS.put(player.getUUID(), credentials);
	}

	public static void clear(ServerPlayer player) {
		clear(player.getUUID());
	}
	public static void clear(UUID playerId) { PLAYER_CREDENTIALS.remove(playerId); }

	public static Optional<AgentCredentials> configured(ServerPlayer player) {
		return Optional.ofNullable(PLAYER_CREDENTIALS.get(player.getUUID()));
	}

	public static Optional<AgentCredentials> resolve(ServerPlayer player, AgentProviderType requestedProvider) {
		MineAgentPermissions.requireBuild(player);
		return ServerAgentRouter.resolve(player, requestedProvider, PLAYER_CREDENTIALS.get(player.getUUID()));
	}
}
