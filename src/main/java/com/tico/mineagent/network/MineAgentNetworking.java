package com.tico.mineagent.network;

import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.UUID;

import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.commands.CommandBuildContext;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

import com.tico.mineagent.agent.AgentConfigStore;
import com.tico.mineagent.agent.AgentCredentials;
import com.tico.mineagent.agent.AgentLogBuffer;
import com.tico.mineagent.agent.AgentPlanStates;
import com.tico.mineagent.agent.AgentProviderType;
import com.tico.mineagent.agent.AgentRuntime;
import com.tico.mineagent.project.MineAgentProjectStore;
import com.tico.mineagent.raycast.RaycastMode;
import com.tico.mineagent.sandbox.SandboxPermissionMode;
import com.tico.mineagent.sandbox.SandboxSession;
import com.tico.mineagent.sandbox.SandboxSessions;
import com.tico.mineagent.permission.MineAgentPermissions;

public final class MineAgentNetworking {
	private static final PendingClientRequests<RaycastResultPayload> PENDING_RAYCASTS = new PendingClientRequests<>();
	private static final PendingClientRequests<GpuCaptureResultPayload> PENDING_GPU_CAPTURES = new PendingClientRequests<>();
	private static final PendingClientRequests<Boolean> PENDING_CLIENT_SYNCS = new PendingClientRequests<>();
	private static final CaptureTransferInbox CAPTURE_UPLOADS = new CaptureTransferInbox();
	private static CommandBuildContext commandBuildContext;

	private MineAgentNetworking() {
	}

	public static void registerPayloads() {
		PayloadTypeRegistry.playS2C().register(SandboxStatePayload.ID, SandboxStatePayload.CODEC);
		PayloadTypeRegistry.playS2C().register(AgentUiStatePayload.ID, AgentUiStatePayload.CODEC);
		PayloadTypeRegistry.playS2C().register(AgentUiLogPayload.ID, AgentUiLogPayload.CODEC);
		PayloadTypeRegistry.playS2C().register(AgentEditBoundsPayload.ID, AgentEditBoundsPayload.CODEC);
		PayloadTypeRegistry.playS2C().register(AgentClientSyncRequestPayload.ID, AgentClientSyncRequestPayload.CODEC);
		PayloadTypeRegistry.playS2C().register(WebUiOpenPayload.ID, WebUiOpenPayload.CODEC);
		PayloadTypeRegistry.playS2C().register(RaycastRequestPayload.ID, RaycastRequestPayload.CODEC);
		PayloadTypeRegistry.playS2C().register(GpuCaptureRequestPayload.ID, GpuCaptureRequestPayload.CODEC);
		PayloadTypeRegistry.playS2C().register(CaptureUploadReadyPayload.ID, CaptureUploadReadyPayload.CODEC);
		PayloadTypeRegistry.playC2S().register(AgentClientSyncAckPayload.ID, AgentClientSyncAckPayload.CODEC);
		PayloadTypeRegistry.playC2S().register(RaycastResultPayload.ID, RaycastResultPayload.CODEC);
		PayloadTypeRegistry.playC2S().register(GpuCaptureResultPayload.ID, GpuCaptureResultPayload.CODEC);
		PayloadTypeRegistry.playC2S().register(CaptureImageChunkPayload.ID, CaptureImageChunkPayload.CODEC);
		PayloadTypeRegistry.playC2S().register(AgentUiConfigurePayload.ID, AgentUiConfigurePayload.CODEC);
		PayloadTypeRegistry.playC2S().register(AgentUiStartPayload.ID, AgentUiStartPayload.CODEC);
		PayloadTypeRegistry.playC2S().register(AgentUiStopPayload.ID, AgentUiStopPayload.CODEC);
		PayloadTypeRegistry.playC2S().register(AgentUiContinuePayload.ID, AgentUiContinuePayload.CODEC);
		PayloadTypeRegistry.playC2S().register(AgentSandboxPermissionPayload.ID, AgentSandboxPermissionPayload.CODEC);
		PayloadTypeRegistry.playC2S().register(AgentSandboxExpansionReplyPayload.ID, AgentSandboxExpansionReplyPayload.CODEC);
	}

