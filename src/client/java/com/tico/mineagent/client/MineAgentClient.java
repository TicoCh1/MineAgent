package com.tico.mineagent.client;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;

import com.tico.mineagent.client.render.SandboxBoundaryRenderer;
import com.tico.mineagent.client.state.ClientAgentEditBoundsState;
import com.tico.mineagent.client.state.ClientAgentUiState;
import com.tico.mineagent.client.state.ClientSandboxState;
import com.tico.mineagent.client.util.ClientDeferredTasks;

public class MineAgentClient implements ClientModInitializer {
	@Override
	public void onInitializeClient() {
		ClientDeferredTasks.register();
		ClientSandboxState.registerReceiver();
		ClientAgentEditBoundsState.registerReceiver();
		ClientAgentUiState.registerReceivers();
		SandboxBoundaryRenderer.register();
		ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
			com.tico.mineagent.client.capture.ClientGpuCapture.cancelPendingSections();
			ClientDeferredTasks.reset();
			ClientSandboxState.reset();
			ClientAgentEditBoundsState.reset();
			ClientAgentUiState.reset();
		});
	}
}
