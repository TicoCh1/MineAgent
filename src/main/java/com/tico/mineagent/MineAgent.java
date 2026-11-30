package com.tico.mineagent;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.tico.mineagent.command.MineAgentCommands;
import com.tico.mineagent.agent.AgentConfigStore;
import com.tico.mineagent.agent.AgentHostModes;
import com.tico.mineagent.agent.AgentLogBuffer;
import com.tico.mineagent.agent.AgentPlanStates;
import com.tico.mineagent.agent.AgentRuntime;
import com.tico.mineagent.sandbox.SandboxSessions;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import com.tico.mineagent.mcp.MineAgentMcpServer;
import com.tico.mineagent.network.MineAgentNetworking;
import com.tico.mineagent.tool.SandboxToolEvents;
import com.tico.mineagent.web.MineAgentWebHost;
import com.tico.mineagent.scheduler.ServerEditScheduler;
import com.tico.mineagent.server.ServerAgentRouter;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;

public class MineAgent implements ModInitializer {
	public static final String MOD_ID = "mineagent";

	public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

	@Override
	public void onInitialize() {
		MineAgentNetworking.registerPayloads();
		MineAgentNetworking.registerServerReceivers();
		MineAgentCommands.register();
		SandboxToolEvents.register();
		ServerLifecycleEvents.SERVER_STARTING.register(ServerAgentRouter::initialize);
		ServerTickEvents.END_SERVER_TICK.register(AgentRuntime.instance()::tickServer);
		ServerEditScheduler.register();
		ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
			AgentRuntime.instance().stop(handler.player);
			ServerEditScheduler.cancelOwner(server, handler.player.getUUID());
			MineAgentNetworking.cancelPendingRequests(handler.player.getUUID());
			MineAgentWebHost.instance().disconnect(handler.player.getUUID());
			MineAgentMcpServer.instance().disconnect(handler.player.getUUID());
			AgentConfigStore.clear(handler.player);
			AgentHostModes.clear(handler.player);
			AgentLogBuffer.clear(handler.player);
			AgentPlanStates.clear(handler.player);
			SandboxSessions.clear(handler.player.getUUID());
		});
		ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
			AgentRuntime.instance().stopAll();
			ServerEditScheduler.stop(server);
			MineAgentWebHost.instance().stop();
			MineAgentMcpServer.instance().stop();
		});
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
			SandboxSessions.clearAll();
			AgentConfigStore.clearAll();
			AgentHostModes.clearAll();
			AgentLogBuffer.clearAll();
			AgentPlanStates.clearAll();
			ServerAgentRouter.clearAll();
			MineAgentNetworking.clearPendingRequests();
		});

		LOGGER.info("MineAgent initialized.");
	}
}