	public static void registerServerReceivers() {
		ServerPlayNetworking.registerGlobalReceiver(AgentUiConfigurePayload.ID, MineAgentNetworking::handleConfigure);
		ServerPlayNetworking.registerGlobalReceiver(AgentUiStartPayload.ID, MineAgentNetworking::handleStart);
		ServerPlayNetworking.registerGlobalReceiver(AgentUiStopPayload.ID, MineAgentNetworking::handleStop);
		ServerPlayNetworking.registerGlobalReceiver(AgentUiContinuePayload.ID, MineAgentNetworking::handleContinue);
		ServerPlayNetworking.registerGlobalReceiver(AgentSandboxPermissionPayload.ID, MineAgentNetworking::handleSandboxPermission);
		ServerPlayNetworking.registerGlobalReceiver(AgentSandboxExpansionReplyPayload.ID, MineAgentNetworking::handleSandboxExpansionReply);
		ServerPlayNetworking.registerGlobalReceiver(AgentClientSyncAckPayload.ID, MineAgentNetworking::handleClientSyncAck);
		ServerPlayNetworking.registerGlobalReceiver(RaycastResultPayload.ID, MineAgentNetworking::handleRaycastResult);
		ServerPlayNetworking.registerGlobalReceiver(GpuCaptureResultPayload.ID, MineAgentNetworking::handleGpuCaptureResult);
		ServerPlayNetworking.registerGlobalReceiver(CaptureImageChunkPayload.ID, MineAgentNetworking::handleCaptureImageChunk);
	}

	public static void clearPendingRequests() {
		PENDING_RAYCASTS.clear();
		PENDING_GPU_CAPTURES.clear();
		PENDING_CLIENT_SYNCS.clear();
		CAPTURE_UPLOADS.clear();
		CaptureResultSecurity.clear();
		commandBuildContext = null;
	}

	public static void cancelPendingRequests(UUID playerId) {
		PENDING_RAYCASTS.cancel(playerId);
		PENDING_GPU_CAPTURES.cancel(playerId);
		PENDING_CLIENT_SYNCS.cancel(playerId);
	}

	public static boolean supportsAgentClient(ServerPlayer player) {
		return ServerPlayNetworking.canSend(player, AgentClientSyncRequestPayload.ID)
				&& ServerPlayNetworking.canSend(player, RaycastRequestPayload.ID)
				&& ServerPlayNetworking.canSend(player, GpuCaptureRequestPayload.ID)
				&& ServerPlayNetworking.canSend(player, CaptureUploadReadyPayload.ID);
	}

	public static void setCommandBuildContext(CommandBuildContext registryAccess) {
		commandBuildContext = registryAccess;
	}

	public static void openAgentUi(ServerPlayer player) {
		if (ServerPlayNetworking.canSend(player, AgentUiStatePayload.ID)) {
			ServerPlayNetworking.send(player, snapshot(player, true));
			return;
		}

		player.sendSystemMessage(Component.literal("MineAgent UI is unavailable because this client did not register the UI channel."));
	}

	public static void openWebUi(ServerPlayer player, String url) {
		if (ServerPlayNetworking.canSend(player, WebUiOpenPayload.ID)) {
			ServerPlayNetworking.send(player, new WebUiOpenPayload(url));
		}
	}

	public static void sendAgentLog(ServerPlayer player, String level, String message) {
		sendAgentLog(player, level, message, "");
	}

	public static void sendAgentLog(ServerPlayer player, String level, String message, String detail) {
		AgentLogBuffer.add(player, level, message, detail);
		player.sendSystemMessage(Component.literal(message));
		if (ServerPlayNetworking.canSend(player, AgentUiLogPayload.ID)) {
			ServerPlayNetworking.send(player, new AgentUiLogPayload(level, message, AgentRuntime.instance().status(player), detail));
		}
	}

