package com.tico.mineagent.sandbox;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;

import com.tico.mineagent.project.MineAgentProjectStore;

public final class SandboxSessions {
	private static final Map<SessionKey, SandboxSession> SESSIONS = new ConcurrentHashMap<>();

	private SandboxSessions() {
	}

	public static void clearAll() {
		SESSIONS.clear();
	}

	public static void clear(UUID playerId) { SESSIONS.keySet().removeIf(key -> key.playerId().equals(playerId)); }

	public static SandboxSession get(ServerPlayer player) {
		SessionKey key = new SessionKey(player.getUUID(), player.level().dimension().location().toString());
		return SESSIONS.computeIfAbsent(key, ignored -> {
			SandboxSession session = new SandboxSession();
			try {
				session.setActiveProjectId(MineAgentProjectStore.readActiveProjectId(player));
				MineAgentProjectStore.ensureActiveProject(player, session);
			} catch (Exception ignoredException) {
				session.setActiveProjectId(MineAgentProjectStore.DEFAULT_PROJECT_ID);
			}
			return session;
		});
	}

	public static boolean effectiveToolEnabled(ServerPlayer player) {
		SandboxSession session = get(player);
		return !session.isFullAccess() && (session.toolEnabled() || isCreativeMode(player));
	}

	public static void sync(ServerPlayer player) {
		if (ServerPlayNetworking.canSend(player, com.tico.mineagent.network.SandboxStatePayload.ID)) {
			ServerPlayNetworking.send(player, get(player).toPayload(effectiveToolEnabled(player)));
		}
	}

	private static boolean isCreativeMode(ServerPlayer player) {
		return player.gameMode.getGameModeForPlayer() == GameType.CREATIVE;
	}

	private record SessionKey(UUID playerId, String dimension) { }
}