	public static void sendAgentState(ServerPlayer player) {
		if (ServerPlayNetworking.canSend(player, AgentUiStatePayload.ID)) {
			ServerPlayNetworking.send(player, snapshot(player, false));
		}
	}

	public static void showAgentEditBounds(ServerPlayer player, BlockPos min, BlockPos max, String label) {
		showAgentEditBounds(player, min, max, label, "edit");
	}

	public static void showAgentEditBounds(ServerPlayer player, BlockPos min, BlockPos max, String label, String style) {
		if (ServerPlayNetworking.canSend(player, AgentEditBoundsPayload.ID)) {
			ServerPlayNetworking.send(player, new AgentEditBoundsPayload(true, min, max, label, style));
		}
	}

	public static void clearAgentEditBounds(ServerPlayer player) {
		if (ServerPlayNetworking.canSend(player, AgentEditBoundsPayload.ID)) {
			ServerPlayNetworking.send(player, new AgentEditBoundsPayload(false, BlockPos.ZERO, BlockPos.ZERO, "", ""));
		}
	}

	public static CompletableFuture<Boolean> requestClientWorldSyncForAgent(ServerPlayer player, int clientTicks) {
		if (!ServerPlayNetworking.canSend(player, AgentClientSyncRequestPayload.ID)) {
			return CompletableFuture.completedFuture(false);
		}

		var pending = PENDING_CLIENT_SYNCS.register(player.getUUID(), 10, Boolean.TRUE::equals);
		ServerPlayNetworking.send(player, new AgentClientSyncRequestPayload(pending.id(), clientTicks));
		return pending.future();
	}

	public static void requestClientRaycast(ServerPlayer player, double fovDegrees, RaycastMode mode) {
		if (ServerPlayNetworking.canSend(player, RaycastRequestPayload.ID)) {
			ServerPlayNetworking.send(player, new RaycastRequestPayload(0, 0, fovDegrees, mode));
			sendAgentLog(player, "ui", "MineAgent " + mode.id() + " raycast requested at " + fovDegrees + " degree FOV.");
			return;
		}

		player.sendSystemMessage(Component.literal("MineAgent raycast is unavailable because this client did not register the raycast channel."));
	}

	public static CompletableFuture<RaycastResultPayload> requestClientRaycastForAgent(ServerPlayer player, int resolution, double fovDegrees, RaycastMode mode) {
		if (!ServerPlayNetworking.canSend(player, RaycastRequestPayload.ID)) {
			return failedFuture("MineAgent raycast is unavailable because this client did not register the raycast channel.");
		}

		int resolvedResolution = java.util.Arrays.stream(new int[] {128, 224, 256, 512, 768}).boxed()
				.min(java.util.Comparator.comparingLong(value -> Math.abs((long) resolution - value))).orElse(224);
		var pending = PENDING_RAYCASTS.register(player.getUUID(), 90, result -> validRaycast(result, resolvedResolution, mode));
		CAPTURE_UPLOADS.register("raycast", pending.id(), player.getUUID(), resolvedResolution, resolvedResolution, player.level().getServer().getServerDirectory(), player.level().dimension().location().toString());
		pending.future().whenComplete((result, failure) -> CAPTURE_UPLOADS.remove("raycast", pending.id()));
		ServerPlayNetworking.send(player, new RaycastRequestPayload(pending.id(), resolvedResolution, fovDegrees, mode));
		sendAgentLog(player, "ui", "MineAgent requested " + mode.id() + " raycast for agent at " + resolution + "x" + resolution + " / " + fovDegrees + " degree FOV.");
		return pending.future();
	}

	public static CompletableFuture<GpuCaptureResultPayload> requestClientGpuCaptureForAgent(ServerPlayer player, GpuCaptureRequestPayload request) {
		if (!ServerPlayNetworking.canSend(player, GpuCaptureRequestPayload.ID)) {
			return failedGpuFuture("MineAgent GPU capture is unavailable because this client did not register the GPU capture channel.");
		}

		int width = Math.clamp(request.width() <= 0 ? 512 : request.width(), 256, 1920);
		int height = Math.clamp(request.height() <= 0 ? 512 : request.height(), 256, 1080);
		String resultType = request.options().has("section") ? "section" : request.captureType();
		var pending = PENDING_GPU_CAPTURES.register(player.getUUID(), 120, result -> validGpuCapture(result, width, height, resultType));
		CAPTURE_UPLOADS.register("gpu", pending.id(), player.getUUID(), width, height, player.level().getServer().getServerDirectory(), player.level().dimension().location().toString());
		pending.future().whenComplete((result, failure) -> CAPTURE_UPLOADS.remove("gpu", pending.id()));
		ServerPlayNetworking.send(player, request.withRequestId(pending.id()));
		sendAgentLog(player, "ui", "MineAgent requested " + request.captureType() + " GPU capture at " + request.width() + "x" + request.height() + " / " + (GpuCaptureRequestPayload.ORTHOGRAPHIC.equals(request.captureType()) ? request.viewHeight() + " block view height." : request.fovDegrees() + " degree FOV."));
		return pending.future();
	}

	public static void requestClientGpuCapture(ServerPlayer player, GpuCaptureRequestPayload request) {
		if (ServerPlayNetworking.canSend(player, GpuCaptureRequestPayload.ID)) {
			ServerPlayNetworking.send(player, request.withRequestId(0));
			sendAgentLog(player, "ui", "MineAgent " + request.captureType() + " GPU capture requested at " + request.width() + "x" + request.height() + " / " + (GpuCaptureRequestPayload.ORTHOGRAPHIC.equals(request.captureType()) ? request.viewHeight() + " block view height." : request.fovDegrees() + " degree FOV."));
			return;
		}

		player.sendSystemMessage(Component.literal("MineAgent GPU capture is unavailable because this client did not register the GPU capture channel."));
	}

	private static void handleConfigure(AgentUiConfigurePayload payload, ServerPlayNetworking.Context context) {
		ServerPlayer player = context.player();
		if (!hasMineAgentPermission(player)) {
			sendAgentLog(player, "error", "MineAgent UI request rejected: permission level 2 is required.");
			return;
		}
		if (!MineAgentPermissions.canConfigurePersonal(player)) {
			sendAgentLog(player, "error", "Personal API configuration is unavailable in the server-managed pipeline.");
			return;
		}

		AgentProviderType provider = AgentProviderType.byId(payload.providerId().trim());
		String model = payload.model().trim();
		String apiKey = payload.apiKey().trim();
		if (provider == null) {
			sendAgentLog(player, "error", "MineAgent config rejected: provider must be openai or claude.");
			return;
		}
		if (model.isBlank() || apiKey.isBlank()) {
			sendAgentLog(player, "error", "MineAgent config rejected: model and API key are both required.");
			return;
		}

		AgentConfigStore.configure(player, new AgentCredentials(provider, model, apiKey));
		sendAgentLog(player, "ok", "MineAgent configured for this game session: " + provider.id() + " / " + model + ". API key is stored in memory only.");
		sendAgentState(player);
	}

	private static void handleStart(AgentUiStartPayload payload, ServerPlayNetworking.Context context) {
		ServerPlayer player = context.player();
		if (!hasMineAgentPermission(player)) {
			sendAgentLog(player, "error", "MineAgent UI request rejected: permission level 2 is required.");
			return;
		}

		CommandBuildContext registryAccess = commandBuildContext;
		if (registryAccess == null) {
			sendAgentLog(player, "error", "MineAgent cannot start yet because command registry context is not ready.");
			return;
		}

		AgentProviderType provider = AgentProviderType.byId(payload.providerId().trim());
		if (provider == null) {
			sendAgentLog(player, "error", "MineAgent start rejected: provider must be openai or claude.");
			return;
		}

		if (AgentRuntime.instance().isRunning(player)) {
			sendAgentLog(player, "error", "MineAgent is already running. Stop it before starting another project.");
			return;
		}

		String model = payload.model().trim();
		String apiKey = payload.apiKey().trim();
		if (!apiKey.isBlank()) {
			if (!MineAgentPermissions.canConfigurePersonal(player)) {
				sendAgentLog(player, "error", "Personal API configuration is unavailable in the server-managed pipeline.");
				return;
			}
			if (model.isBlank()) {
				sendAgentLog(player, "error", "MineAgent start rejected: model is required when a new API key is supplied.");
				return;
			}
			AgentConfigStore.configure(player, new AgentCredentials(provider, model, apiKey));
		}

		String prompt = payload.prompt().trim();
		if (prompt.isBlank()) {
			sendAgentLog(player, "error", "MineAgent start rejected: prompt must not be blank.");
			return;
		}
		String requestedProjectId = payload.projectId().trim();
		boolean continueProject = payload.continueProject();
		if (continueProject && requestedProjectId.isBlank()) {
			sendAgentLog(player, "error", "MineAgent continue rejected: choose a project id explicitly before continuing a project.");
			sendAgentState(player);
			return;
		}
		try {
			SandboxSession sandbox = SandboxSessions.get(player);
			if (!requestedProjectId.isBlank()) {
				MineAgentProjectStore.select(player, sandbox, requestedProjectId, "");
				sendAgentLog(player, "ok", "MineAgent active project set to " + sandbox.activeProjectId() + ".");
			} else {
				MineAgentProjectStore.ensureActiveProject(player, sandbox);
			}
		} catch (Exception exception) {
			sendAgentLog(player, "error", "MineAgent start rejected: project selection failed: " + exception.getMessage());
			sendAgentState(player);
			return;
		}

		AgentRuntime.StartResult result = AgentRuntime.instance().start(player, provider, prompt, registryAccess, continueProject);
		String level = result.status() == AgentRuntime.StartStatus.STARTED ? "ok" : "error";
		sendAgentLog(player, level, result.message());
		sendAgentState(player);
	}

	private static void handleStop(AgentUiStopPayload payload, ServerPlayNetworking.Context context) {
		ServerPlayer player = context.player();
		if (!MineAgentPermissions.canBuild(player)) {
			sendAgentLog(player, "error", "MineAgent UI request rejected: permission level 2 is required.");
			return;
		}

		AgentRuntime.instance().stop(player);
		sendAgentLog(player, "warn", "MineAgent agent stop requested.");
		sendAgentState(player);
	}

	private static void handleContinue(AgentUiContinuePayload payload, ServerPlayNetworking.Context context) {
		ServerPlayer player = context.player();
		if (!hasMineAgentPermission(player)) {
			sendAgentLog(player, "error", "MineAgent UI request rejected: permission level 2 is required.");
			return;
		}

		if (AgentRuntime.instance().approveContinuation(player)) {
			sendAgentLog(player, "ok", "MineAgent continuation approved for the next 64 tool-loop steps.");
		} else {
			sendAgentLog(player, "warn", "MineAgent has no pending continuation request.");
		}
		sendAgentState(player);
	}

	private static void handleSandboxPermission(AgentSandboxPermissionPayload payload, ServerPlayNetworking.Context context) {
		ServerPlayer player = context.player();
		if (!MineAgentPermissions.canBuild(player)) {
			sendAgentLog(player, "error", "MineAgent UI request rejected: permission level 2 is required.");
			return;
		}

		SandboxPermissionMode mode = SandboxPermissionMode.byId(payload.mode());
		if (mode == null) {
			sendAgentLog(player, "error", "Unknown sandbox permission mode: " + payload.mode());
			return;
		}
		if (mode == SandboxPermissionMode.FULL && !MineAgentPermissions.canUseFullAccess(player)) {
			sendAgentLog(player, "error", "Full world access requires permission level 3.");
			return;
		}

		SandboxSession sandbox = SandboxSessions.get(player);
		AgentRuntime.instance().stop(player);
		cancelPendingRequests(player.getUUID());
		sandbox.setPermissionMode(mode);
		SandboxSessions.sync(player);
		sendAgentLog(player, "ok", "Sandbox permission mode set to " + mode.label() + ".");
		sendAgentState(player);
	}

	private static void handleSandboxExpansionReply(AgentSandboxExpansionReplyPayload payload, ServerPlayNetworking.Context context) {
		ServerPlayer player = context.player();
		if (!hasMineAgentPermission(player)) {
			sendAgentLog(player, "error", "MineAgent UI request rejected: permission level 2 is required.");
			return;
		}

		if (!AgentRuntime.instance().resolveSandboxExpansion(player, payload.approve())) {
			sendAgentLog(player, "warn", "MineAgent has no pending sandbox expansion request.");
			sendAgentState(player);
		}
	}

	private static void handleClientSyncAck(AgentClientSyncAckPayload payload, ServerPlayNetworking.Context context) {
		PENDING_CLIENT_SYNCS.complete(payload.requestId(), context.player().getUUID(), true);
	}

	private static void handleRaycastResult(RaycastResultPayload payload, ServerPlayNetworking.Context context) {
		UUID owner = context.player().getUUID();
		if (!PENDING_RAYCASTS.owns(payload.requestId(), owner)) return;
		if (!validCaptureDimension("raycast", payload.requestId(), context.player())) return;
		if (!payload.ok()) { PENDING_RAYCASTS.complete(payload.requestId(), owner, payload); return; }
		CAPTURE_UPLOADS.finish("raycast", payload.requestId(), owner, 4, "{}").whenComplete((paths, failure) -> {
			if (failure != null) PENDING_RAYCASTS.fail(payload.requestId(), owner, failure);
			else PENDING_RAYCASTS.complete(payload.requestId(), owner, new RaycastResultPayload(payload.requestId(), payload.ok(), payload.mode(), payload.resolution(), payload.fovDegrees(), payload.durationMillis(), payload.hitPixels(), payload.airPixels(), payload.outOfSandboxPixels(), payload.cameraX(), payload.cameraY(), payload.cameraZ(), payload.message(), String.join("\n", paths)));
		});
	}

	private static void handleGpuCaptureResult(GpuCaptureResultPayload payload, ServerPlayNetworking.Context context) {
		UUID owner = context.player().getUUID();
		if (!PENDING_GPU_CAPTURES.owns(payload.requestId(), owner)) return;
		if (!validCaptureDimension("gpu", payload.requestId(), context.player())) return;
		if (!payload.ok()) { PENDING_GPU_CAPTURES.complete(payload.requestId(), owner, payload); return; }
		CAPTURE_UPLOADS.finish("gpu", payload.requestId(), owner, payload.imageCount(), payload.metadataJson()).whenComplete((paths, failure) -> {
			if (failure != null) PENDING_GPU_CAPTURES.fail(payload.requestId(), owner, failure);
			else PENDING_GPU_CAPTURES.complete(payload.requestId(), owner, new GpuCaptureResultPayload(payload.requestId(), payload.ok(), payload.captureType(), payload.width(), payload.height(), payload.fovDegrees(), payload.durationMillis(), payload.imageCount(), payload.labels(), payload.message(), String.join("\n", paths), payload.metadataJson()));
		});
	}

	private static void handleCaptureImageChunk(CaptureImageChunkPayload payload, ServerPlayNetworking.Context context) {
		UUID owner = context.player().getUUID();
		boolean own = "raycast".equals(payload.kind()) ? PENDING_RAYCASTS.owns(payload.requestId(), owner) : PENDING_GPU_CAPTURES.owns(payload.requestId(), owner);
		if (!own) return;
		if (!validCaptureDimension(payload.kind(), payload.requestId(), context.player())) return;
		try { CAPTURE_UPLOADS.accept(payload, owner); }
		catch (RuntimeException failure) {
			if ("raycast".equals(payload.kind())) PENDING_RAYCASTS.fail(payload.requestId(), owner, failure);
			else PENDING_GPU_CAPTURES.fail(payload.requestId(), owner, failure);
		}
	}

	private static boolean validCaptureDimension(String kind, int id, ServerPlayer player) {
		UUID owner = player.getUUID();
		if (CAPTURE_UPLOADS.matchesDimension(kind, id, owner, player.level().dimension().location().toString())) return true;
		IllegalStateException failure = new IllegalStateException("Capture owner changed dimension before the result arrived.");
		if ("raycast".equals(kind)) PENDING_RAYCASTS.fail(id, owner, failure);
		else PENDING_GPU_CAPTURES.fail(id, owner, failure);
		return false;
	}

	private static boolean validRaycast(RaycastResultPayload result, int resolution, RaycastMode mode) {
		long pixels = (long) resolution * resolution;
		return !result.ok() || (result.resolution() == resolution && result.mode().equals(mode.id()) && result.durationMillis() >= 0
				&& Double.isFinite(result.fovDegrees()) && result.fovDegrees() >= 1 && result.fovDegrees() <= 170
				&& Double.isFinite(result.cameraX()) && Double.isFinite(result.cameraY()) && Double.isFinite(result.cameraZ())
				&& result.hitPixels() >= 0 && result.airPixels() >= 0 && result.outOfSandboxPixels() >= 0
				&& (long) result.hitPixels() + result.airPixels() + result.outOfSandboxPixels() <= pixels);
	}
	private static boolean validGpuCapture(GpuCaptureResultPayload result, int width, int height, String type) {
		return !result.ok() || (result.width() == width && result.height() == height && result.captureType().equals(type)
				&& result.imageCount() >= 1 && result.imageCount() <= CaptureImageChunkPayload.MAX_IMAGES && result.durationMillis() >= 0
				&& Double.isFinite(result.fovDegrees()) && result.fovDegrees() >= 30 && result.fovDegrees() <= 90);
	}

	private static boolean hasMineAgentPermission(ServerPlayer player) {
		try { MineAgentPermissions.requireBuild(player); return true; }
		catch (IllegalStateException rejected) { return false; }
	}

	private static AgentUiStatePayload snapshot(ServerPlayer player, boolean openScreen) {
		var route = com.tico.mineagent.server.ServerAgentRouter.routeState(player);
		String providerId = route.provider().isBlank() ? "openai" : route.provider();
		String model = route.model();
		SandboxSession sandbox = SandboxSessions.get(player);
		return new AgentUiStatePayload(
				openScreen,
				route.configured(),
				providerId,
				model,
				AgentRuntime.instance().status(player) + "; " + com.tico.mineagent.server.ServerAgentRouter.summary(player),
				AgentRuntime.instance().isAwaitingApproval(player),
				AgentRuntime.instance().completedSteps(player),
				sandbox.activeProjectId(),
				sandbox.permissionMode().id(),
				AgentRuntime.instance().isAwaitingSandboxExpansion(player),
				AgentRuntime.instance().sandboxExpansionSummary(player),
				AgentPlanStates.snapshot(player).toJsonString());
	}

	private static CompletableFuture<RaycastResultPayload> failedFuture(String message) {
		CompletableFuture<RaycastResultPayload> future = new CompletableFuture<>();
		future.completeExceptionally(new IllegalStateException(message));
		return future;
	}

	private static CompletableFuture<GpuCaptureResultPayload> failedGpuFuture(String message) {
		CompletableFuture<GpuCaptureResultPayload> future = new CompletableFuture<>();
		future.completeExceptionally(new IllegalStateException(message));
		return future;
	}
}
