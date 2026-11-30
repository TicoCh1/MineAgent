package com.tico.mineagent.agent;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.tico.mineagent.agent.python.PythonTools;
import com.tico.mineagent.agent.python.PythonProcess;
import net.minecraft.commands.CommandBuildContext;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerLevel;

import com.tico.mineagent.MineAgent;
import com.tico.mineagent.util.ServerTasks;
import com.tico.mineagent.geometry.EditRegionLimiter;
import com.tico.mineagent.network.GpuCaptureRequestPayload;
import com.tico.mineagent.network.GpuCaptureResultPayload;
import com.tico.mineagent.network.MineAgentNetworking;
import com.tico.mineagent.network.RaycastResultPayload;
import com.tico.mineagent.mcp.MineAgentMcpRegistry;
import com.tico.mineagent.mcp.MineAgentMcpResource;
import com.tico.mineagent.raycast.RaycastMode;
import com.tico.mineagent.sandbox.SandboxExpansionGuards;
import com.tico.mineagent.sandbox.SandboxExpansionRequiredException;
import com.tico.mineagent.sandbox.SandboxPermissionMode;
import com.tico.mineagent.sandbox.SandboxSession;
import com.tico.mineagent.sandbox.SandboxSessions;
import com.tico.mineagent.permission.MineAgentPermissions;
import com.tico.mineagent.server.AgentPipeline;
import com.tico.mineagent.server.ServerAgentRouter;

public final class AgentRuntime {
	private static final AgentRuntime INSTANCE = new AgentRuntime();
	private static final int APPROVAL_SEGMENT_STEPS = 64;
	private static final int MAX_BATCH_OPERATIONS = 16;
	private static final int MAX_BATCH_QUERY_CALLS = 16;
	private static final int MAX_OPERATIONS_PER_CAPTURE = 4;
	private static final int CLIENT_WORLD_SETTLE_TICKS_AFTER_EDIT = 6;
	private static final int MAX_BLOCKING_PREVIEW_POSITIONS = 64;
	private static final Gson PRETTY_GSON = new GsonBuilder().setPrettyPrinting().create();
	private final java.util.concurrent.ThreadPoolExecutor executor = new java.util.concurrent.ThreadPoolExecutor(8, 8, 0L, java.util.concurrent.TimeUnit.MILLISECONDS,
			new java.util.concurrent.ArrayBlockingQueue<>(16), new AgentThreadFactory());
	private final ExecutorService comparisonExecutor = Executors.newFixedThreadPool(2, new AgentThreadFactory());
	private final ThreadLocal<RunningAgent> executingAgent = new ThreadLocal<>();
	private final ThreadLocal<ExternalRequest> executingExternal = new ThreadLocal<>();
	private final java.util.Set<ExternalRequest> externalRequests = ConcurrentHashMap.newKeySet();
	private final ConcurrentMap<UUID, RunningAgent> runningAgents = new ConcurrentHashMap<>();
	private final ConcurrentMap<UUID, Boolean> externalWorldMayNeedSettlement = new ConcurrentHashMap<>();
	private final ConcurrentMap<UUID, Boolean> virtualCameraContextAvailable = new ConcurrentHashMap<>();
	private final ConcurrentMap<UUID, PendingSandboxExpansion> pendingSandboxExpansions = new ConcurrentHashMap<>();
	private final AtomicInteger nextSandboxExpansionRequestId = new AtomicInteger();

	private AgentRuntime() {
	}

	public static AgentRuntime instance() {
		return INSTANCE;
	}

	public boolean isRunning(ServerPlayer player) {
		RunningAgent running = runningAgents.get(player.getUUID());
		return running != null && !running.finished();
	}

	public String status(ServerPlayer player) {
		PendingSandboxExpansion pendingExpansion = pendingSandboxExpansions.get(player.getUUID());
		if (pendingExpansion != null) {
			return "waiting for sandbox expansion approval: " + pendingExpansion.operation();
		}
		RunningAgent running = runningAgents.get(player.getUUID());
		if (running == null || running.finished()) {
			return "no running agent";
		}
		if (running.awaitingApproval()) {
			return "waiting for approval after " + running.completedSteps() + " steps";
		}
		return "running " + running.provider().id() + " / " + running.model();
	}

	public boolean isAwaitingApproval(ServerPlayer player) {
		RunningAgent running = runningAgents.get(player.getUUID());
		return running != null && running.awaitingApproval();
	}

	public int completedSteps(ServerPlayer player) {
		RunningAgent running = runningAgents.get(player.getUUID());
		return running == null ? 0 : running.completedSteps();
	}

	public boolean isAwaitingSandboxExpansion(ServerPlayer player) {
		return pendingSandboxExpansions.containsKey(player.getUUID());
	}

	public String sandboxExpansionSummary(ServerPlayer player) {
		PendingSandboxExpansion pending = pendingSandboxExpansions.get(player.getUUID());
		return pending == null ? "" : pending.summary();
	}

	public boolean resolveSandboxExpansion(ServerPlayer player, boolean approve) {
		MineAgentPermissions.requireBuild(player);
		PendingSandboxExpansion pending = pendingSandboxExpansions.remove(player.getUUID());
		if (pending == null) {
			return false;
		}
		if (approve) {
			SandboxSession sandbox = SandboxSessions.get(player);
			sandbox.expandToInclude(pending.requestedMin(), pending.requestedMax());
			SandboxSessions.sync(player);
			MineAgentNetworking.clearAgentEditBounds(player);
			MineAgentNetworking.sendAgentLog(player, "ok", "Sandbox expanded for " + pending.operation() + ": " + pending.summary());
			pending.future().complete(true);
		} else {
			MineAgentNetworking.clearAgentEditBounds(player);
			MineAgentNetworking.sendAgentLog(player, "warn", "Sandbox expansion rejected for " + pending.operation() + ".");
			pending.future().complete(false);
		}
		MineAgentNetworking.sendAgentState(player);
		return true;
	}

	public boolean approveContinuation(ServerPlayer player) {
		MineAgentPermissions.requireBuild(player);
		RunningAgent running = runningAgents.get(player.getUUID());
		return running != null && running.approveContinuation();
	}

	public void stopAll() {
		for (ExternalRequest request : externalRequests) request.cancel();
		for (RunningAgent running : runningAgents.values()) {
			running.cancel();
		}
		runningAgents.clear();
		for (PendingSandboxExpansion pending : pendingSandboxExpansions.values()) {
			pending.future().complete(false);
		}
		pendingSandboxExpansions.clear();
		externalWorldMayNeedSettlement.clear();
		virtualCameraContextAvailable.clear();
	}

	public void stop(ServerPlayer player) {
		MinecraftServer server = player.level().getServer();
		if (server.isSameThread()) com.tico.mineagent.scheduler.ServerEditScheduler.cancelOwner(server, player.getUUID());
		else server.execute(() -> com.tico.mineagent.scheduler.ServerEditScheduler.cancelOwner(server, player.getUUID()));
		for (ExternalRequest request : externalRequests) if (request.playerId.equals(player.getUUID())) request.cancel();
		RunningAgent running = runningAgents.remove(player.getUUID());
		if (running != null) {
			running.cancel();
			MineAgentNetworking.clearAgentEditBounds(player);
		}
		PendingSandboxExpansion pending = pendingSandboxExpansions.remove(player.getUUID());
		if (pending != null) {
			pending.future().complete(false);
			MineAgentNetworking.clearAgentEditBounds(player);
		}
		externalWorldMayNeedSettlement.remove(player.getUUID());
		virtualCameraContextAvailable.remove(player.getUUID());
		MineAgentNetworking.cancelPendingRequests(player.getUUID());
	}

	/** Server tick also revokes parked runs, including approval waits without further tool calls. */
	public void tickServer(MinecraftServer server) {
		for (ExternalRequest request : externalRequests) {
			if (request.server != server) continue;
			try { requireExternalRequest(request); }
			catch (IllegalStateException exception) { request.cancel(); }
		}
		for (RunningAgent running : runningAgents.values()) {
			try { requireCurrentRun(server, running); }
			catch (IllegalStateException exception) {
				ServerPlayer player = server.getPlayerList().getPlayer(running.playerId);
				if (player != null) {
					stop(player);
					MineAgentNetworking.sendAgentLog(player, "error", exception.getMessage());
					MineAgentNetworking.sendAgentState(player);
				} else if (runningAgents.remove(running.playerId, running)) running.cancel();
			}
		}
	}

	public synchronized StartResult start(ServerPlayer player, AgentProviderType requestedProvider, String prompt, CommandBuildContext registryAccess, boolean continueProject) {
		try { MineAgentPermissions.requireBuild(player); }
		catch (IllegalStateException exception) { return StartResult.failed(exception.getMessage()); }
		if (prompt == null || prompt.isBlank() || prompt.length() > 32_000) {
			return StartResult.failed("MineAgent prompt requires 1-32000 characters.");
		}
		if (!MineAgentNetworking.supportsAgentClient(player)) {
			return StartResult.failed("Install a compatible MineAgent client: agent editing requires capture upload and world/render sync channels.");
		}
		if (AgentHostModes.get(player) == AgentHostMode.EXTERNAL) {
			return StartResult.failed("MineAgent host mode is external. Use the MCP endpoint from //mineagent agent mcp status, or switch back with //mineagent agent host internal.");
		}

		Optional<AgentCredentials> credentials;
		try { credentials = AgentConfigStore.resolve(player, requestedProvider); }
		catch (RuntimeException exception) { return StartResult.failed(exception.getMessage()); }
		if (credentials.isEmpty()) {
			return StartResult.missingConfig();
		}

		SandboxSession sandbox = SandboxSessions.get(player);
		if (!sandbox.canEdit()) {
			return StartResult.failed("MineAgent sandbox is incomplete. Use //mineagent tool and select two blocks before starting the agent.");
		}

		UUID playerId = player.getUUID();
		if (runningAgents.containsKey(playerId)) {
			return StartResult.failed("MineAgent agent is already running for you. Use //mineagent agent stop first.");
		}

		MinecraftServer server = ((ServerLevel) player.level()).getServer();
		AgentCredentials resolved = credentials.get();
		String profile = ServerAgentRouter.pipeline(player) == AgentPipeline.SERVER_MANAGED ? ServerAgentRouter.route(playerId).profile() : "";
		if (runningAgents.size() >= ServerAgentRouter.maxConcurrentAgents()) {
			return StartResult.failed("MineAgent server concurrent-agent budget is full; retry when another run finishes.");
		}
		if (!profile.isBlank() && runningAgents.values().stream().filter(run -> profile.equals(run.profile)).count() >= ServerAgentRouter.maxAgentsPerProfile()) {
			return StartResult.failed("MineAgent provider profile concurrent-agent budget is full; retry when another run finishes.");
		}
		RunningAgent running = new RunningAgent(playerId, resolved.provider(), resolved.model(), profile, ServerAgentRouter.revision(playerId), player.level().dimension().location().toString());
		RunningAgent existing = runningAgents.putIfAbsent(playerId, running);
		if (existing != null) {
			return StartResult.failed("MineAgent agent is already running for you. Use //mineagent agent stop first.");
		}

		AgentRunLogger runLog;
		try {
			runLog = AgentRunLogger.create(player, resolved, prompt);
			MineAgent.LOGGER.info("MineAgent run {} logging to {}", runLog.runId(), runLog.path().toAbsolutePath());
		} catch (Exception exception) {
			runningAgents.remove(playerId, running);
			return StartResult.failed("MineAgent could not create backend run log: " + exception.getMessage());
		}

		MineAgentNetworking.clearAgentEditBounds(player);
		AgentPlanStates.clear(player);
		virtualCameraContextAvailable.remove(playerId);
		running.runLog = runLog;
		try {
			executor.purge();
			Future<?> task = executor.submit(() -> runLoop(server, playerId, resolved, prompt, registryAccess, running, runLog, continueProject));
			running.attachTask(task);
		} catch (java.util.concurrent.RejectedExecutionException exception) {
			runningAgents.remove(playerId, running);
			runLog.finish("rejected", "Agent worker queue is full."); runLog.close();
			return StartResult.failed("MineAgent workers are busy cancelling earlier requests; retry after they finish.");
		}
		return StartResult.started(resolved.safeSummary() + " (" + ServerAgentRouter.summary(player) + ")");
	}

	private void runLoop(MinecraftServer server, UUID playerId, AgentCredentials credentials, String prompt, CommandBuildContext registryAccess, RunningAgent running, AgentRunLogger runLog, boolean continueProject) {
		executingAgent.set(running);
		String finishStatus = "unknown";
		String finishMessage = "";
		try {
			if (running.cancelled()) {
				return;
			}
			MineAgentMcpRegistry registry = MineAgentMcpRegistry.create(registryAccess);
			List<AgentTool> modelTools = modelTools(registry.tools());
			Map<String, AgentTool> toolsByName = index(modelTools);
			AgentModelProvider provider = AgentProviders.create(credentials.provider());
			List<AgentImageAttachment> initialImages = List.of(); // The model chooses explicit camera parameters before editing.
			String initialContext = collectInitialPromptContext(server, playerId, credentials, modelTools, registry.resources(), initialImages);
			runLog.event("prompt_context", promptContextData(initialContext));
			AgentConversationRestore restore = continueProject ? loadConversationRestore(server, playerId, credentials, runLog) : skipConversationRestore(runLog);
			AgentConversation conversation = provider.start(credentials, prompt, initialContext, initialImages, restore);
			List<AgentToolResult> pendingResults = List.of();
			runLog.event("tool_registry", toolRegistryData(modelTools));

			for (int step = 1; !running.cancelled(); step++) {
				ensureRunAuthorized(server, running);

				runLog.event("step_start", stepData(step, pendingResults.size()));
				send(server, playerId, "ui", "MineAgent thinking, step " + step + ".");
				AgentModelTurn turn;
				try {
					turn = provider.next(conversation, modelTools, pendingResults, runLog);
				} catch (Exception exception) {
					if (step == 1 && restore.hasOpenAiPreviousResponseId() && looksLikeStoredOpenAiResponseFailure(exception)) {
						runLog.event("conversation_restore_retry", conversationRestoreRetryData(exception));
						restore = AgentConversationRestore.fallback("Stored OpenAI previous_response_id could not be resumed: " + exception.getMessage());
						conversation = provider.start(credentials, prompt, initialContext, initialImages, restore);
						turn = provider.next(conversation, modelTools, pendingResults, runLog);
					} else {
						throw exception;
					}
				}
				if (running.cancelled()) {
					break;
				}
				ensureRunAuthorized(server, running);
				persistConversationState(server, playerId, conversation, runLog);
				runLog.event("model_turn", modelTurnData(step, turn));
				if (!turn.text().isBlank()) {
					sendDetail(server, playerId, "model", "Model visible reasoning, step " + step + ".", turn.text().trim());
				}

				if (!turn.hasToolCalls()) {
					finishStatus = "finished";
					finishMessage = "Model returned no more tool calls.";
					send(server, playerId, "MineAgent agent finished.");
					return;
				}

				sendDetail(server, playerId, "tool", "MineAgent executing " + turn.toolCalls().size() + " tool call(s), step " + step + ".", toolCallList(turn.toolCalls()));
				pendingResults = executeToolCalls(server, playerId, registryAccess, toolsByName, turn.toolCalls(), runLog);
			}

			if (running.cancelled()) {
				finishStatus = "stopped";
				finishMessage = "Agent cancellation requested.";
				send(server, playerId, "MineAgent agent stopped.");
			} else {
				finishStatus = "stopped";
				finishMessage = "Agent loop exited.";
				send(server, playerId, "MineAgent agent stopped.");
			}
		} catch (Exception exception) {
			if (running.cancelled()) {
				finishStatus = "stopped";
				finishMessage = "Agent stopped while handling exception: " + exception.getMessage();
				send(server, playerId, "MineAgent agent stopped.");
			} else {
				finishStatus = "failed";
				finishMessage = exception.getMessage();
				MineAgent.LOGGER.error("MineAgent agent loop failed", exception);
				send(server, playerId, "MineAgent agent failed: " + exception.getMessage());
			}
		} finally {
			runLog.finish(finishStatus, finishMessage);
			runLog.close();
			running.finish();
			server.execute(() -> {
				// A stopped run can finish after its replacement has started.
				if (runningAgents.remove(playerId, running)) {
					virtualCameraContextAvailable.remove(playerId);
					ServerPlayer player = server.getPlayerList().getPlayer(playerId);
					if (player != null) {
						MineAgentNetworking.clearAgentEditBounds(player);
						MineAgentNetworking.sendAgentState(player);
					}
				}
			});
			executingAgent.remove();
		}
	}

	private boolean executionCancelled() {
		RunningAgent running = executingAgent.get();
		ExternalRequest external = executingExternal.get();
		return Thread.currentThread().isInterrupted() || (running != null && running.cancelled()) || (external != null && external.cancelled());
	}

	private void dispatchServerTask(MinecraftServer server, CompletableFuture<?> result, Runnable action) {
		RunningAgent running = executingAgent.get();
		if (executionCancelled()) {
			result.cancel(false);
			return;
		}
		dispatchServerTask(server, result, running, action);
	}

	private void dispatchServerTask(MinecraftServer server, CompletableFuture<?> result, RunningAgent running, Runnable action) {
		dispatchServerTask(server, result, running, executingExternal.get(), action);
	}

	private void dispatchServerTask(MinecraftServer server, CompletableFuture<?> result, RunningAgent running, ExternalRequest external, Runnable action) {
		if (running != null) running.track(result);
		if (external != null) external.track(result);
		ServerTasks.dispatch(server, result, () -> (running != null && running.cancelled()) || (external != null && external.cancelled()), () -> {
			if (running != null) requireCurrentRun(server, running);
			if (external != null) requireExternalRequest(external);
			action.run();
		});
	}

	private static void requireExternalRequest(ExternalRequest request) {
		if (request.cancelled()) throw new IllegalStateException("MineAgent external MCP session was revoked.");
		ServerPlayer player = request.server.getPlayerList().getPlayer(request.playerId);
		if (player == null) throw new IllegalStateException("MineAgent external MCP owner is offline.");
		String dimension = player.level().dimension().location().toString();
		if (request.dimension == null) request.dimension = dimension;
		else if (!request.dimension.equals(dimension)) throw new IllegalStateException("MineAgent external request stopped because its player changed dimension. Reconnect MCP in the new dimension.");
		MineAgentPermissions.requireBuild(player);
		MineAgentPermissions.requireHost(player);
		if (AgentHostModes.get(player) != AgentHostMode.EXTERNAL) throw new IllegalStateException("MineAgent external host mode is no longer active.");
		if (ServerAgentRouter.revision(request.playerId) != request.routeRevision) throw new IllegalStateException("MineAgent server route or policy changed; retry with the current configuration.");
		if (!MineAgentNetworking.supportsAgentClient(player)) throw new IllegalStateException("MineAgent external editing requires compatible capture upload and world/render sync channels.");
	}

	private void requireCurrentRun(MinecraftServer server, RunningAgent running) {
		ServerPlayer player = server.getPlayerList().getPlayer(running.playerId);
		if (player == null || runningAgents.get(running.playerId) != running || running.cancelled()) {
			throw new IllegalStateException("MineAgent run owner is offline or this run was replaced.");
		}
		if (!running.dimension.equals(player.level().dimension().location().toString())) {
			throw new IllegalStateException("MineAgent run stopped because its player changed dimension. Select a sandbox and start a new run in the new dimension.");
		}
		MineAgentPermissions.requireBuild(player);
		if (ServerAgentRouter.revision(running.playerId) != running.routeRevision) {
			throw new IllegalStateException("MineAgent server route or policy changed. Start a new run with the current configuration.");
		}
	}

	private void ensureRunAuthorized(MinecraftServer server, RunningAgent running) throws Exception {
		CompletableFuture<Boolean> permission = new CompletableFuture<>();
		dispatchServerTask(server, permission, running, () -> permission.complete(true));
		ServerTasks.await(permission, 5);
	}

	private boolean waitForContinuation(MinecraftServer server, UUID playerId, RunningAgent running, int completedSteps) {
		CompletableFuture<Boolean> approval = running.beginApproval(completedSteps);
		send(server, playerId, "MineAgent paused after " + completedSteps + " tool calls. Approve continuation in the MineAgent UI to allow the next " + APPROVAL_SEGMENT_STEPS + " tool calls.");
		sendState(server, playerId);
		try {
			while (!running.cancelled()) {
				try {
					return approval.get(1, TimeUnit.SECONDS);
				} catch (TimeoutException ignored) {
					// Keep the agent thread parked without blocking the server thread.
				}
			}
			return false;
		} catch (InterruptedException exception) {
			Thread.currentThread().interrupt();
			return false;
		} catch (Exception exception) {
			return false;
		} finally {
			running.clearApproval();
			sendState(server, playerId);
		}
	}

	private AgentConversationRestore skipConversationRestore(AgentRunLogger runLog) {
		AgentConversationRestore restore = AgentConversationRestore.empty();
		JsonObject data = restore.toLogJson();
		data.addProperty("skipped", true);
		data.addProperty("reason", "Player started a fresh run instead of explicitly continuing the selected project.");
		runLog.event("conversation_restore", data);
		return restore;
	}

	private AgentConversationRestore loadConversationRestore(MinecraftServer server, UUID playerId, AgentCredentials credentials, AgentRunLogger runLog) {
		CompletableFuture<AgentConversationRestore> future = new CompletableFuture<>();
		dispatchServerTask(server, future, () -> {
			try {
				ServerPlayer player = server.getPlayerList().getPlayer(playerId);
				if (player == null) {
					future.complete(AgentConversationRestore.fallback("Player is no longer online while loading MineAgent conversation state."));
					return;
				}
				SandboxSession sandbox = SandboxSessions.get(player);
				future.complete(AgentConversationStateStore.load(player, sandbox, credentials));
			} catch (Exception exception) {
				future.complete(AgentConversationRestore.fallback("MineAgent could not load persisted conversation state: " + exception.getMessage()));
			}
		});

		try {
			AgentConversationRestore restore = ServerTasks.await(future, 5);
			runLog.event("conversation_restore", restore.toLogJson());
			return restore;
		} catch (Exception exception) {
			AgentConversationRestore restore = AgentConversationRestore.fallback("MineAgent timed out while loading persisted conversation state: " + exception.getMessage());
			runLog.event("conversation_restore", restore.toLogJson());
			return restore;
		}
	}

	private void persistConversationState(MinecraftServer server, UUID playerId, AgentConversation conversation, AgentRunLogger runLog) {
		CompletableFuture<JsonObject> future = new CompletableFuture<>();
		dispatchServerTask(server, future, () -> {
			try {
				ServerPlayer player = server.getPlayerList().getPlayer(playerId);
				if (player == null) {
					throw new IllegalStateException("Player is no longer online while saving MineAgent conversation state.");
				}
				SandboxSession sandbox = SandboxSessions.get(player);
				future.complete(AgentConversationStateStore.save(player, sandbox, conversation));
			} catch (Exception exception) {
				future.completeExceptionally(exception);
			}
		});

		try {
			runLog.event("conversation_state_saved", ServerTasks.await(future, 5));
		} catch (Exception exception) {
			JsonObject data = new JsonObject();
			data.addProperty("saved", false);
			data.addProperty("error", unwrapMessage(exception));
			runLog.event("conversation_state_save_failed", data);
		}
	}

	private static JsonObject conversationRestoreRetryData(Exception exception) {
		JsonObject object = new JsonObject();
		object.addProperty("reason", unwrapMessage(exception));
		object.addProperty("fallback", "start fresh provider conversation and rely on project design docs plus model-requested camera captures");
		return object;
	}

	private static boolean looksLikeStoredOpenAiResponseFailure(Exception exception) {
		String message = unwrapMessage(exception).toLowerCase();
		return message.contains("previous_response_id")
				|| message.contains("previous response")
				|| (message.contains("response") && (message.contains("not found") || message.contains("expired") || message.contains("deleted") || message.contains("invalid") || message.contains("conflict")));
	}

	private static String unwrapMessage(Throwable throwable) {
		Throwable current = throwable;
		while (current instanceof ExecutionException && current.getCause() != null) {
			current = current.getCause();
		}
		String message = current.getMessage();
		return message == null || message.isBlank() ? current.toString() : message;
	}

	private String collectInitialPromptContext(MinecraftServer server, UUID playerId, AgentCredentials credentials, List<AgentTool> tools, List<MineAgentMcpResource> resources, List<AgentImageAttachment> initialImages) throws Exception {
		CompletableFuture<String> future = new CompletableFuture<>();
		dispatchServerTask(server, future, () -> {
			try {
				ServerPlayer player = server.getPlayerList().getPlayer(playerId);
				if (player == null) {
					future.completeExceptionally(new IllegalStateException("Player is no longer online."));
					return;
				}
				SandboxSession sandbox = SandboxSessions.get(player);
				future.complete(AgentPromptContext.initial(credentials, player, sandbox, tools, resources, initialImages));
			} catch (Exception exception) {
				future.completeExceptionally(exception);
			}
		});
		try {
			return ServerTasks.await(future, 12);
		} catch (TimeoutException exception) {
			throw new IllegalStateException("Timed out while collecting initial MineAgent prompt context.", exception);
		}
	}

	private List<AgentToolResult> executeToolCalls(MinecraftServer server, UUID playerId, CommandBuildContext registryAccess, Map<String, AgentTool> toolsByName, List<AgentToolCall> calls, AgentRunLogger runLog) {
		if (hasCountedOperation(calls)) {
			clearEditBounds(server, playerId);
		}
		BatchValidation validation = validateBatch(toolsByName, calls);
		if (!validation.ok()) {
			if (runLog != null) runLog.event("batch_policy_rejection", batchRejectionData(validation));
			sendDetail(server, playerId, "error", "MineAgent rejected this tool batch before executing edits.", validation.message());
		}

		List<AgentToolResult> results = new ArrayList<>();
		String failedNonQueryTool = null;
		boolean clientWorldMayNeedSettlement = Boolean.TRUE.equals(externalWorldMayNeedSettlement.get(playerId));
		for (AgentToolCall call : calls) {
			RunningAgent running = executingAgent.get();
			if (running != null && !executionCancelled() && running.completedSteps() > 0
					&& running.completedSteps() % APPROVAL_SEGMENT_STEPS == 0
					&& !waitForContinuation(server, playerId, running, running.completedSteps())) {
				running.cancel();
			}
			if (runLog != null) runLog.event("tool_call", toolCallData(call));
			sendDetail(server, playerId, "tool", "Calling tool: " + call.name(), pretty(call.arguments()));

			AgentToolResult result;
			boolean invoked = false;
			if (executionCancelled()) {
				result = AgentToolResult.error(call, "Skipped because this MineAgent run was stopped.");
			} else if (!validation.ok() && (!validation.allowQueries() || !isQueryTool(toolsByName, call))) {
				result = AgentToolResult.error(call, "Batch rejected by MineAgent policy before execution: " + validation.message());
			} else if (failedNonQueryTool != null && !isQueryTool(toolsByName, call)) {
				result = AgentToolResult.error(call, "Skipped because previous non-query operation failed in this batch: " + failedNonQueryTool + ". Query tools may still run, but edit/capture/session-changing calls after a failure are not executed.");
			} else if (clientWorldMayNeedSettlement && requiresSettledClientWorldBeforeCall(toolsByName, call)) {
				ClientSyncResult sync = waitForClientWorldSettlement(server, playerId, call, runLog);
				clientWorldMayNeedSettlement = !sync.ok();
				if (sync.ok()) externalWorldMayNeedSettlement.remove(playerId);
				if (!sync.ok()) {
					result = AgentToolResult.error(call, "Skipped observation because the client did not confirm that prior block edits were received/render-settled: " + sync.message());
				} else {
					invoked = true;
					result = executeToolCall(server, playerId, registryAccess, toolsByName, call);
				}
			} else {
				invoked = true;
				result = executeToolCall(server, playerId, registryAccess, toolsByName, call);
			}

			if (runLog != null) runLog.event("tool_result", toolResultData(result));
			rememberVirtualCameraContext(playerId, result);
			// A failed/cancelled tick edit can retain an undoable partial write.
			if (invoked && isWorldChangingTool(call.name())) {
				clientWorldMayNeedSettlement = true;
			}
			if (!result.ok() && failedNonQueryTool == null && !isQueryTool(toolsByName, call)) {
				failedNonQueryTool = call.name();
			}
			sendDetail(
					server,
					playerId,
					result.ok() ? "ok" : "error",
					"Tool " + (result.ok() ? "completed: " : "failed: ") + call.name(),
					toolResultUiDetail(result));
			results.add(result);
			if (running != null) {
				running.setCompletedSteps(running.completedSteps() + 1);
			}
		}
		if (clientWorldMayNeedSettlement || Boolean.TRUE.equals(externalWorldMayNeedSettlement.get(playerId))) externalWorldMayNeedSettlement.put(playerId, Boolean.TRUE);
		return List.copyOf(results);
	}

	public AgentToolResult executeExternalMcpToolCall(MinecraftServer server, UUID playerId, CommandBuildContext registryAccess, Map<String, AgentTool> toolsByName, String toolName, JsonObject arguments) {
		return executeExternalMcpToolCall(server, playerId, registryAccess, toolsByName, toolName, arguments, () -> false);
	}

	public AgentToolResult executeExternalMcpToolCall(MinecraftServer server, UUID playerId, CommandBuildContext registryAccess, Map<String, AgentTool> toolsByName, String toolName, JsonObject arguments, java.util.function.BooleanSupplier cancelled) {
		return executeExternalMcpToolCall(server, playerId, registryAccess, toolsByName, toolName, arguments, cancelled, null);
	}

	public AgentToolResult executeExternalMcpToolCall(MinecraftServer server, UUID playerId, CommandBuildContext registryAccess, Map<String, AgentTool> toolsByName, String toolName, JsonObject arguments, java.util.function.BooleanSupplier cancelled, String requiredDimension) {
		ExternalRequest request = new ExternalRequest(server, playerId, cancelled, ServerAgentRouter.revision(playerId));
		request.dimension = requiredDimension;
		executingExternal.set(request);
		externalRequests.add(request);
		try {
			CompletableFuture<Boolean> permission = new CompletableFuture<>();
			dispatchServerTask(server, permission, () -> permission.complete(true));
			ServerTasks.await(permission, 5);
			return executeAuthorizedExternalMcpToolCall(server, playerId, registryAccess, toolsByName, toolName, arguments);
		} catch (Exception exception) {
			return AgentToolResult.error(new AgentToolCall("mcp-" + UUID.randomUUID(), toolName, new JsonObject()), unwrapMessage(exception));
		} finally { executingExternal.remove(); externalRequests.remove(request); }
	}

	private AgentToolResult executeAuthorizedExternalMcpToolCall(MinecraftServer server, UUID playerId, CommandBuildContext registryAccess, Map<String, AgentTool> toolsByName, String toolName, JsonObject arguments) {
		JsonObject safeArguments = arguments == null ? new JsonObject() : arguments.deepCopy();
		AgentToolCall call = new AgentToolCall("mcp-" + UUID.randomUUID(), toolName, safeArguments);
		if (!toolsByName.containsKey(call.name())) {
			return AgentToolResult.error(call, "Unknown MineAgent tool: " + call.name());
		}
		if (isBatchOperationTool(call.name())) {
			clearEditBounds(server, playerId);
		}

		sendDetail(server, playerId, "tool", "External MCP calling tool: " + call.name(), pretty(call.arguments()));
		boolean needsSettlement = Boolean.TRUE.equals(externalWorldMayNeedSettlement.get(playerId));
		AgentToolResult result;
		if (needsSettlement && requiresSettledClientWorldBeforeCall(toolsByName, call)) {
			ClientSyncResult sync = waitForClientWorldSettlement(server, playerId, call, null);
			if (sync.ok()) {
				externalWorldMayNeedSettlement.remove(playerId);
				result = executeToolCall(server, playerId, registryAccess, toolsByName, call);
			} else {
				result = AgentToolResult.error(call, "Skipped observation because the client did not confirm that prior block edits were received/render-settled: " + sync.message());
			}
		} else {
			result = executeToolCall(server, playerId, registryAccess, toolsByName, call);
		}

		if (isWorldChangingTool(call.name())) {
			externalWorldMayNeedSettlement.put(playerId, Boolean.TRUE);
		}
		rememberVirtualCameraContext(playerId, result);
		sendDetail(
				server,
				playerId,
				result.ok() ? "ok" : "error",
				"External MCP tool " + (result.ok() ? "completed: " : "failed: ") + call.name(),
				toolResultUiDetail(result));
		return result;
	}

	private static boolean hasCountedOperation(List<AgentToolCall> calls) {
		for (AgentToolCall call : calls) {
			if (isBatchOperationTool(call.name())) {
				return true;
			}
		}
		return false;
	}

	private static BatchValidation validateBatch(Map<String, AgentTool> toolsByName, List<AgentToolCall> calls) {
        if (calls.stream().anyMatch(c -> PythonTools.EXECUTE.equals(c.name()))) {
            return calls.size()==1 && toolsByName.containsKey(PythonTools.EXECUTE) ? BatchValidation.success()
                : BatchValidation.error(false,"mineagent_python_execute must be the only call in its batch; captures are inserted into its expanded plan automatically.");
        }
		int queryCalls = 0;
		int operations = 0;
		for (AgentToolCall call : calls) {
			if (isQueryTool(toolsByName, call)) {
				queryCalls++;
			} else if (isBatchOperationTool(call.name())) {
				operations++;
			}
		}
		if (queryCalls > MAX_BATCH_QUERY_CALLS) {
			return BatchValidation.error(false, "A MineAgent batch may contain at most " + MAX_BATCH_QUERY_CALLS + " query calls. This batch contained " + queryCalls + ".");
		}
		if (operations > MAX_BATCH_OPERATIONS) {
			return BatchValidation.error(true, "A MineAgent batch may contain at most " + MAX_BATCH_OPERATIONS + " non-query operations. This batch contained " + operations + ".");
		}

		int operationsSinceCapture = 0;
		for (AgentToolCall call : calls) {
			if (isQueryTool(toolsByName, call)) {
				continue;
			}
			if (isCaptureTool(call.name())) {
				if (operationsSinceCapture > 0) {
					operationsSinceCapture = 0;
				}
				continue;
			}
			if (!isBatchOperationTool(call.name())) {
				continue;
			}

			operationsSinceCapture++;
			if (operationsSinceCapture > MAX_OPERATIONS_PER_CAPTURE) {
				return BatchValidation.error(true, "A MineAgent batch may contain at most " + MAX_OPERATIONS_PER_CAPTURE + " non-query operations before a required capture. Append one of " + captureToolNames() + " after each group of 1-4 operations.");
			}
		}

		if (operationsSinceCapture > 0) {
			return BatchValidation.error(true, "This MineAgent batch ends with " + operationsSinceCapture + " non-query operation(s) that are not followed by a required capture. Append one of " + captureToolNames() + " before ending the batch.");
		}
		return BatchValidation.success();
	}

	private static boolean isQueryTool(Map<String, AgentTool> toolsByName, AgentToolCall call) {
		AgentTool tool = toolsByName.get(call.name());
		return tool != null && tool.metadata().queryTool();
	}

	private static boolean isCaptureTool(String toolName) {
		return AgentToolMetadata.forName(toolName).captureTool();
	}

	private static boolean isBatchOperationTool(String toolName) {
		return AgentToolMetadata.forName(toolName).countedOperation();
	}

	private static boolean isWorldChangingTool(String toolName) {
		return AgentToolMetadata.forName(toolName).worldChanging();
	}

	private void rememberVirtualCameraContext(UUID playerId, AgentToolResult result) {
		if (result.ok() && (MineAgentToolRegistry.CLIENT_VIRTUAL_CAMERA_TOOL.equals(result.toolName()) || MineAgentToolRegistry.CLIENT_ORTHOGRAPHIC_TOOL.equals(result.toolName()) || MineAgentToolRegistry.CLIENT_DEPTH_TOOL.equals(result.toolName()))) {
			virtualCameraContextAvailable.put(playerId, Boolean.TRUE);
		}
	}

	private static boolean requiresSettledClientWorldBeforeCall(Map<String, AgentTool> toolsByName, AgentToolCall call) {
		return PythonTools.EXECUTE.equals(call.name()) || isCaptureTool(call.name()) || isQueryTool(toolsByName, call);
	}

	private static String captureToolNames() {
		return MineAgentToolRegistry.CLIENT_RAYCAST_TOOL + ", "
				+ MineAgentToolRegistry.CLIENT_VIRTUAL_CAMERA_TOOL + ", or "
				+ MineAgentToolRegistry.CLIENT_ORTHOGRAPHIC_TOOL + ", " + MineAgentToolRegistry.CLIENT_DEPTH_TOOL + ", or " + MineAgentToolRegistry.CLIENT_SECTION_TOOL;
	}

	private ClientSyncResult waitForClientWorldSettlement(MinecraftServer server, UUID playerId, AgentToolCall call, AgentRunLogger runLog) {
		sendDetail(
				server,
				playerId,
				"ui",
				"Waiting for client world/render sync before: " + call.name(),
				"MineAgent is waiting for the client to process prior block updates and a short render-tick buffer before running this observation/query.");

		CompletableFuture<ClientSyncResult> future = new CompletableFuture<>();
		dispatchServerTask(server, future, () -> {
			ServerPlayer player = server.getPlayerList().getPlayer(playerId);
			if (player == null) {
				future.complete(new ClientSyncResult(false, "Player is no longer online."));
				return;
			}
			MineAgentNetworking.requestClientWorldSyncForAgent(player, CLIENT_WORLD_SETTLE_TICKS_AFTER_EDIT)
					.whenComplete((synced, throwable) -> {
						if (throwable != null) {
							future.complete(new ClientSyncResult(false, throwable.getMessage()));
							return;
						}
						if (!Boolean.TRUE.equals(synced)) {
							future.complete(new ClientSyncResult(false, "Client did not advertise the MineAgent sync barrier channel."));
							return;
						}
						future.complete(new ClientSyncResult(true, "Client acknowledged prior packets after " + CLIENT_WORLD_SETTLE_TICKS_AFTER_EDIT + " client tick(s)."));
					});
		});

		ClientSyncResult result;
		try {
			result = ServerTasks.await(future, 12);
		} catch (TimeoutException exception) {
			result = new ClientSyncResult(false, "Timed out after 12 seconds while waiting for client sync.");
		} catch (Exception exception) {
			result = new ClientSyncResult(false, exception.getMessage());
		}

		JsonObject data = new JsonObject();
		data.addProperty("before_tool", call.name());
		data.addProperty("ok", result.ok());
		data.addProperty("message", result.message());
		data.addProperty("client_ticks", CLIENT_WORLD_SETTLE_TICKS_AFTER_EDIT);
		if (runLog != null) {
			runLog.event("client_world_sync", data);
		}
		return result;
	}

	private AgentToolResult executeToolCall(MinecraftServer server, UUID playerId, CommandBuildContext registryAccess, Map<String, AgentTool> toolsByName, AgentToolCall call) {
		return executeToolCall(server, playerId, registryAccess, toolsByName, call, 0);
	}

	private AgentToolResult executeToolCall(MinecraftServer server, UUID playerId, CommandBuildContext registryAccess, Map<String, AgentTool> toolsByName, AgentToolCall call, int sandboxExpansionRetries) {
		if (executionCancelled()) {
			return AgentToolResult.error(call, "Skipped because this MineAgent run was stopped.");
		}
		AgentTool tool = toolsByName.get(call.name());
		if (tool == null) {
			return AgentToolResult.error(call, "Unknown MineAgent tool: " + call.name());
		}
        if (PythonTools.EXECUTE.equals(call.name())) return executePythonTool(server,playerId,registryAccess,toolsByName,call);
		if (MineAgentToolRegistry.CLIENT_RAYCAST_TOOL.equals(call.name())) {
			return executeClientRaycastTool(server, playerId, call);
		}
		if (MineAgentToolRegistry.CLIENT_VIRTUAL_CAMERA_TOOL.equals(call.name())
				|| MineAgentToolRegistry.CLIENT_ORTHOGRAPHIC_TOOL.equals(call.name())
                || MineAgentToolRegistry.CLIENT_DEPTH_TOOL.equals(call.name()) || MineAgentToolRegistry.CLIENT_SECTION_TOOL.equals(call.name())) {
			return executeClientGpuCaptureTool(server, playerId, call);
		}
		if (MineAgentToolRegistry.STRUCTURE_COMPARE_BBOXES_TOOL.equals(call.name())) {
			return executeStructureCompareBboxesTool(server, playerId, registryAccess, call);
		}

		CompletableFuture<AgentToolResult> future = new CompletableFuture<>();
		RunningAgent owner = executingAgent.get();
		ExternalRequest external = executingExternal.get();
		dispatchServerTask(server, future, () -> {
			try {
				ServerPlayer player = server.getPlayerList().getPlayer(playerId);
				if (player == null) {
					future.complete(AgentToolResult.error(call, "Player is no longer online."));
					return;
				}

				SandboxSession sandbox = SandboxSessions.get(player);
				AgentToolContext context = new AgentToolContext(player, sandbox, registryAccess);
				AgentToolOutput output;
				try (SandboxExpansionGuards.Scope ignored = SandboxExpansionGuards.install(AgentRuntime::handleSandboxExpansionPolicy)) {
					output = tool.handler().execute(context, call.arguments());
				}
				if (output.completion() != null) {
					CompletableFuture<AgentToolOutput> completion = output.completion();
					if (owner != null) owner.track(completion);
					if (external != null) external.track(completion);
					future.whenComplete((ignored, error) -> { if (future.isCancelled()) completion.cancel(true); });
					completion.whenComplete((completed, error) -> dispatchServerTask(server, future, owner, external, () -> {
						if (error != null) { future.completeExceptionally(error); return; }
						if (completed == null || completed.completion() != null) {
							future.completeExceptionally(new IllegalStateException("Invalid deferred MineAgent tool result.")); return;
						}
						MineAgentPermissions.requireBuild(player);
						finishToolCall(player, call, completed, future);
					}));
				} else finishToolCall(player, call, output, future);
			} catch (SandboxExpansionRequiredException exception) {
				future.completeExceptionally(exception);
			} catch (Exception exception) {
				future.complete(AgentToolResult.error(call, exception.getMessage()));
			}
		});

		try {
			return ServerTasks.await(future, 120);
		} catch (ExecutionException exception) {
			if (exception.getCause() instanceof SandboxExpansionRequiredException expansion) {
				if (sandboxExpansionRetries >= 4) {
					return AgentToolResult.error(call, "Sandbox expansion approval loop exceeded 4 attempts for " + call.name() + ".");
				}
				SandboxExpansionDecision decision = waitForSandboxExpansion(server, playerId, expansion);
				if (!decision.approved()) {
					return AgentToolResult.error(call, decision.message());
				}
				return executeToolCall(server, playerId, registryAccess, toolsByName, call, sandboxExpansionRetries + 1);
			}
			return AgentToolResult.error(call, exception.getCause() == null ? exception.getMessage() : exception.getCause().getMessage());
		} catch (TimeoutException exception) {
			return AgentToolResult.error(call, "Tool timed out after 120 seconds.");
		} catch (Exception exception) {
			return AgentToolResult.error(call, exception.getMessage());
		}
	}

	private static void finishToolCall(ServerPlayer player, AgentToolCall call, AgentToolOutput output, CompletableFuture<AgentToolResult> future) {
		if (output.ok()) addEditBoundsFromOutput(player, call.name(), output);
		SandboxSessions.sync(player);
		future.complete(AgentToolResult.fromOutput(call, output));
	}

    private AgentToolResult executePythonTool(MinecraftServer server, UUID playerId, CommandBuildContext registryAccess, Map<String,AgentTool> toolsByName, AgentToolCall call) {
        try {
            CompletableFuture<Boolean> permission = new CompletableFuture<>();
            dispatchServerTask(server, permission, () -> {
                ServerPlayer player = server.getPlayerList().getPlayer(playerId);
                if (player == null || !MineAgentPermissions.canUseHostTools(player)) {
                    permission.completeExceptionally(new IllegalStateException("MineAgent Python requires operator permission level 3 and administrator-enabled host tools on dedicated servers."));
                } else permission.complete(true);
            });
            ServerTasks.await(permission, 5);
            PythonTools.validateRequest(call.arguments());
            JsonObject read=call.arguments().has("read_bounds")?call.arguments().getAsJsonObject("read_bounds"):new JsonObject();
            AgentToolResult snapshot=executeToolCall(server,playerId,registryAccess,toolsByName,new AgentToolCall(call.id()+"-snapshot",PythonTools.SNAPSHOT,read));
            if(!snapshot.ok())return AgentToolResult.error(call,"Python snapshot failed: "+snapshot.content());
            JsonObject request=call.arguments().deepCopy();request.add("context",snapshot.content());
            JsonObject plan=PythonProcess.run(request);
            boolean preview=call.arguments().has("preview")&&call.arguments().get("preview").getAsBoolean();
            List<AgentToolCall> expanded=PythonTools.expand(plan,toolsByName,call.id(),call.arguments().getAsJsonObject("capture"),preview);
            JsonObject content=plan.deepCopy();content.remove("ok");
            content.addProperty("planned_operations",plan.getAsJsonArray("operations").size());
            if(snapshot.content().has("warnings"))content.getAsJsonArray("warnings").addAll(snapshot.content().getAsJsonArray("warnings"));
            content.addProperty("preview",preview);
            if(preview)return AgentToolResult.fromOutput(call,AgentToolOutput.ok(content));
            if(executionCancelled())return AgentToolResult.error(call,"Python plan cancelled before execution; no edits applied.");
            List<AgentToolResult> results=executeToolCalls(server,playerId,registryAccess,toolsByName,expanded,null);
            JsonArray outputs=new JsonArray();List<AgentImageAttachment> images=new ArrayList<>();boolean ok=true;
            for(AgentToolResult result:results) { outputs.add(JsonParser.parseString(result.outputJson()));images.addAll(result.images());ok &= result.ok(); }
            content.remove("operations");content.add("results",outputs);
            if(!ok)content.addProperty("error","Python plan execution failed; earlier successful operations remain applied and individually undoable. Inspect results before retrying.");
            return new AgentToolResult(call.id(),call.name(),ok,content,images);
        } catch(InterruptedException e) { Thread.currentThread().interrupt();return AgentToolResult.error(call,"Python worker interrupted; no script edits applied."); }
        catch(Exception e) { return AgentToolResult.error(call,e.getMessage()); }
    }

	private AgentToolResult executeStructureCompareBboxesTool(MinecraftServer server, UUID playerId, CommandBuildContext registryAccess, AgentToolCall call) {
		if (!Boolean.TRUE.equals(virtualCameraContextAvailable.get(playerId))) {
			return AgentToolResult.error(call, "mineagent_structure_compare_bboxes requires a prior successful mineagent_virtual_camera_capture in this agent/session so the model first visually locates the areas being compared. Use virtual camera perception before choosing comparison bboxes.");
		}

		CompletableFuture<MineAgentToolRegistry.StructureCompareSnapshot> snapshotFuture = new CompletableFuture<>();
		Runnable snapshotTask = () -> {
			try {
				ServerPlayer player = server.getPlayerList().getPlayer(playerId);
				if (player == null) {
					snapshotFuture.completeExceptionally(new IllegalStateException("Player is no longer online."));
					return;
				}

				SandboxSession sandbox = SandboxSessions.get(player);
				AgentToolContext context = new AgentToolContext(player, sandbox, registryAccess);
				snapshotFuture.complete(MineAgentToolRegistry.snapshotStructureCompareBboxes(context, call.arguments()));
			} catch (Exception exception) {
				snapshotFuture.completeExceptionally(exception);
			}
		};
		if (server.isSameThread()) {
			snapshotTask.run();
		} else {
			dispatchServerTask(server, snapshotFuture, snapshotTask);
		}

		MineAgentToolRegistry.StructureCompareSnapshot snapshot;
		try {
			snapshot = ServerTasks.await(snapshotFuture, 12);
		} catch (TimeoutException exception) {
			return AgentToolResult.error(call, "Structure bbox snapshot timed out after 12 seconds.");
		} catch (Exception exception) {
			Throwable cause = exception.getCause() == null ? exception : exception.getCause();
			return AgentToolResult.error(call, cause.getMessage());
		}

		Future<AgentToolOutput> compareFuture = comparisonExecutor.submit(
				() -> MineAgentToolRegistry.finishStructureCompareBboxes(snapshot));
		try {
			return AgentToolResult.fromOutput(call, ServerTasks.await(compareFuture, 120));
		} catch (TimeoutException exception) {
			return AgentToolResult.error(call, "Structure bbox comparison timed out after 120 seconds.");
		} catch (Exception exception) {
			Throwable cause = exception.getCause() == null ? exception : exception.getCause();
			return AgentToolResult.error(call, cause.getMessage());
		}
	}

	private static void handleSandboxExpansionPolicy(ServerLevel level, SandboxSession sandbox, BlockPos requestedMin, BlockPos requestedMax, String operation, List<String> warnings) {
		if (sandbox.isFullAccess() || sandbox.permissionMode() == SandboxPermissionMode.STRICT) {
			return;
		}

		EditRegionLimiter.Box current = EditRegionLimiter.Box.of(sandbox.min(), sandbox.max());
		EditRegionLimiter.Box requested = EditRegionLimiter.Box.of(requestedMin, requestedMax).clipY(level.getMinY(), level.getMaxY() - 1);
		if (requested == null || current.contains(requested)) {
			return;
		}

		EditRegionLimiter.Box expanded = unionBox(current, requested);
		long addedVolume = saturatedSubtract(expanded.volume(), current.volume());
		boolean autoScanSkipped = false;
		List<BlockPos> blockingPositions = List.of();
		if (sandbox.permissionMode() == SandboxPermissionMode.AUTO_EXPAND_AIR) {
			if (addedVolume <= EditRegionLimiter.MAX_TRAVERSAL_BLOCKS) {
				blockingPositions = nonAirExpansionPositions(level, current, expanded);
				if (blockingPositions.isEmpty()) {
					sandbox.expandToInclude(expanded.min(), expanded.max());
					warnings.add(operation + " auto-expanded the sandbox through air to " + posSummary(expanded.min(), expanded.max()) + ".");
					return;
				}
			} else {
				autoScanSkipped = true;
			}
		}

		throw new SandboxExpansionRequiredException(
				operation,
				current.min(),
				current.max(),
				expanded.min(),
				expanded.max(),
				addedVolume,
				blockingPositions,
				autoScanSkipped);
	}

	private SandboxExpansionDecision waitForSandboxExpansion(MinecraftServer server, UUID playerId, SandboxExpansionRequiredException expansion) {
		CompletableFuture<Boolean> approval = new CompletableFuture<>();
		PendingSandboxExpansion pending = new PendingSandboxExpansion(
				nextSandboxExpansionRequestId.incrementAndGet(),
				expansion.operation(),
				expansion.currentMin(),
				expansion.currentMax(),
				expansion.requestedMin(),
				expansion.requestedMax(),
				expansion.addedVolume(),
				expansion.blockingPositions(),
				expansion.autoScanSkipped(),
				approval);
		PendingSandboxExpansion previous = pendingSandboxExpansions.put(playerId, pending);
		if (previous != null) {
			previous.future().complete(false);
		}

		dispatchServerTask(server, approval, () -> {
			ServerPlayer player = server.getPlayerList().getPlayer(playerId);
			if (player == null) {
				pendingSandboxExpansions.remove(playerId, pending);
				approval.complete(false);
				return;
			}
			MineAgentNetworking.clearAgentEditBounds(player);
			for (EditRegionLimiter.Box box : expansionBoxes(pending.currentMin(), pending.currentMax(), pending.requestedMin(), pending.requestedMax())) {
				MineAgentNetworking.showAgentEditBounds(player, box.min(), box.max(), "sandbox expansion: " + pending.operation(), "expansion");
			}
			for (BlockPos pos : pending.blockingPositions()) {
				MineAgentNetworking.showAgentEditBounds(player, pos, pos, "non-air expansion blocker", "blocking");
			}
			MineAgentNetworking.sendAgentLog(player, "warn", "MineAgent needs sandbox expansion approval for " + pending.operation() + ". Open //mineagent web and choose Expand Sandbox or Reject.", pending.summary());
			MineAgentNetworking.sendAgentState(player);
		});

		try {
			boolean approved = Boolean.TRUE.equals(ServerTasks.await(approval, 600));
			if (approved) {
				return new SandboxExpansionDecision(true, "Sandbox expansion approved.");
			}
			return new SandboxExpansionDecision(false, "Sandbox expansion rejected by the player for " + expansion.operation() + ".");
		} catch (TimeoutException exception) {
			pendingSandboxExpansions.remove(playerId, pending);
			clearEditBounds(server, playerId);
			send(server, playerId, "warn", "Sandbox expansion approval timed out for " + expansion.operation() + ".");
			sendState(server, playerId);
			return new SandboxExpansionDecision(false, "Sandbox expansion approval timed out for " + expansion.operation() + ".");
		} catch (InterruptedException exception) {
			Thread.currentThread().interrupt();
			pendingSandboxExpansions.remove(playerId, pending);
			return new SandboxExpansionDecision(false, "Sandbox expansion approval was interrupted for " + expansion.operation() + ".");
		} catch (Exception exception) {
			pendingSandboxExpansions.remove(playerId, pending);
			return new SandboxExpansionDecision(false, "Sandbox expansion approval failed for " + expansion.operation() + ": " + exception.getMessage());
		}
	}

	private static List<BlockPos> nonAirExpansionPositions(ServerLevel level, EditRegionLimiter.Box current, EditRegionLimiter.Box expanded) {
		List<BlockPos> blocking = new ArrayList<>();
		for (EditRegionLimiter.Box box : expansionBoxes(current.min(), current.max(), expanded.min(), expanded.max())) {
			for (long y = box.min().getY(); y <= box.max().getY(); y++) {
				for (long z = box.min().getZ(); z <= box.max().getZ(); z++) {
					for (long x = box.min().getX(); x <= box.max().getX(); x++) {
						BlockPos pos = new BlockPos((int) x, (int) y, (int) z);
						if (!level.getBlockState(pos).isAir()) {
							blocking.add(pos.immutable());
							if (blocking.size() >= MAX_BLOCKING_PREVIEW_POSITIONS) {
								return blocking;
							}
						}
					}
				}
			}
		}
		return List.copyOf(blocking);
	}

	private static List<EditRegionLimiter.Box> expansionBoxes(BlockPos currentMin, BlockPos currentMax, BlockPos requestedMin, BlockPos requestedMax) {
		List<EditRegionLimiter.Box> boxes = new ArrayList<>();
		if (requestedMin.getX() < currentMin.getX()) {
			boxes.add(box(requestedMin.getX(), requestedMin.getY(), requestedMin.getZ(), currentMin.getX() - 1, requestedMax.getY(), requestedMax.getZ()));
		}
		if (requestedMax.getX() > currentMax.getX()) {
			boxes.add(box(currentMax.getX() + 1, requestedMin.getY(), requestedMin.getZ(), requestedMax.getX(), requestedMax.getY(), requestedMax.getZ()));
		}

		int overlapMinX = Math.max(requestedMin.getX(), currentMin.getX());
		int overlapMaxX = Math.min(requestedMax.getX(), currentMax.getX());
		if (overlapMinX <= overlapMaxX) {
			if (requestedMin.getY() < currentMin.getY()) {
				boxes.add(box(overlapMinX, requestedMin.getY(), requestedMin.getZ(), overlapMaxX, currentMin.getY() - 1, requestedMax.getZ()));
			}
			if (requestedMax.getY() > currentMax.getY()) {
				boxes.add(box(overlapMinX, currentMax.getY() + 1, requestedMin.getZ(), overlapMaxX, requestedMax.getY(), requestedMax.getZ()));
			}
		}

		int overlapMinY = Math.max(requestedMin.getY(), currentMin.getY());
		int overlapMaxY = Math.min(requestedMax.getY(), currentMax.getY());
		if (overlapMinX <= overlapMaxX && overlapMinY <= overlapMaxY) {
			if (requestedMin.getZ() < currentMin.getZ()) {
				boxes.add(box(overlapMinX, overlapMinY, requestedMin.getZ(), overlapMaxX, overlapMaxY, currentMin.getZ() - 1));
			}
			if (requestedMax.getZ() > currentMax.getZ()) {
				boxes.add(box(overlapMinX, overlapMinY, currentMax.getZ() + 1, overlapMaxX, overlapMaxY, requestedMax.getZ()));
			}
		}
		return boxes;
	}

	private static EditRegionLimiter.Box box(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
		return new EditRegionLimiter.Box(new BlockPos(minX, minY, minZ), new BlockPos(maxX, maxY, maxZ));
	}

	private static EditRegionLimiter.Box unionBox(EditRegionLimiter.Box first, EditRegionLimiter.Box second) {
		return new EditRegionLimiter.Box(
				new BlockPos(
						Math.min(first.min().getX(), second.min().getX()),
						Math.min(first.min().getY(), second.min().getY()),
						Math.min(first.min().getZ(), second.min().getZ())),
				new BlockPos(
						Math.max(first.max().getX(), second.max().getX()),
						Math.max(first.max().getY(), second.max().getY()),
						Math.max(first.max().getZ(), second.max().getZ())));
	}

	private static long saturatedSubtract(long a, long b) {
		if (a == Long.MAX_VALUE) {
			return b == Long.MAX_VALUE ? 0L : Long.MAX_VALUE;
		}
		return Math.max(0L, a - b);
	}

	private static String posSummary(BlockPos min, BlockPos max) {
		return "%d,%d,%d -> %d,%d,%d".formatted(min.getX(), min.getY(), min.getZ(), max.getX(), max.getY(), max.getZ());
	}

	private AgentToolResult executeClientRaycastTool(MinecraftServer server, UUID playerId, AgentToolCall call) {
		List<String> warnings = new ArrayList<>();
		RaycastMode mode = parseRaycastMode(call.arguments(), warnings);
		int resolution = parseAllowedInt(call.arguments(), "resolution", 256, new int[] { 128, 256, 512 }, warnings);
		double fovDegrees = parseAllowedInt(call.arguments(), "fov_degrees", 75, new int[] { 45, 60, 75, 90 }, warnings);

		CompletableFuture<AgentToolResult> future = new CompletableFuture<>();
		dispatchServerTask(server, future, () -> {
			try {
				ServerPlayer player = server.getPlayerList().getPlayer(playerId);
				if (player == null) {
					future.complete(AgentToolResult.error(call, "Player is no longer online."));
					return;
				}
				SandboxSession sandbox = SandboxSessions.get(player);
				if (mode == RaycastMode.SANDBOX && !sandbox.hasCompleteBounds()) {
					future.complete(AgentToolResult.error(call, "Sandbox raycast requires a complete MineAgent sandbox."));
					return;
				}

				CompletableFuture<RaycastResultPayload> capture = MineAgentNetworking.requestClientRaycastForAgent(player, resolution, fovDegrees, mode);
				capture.whenComplete((payload, throwable) -> {
					if (throwable != null) {
						future.complete(AgentToolResult.error(call, throwable.getMessage()));
						return;
					}
					if (!payload.ok()) {
						future.complete(AgentToolResult.error(call, payload.message()));
						return;
					}
					future.complete(AgentToolResult.fromOutput(call, AgentToolOutput.ok(raycastResult(payload, warnings)), imageAttachments(payload, "raycast_" + payload.mode())));
				});
			} catch (Exception exception) {
				future.complete(AgentToolResult.error(call, exception.getMessage()));
			}
		});

		try {
			return ServerTasks.await(future, 120);
		} catch (TimeoutException exception) {
			return AgentToolResult.error(call, "Client raycast timed out after 120 seconds.");
		} catch (Exception exception) {
			return AgentToolResult.error(call, exception.getMessage());
		}
	}

	private AgentToolResult executeClientGpuCaptureTool(MinecraftServer server, UUID playerId, AgentToolCall call) {
		List<String> warnings = new ArrayList<>();
		int width = parseClampedInt(call.arguments(), "width", 512, 256, 1920, warnings);
		int height = parseClampedInt(call.arguments(), "height", 512, 256, 1080, warnings);
		double fovDegrees = parseClampedDouble(call.arguments(), "fov_degrees", 60.0D, 30.0D, 90.0D, warnings);
		boolean section = MineAgentToolRegistry.CLIENT_SECTION_TOOL.equals(call.name());
        boolean orthographic = section || MineAgentToolRegistry.CLIENT_DEPTH_TOOL.equals(call.name()) || MineAgentToolRegistry.CLIENT_ORTHOGRAPHIC_TOOL.equals(call.name());
		if (orthographic) {
			try { com.tico.mineagent.capture.CaptureChannels.validateCamera(call.arguments(), section); }
			catch (IllegalArgumentException error) { return AgentToolResult.error(call, error.getMessage()); }
		}
		double cameraX = orthographic ? 0.0D : parseDouble(call.arguments(), "x", 0.0D, warnings);
		double cameraY = orthographic ? 0.0D : parseDouble(call.arguments(), "y", 0.0D, warnings);
		double cameraZ = orthographic ? 0.0D : parseDouble(call.arguments(), "z", 0.0D, warnings);
		float yaw = (float) (parseDouble(call.arguments(), "yaw_degrees", 0.0D, warnings) % 360.0D);
		float pitch = (float) parseClampedDouble(call.arguments(), "pitch_degrees", 0.0D, -90.0D, 90.0D, warnings);

		CompletableFuture<AgentToolResult> future = new CompletableFuture<>();
		dispatchServerTask(server, future, () -> {
			try {
				ServerPlayer player = server.getPlayerList().getPlayer(playerId);
				if (player == null) {
					future.complete(AgentToolResult.error(call, "Player is no longer online."));
					return;
				}
				SandboxSession sandbox = SandboxSessions.get(player);
                BlockPos target = orthographic ? com.tico.mineagent.geometry.GeometryParameterParser.parseBlockPos(
                        player.blockPosition(), sandbox, call.arguments().get("target").getAsString()).pos() : BlockPos.ZERO;
                GpuCaptureRequestPayload request = new GpuCaptureRequestPayload(0,
                        orthographic ? "orthographic" : "virtual_camera", width, height, fovDegrees,
                        orthographic ? target.getX() + 0.5 : cameraX,
                        orthographic ? target.getY() + 0.5 : cameraY,
                        orthographic ? target.getZ() + 0.5 : cameraZ,
                        yaw, pitch, orthographic ? call.arguments().get("view_height").getAsDouble() : 0,
                        com.tico.mineagent.capture.CaptureRequests.options(player,call.arguments(),section,MineAgentToolRegistry.CLIENT_DEPTH_TOOL.equals(call.name())).toString());
				CompletableFuture<GpuCaptureResultPayload> capture = MineAgentNetworking.requestClientGpuCaptureForAgent(player, request);
				capture.whenComplete((payload, throwable) -> {
					if (throwable != null) {
						future.complete(AgentToolResult.error(call, throwable.getMessage()));
						return;
					}
					if (!payload.ok()) {
						future.complete(AgentToolResult.error(call, payload.message()));
						return;
					}
					future.complete(AgentToolResult.fromOutput(call, AgentToolOutput.ok(gpuCaptureResult(payload, request, warnings)), imageAttachments(payload, payload.captureType())));
				});
			} catch (Exception exception) {
				future.complete(AgentToolResult.error(call, exception.getMessage()));
			}
		});

		try {
			return ServerTasks.await(future, 150);
		} catch (TimeoutException exception) {
			return AgentToolResult.error(call, "Client GPU capture timed out after 150 seconds.");
		} catch (Exception exception) {
			return AgentToolResult.error(call, exception.getMessage());
		}
	}

	private static Map<String, AgentTool> index(List<AgentTool> tools) {
		Map<String, AgentTool> indexed = new HashMap<>();
		for (AgentTool tool : tools) {
			indexed.put(tool.name(), tool);
		}
		return Map.copyOf(indexed);
	}

	private static List<AgentTool> modelTools(List<AgentTool> mcpTools) {
		List<AgentTool> tools = new ArrayList<>(AgentHostToolRegistry.tools());
		tools.addAll(mcpTools);
		return List.copyOf(tools);
	}

	private static JsonObject toolRegistryData(List<AgentTool> tools) {
		JsonObject data = new JsonObject();
		data.addProperty("count", tools.size());
		JsonArray array = new JsonArray();
		for (AgentTool tool : tools) {
			AgentToolMetadata metadata = tool.metadata();
			JsonObject item = new JsonObject();
			item.addProperty("name", tool.name());
			item.addProperty("title", metadata.title());
			item.addProperty("category", metadata.category());
			item.addProperty("status", metadata.status());
			item.addProperty("read_only", tool.readOnly());
			item.addProperty("destructive", metadata.destructive());
			item.addProperty("counted_operation", metadata.countedOperation());
			item.addProperty("capture_tool", metadata.captureTool());
			item.addProperty("setup_tool", metadata.setupTool());
			item.addProperty("sandbox_required", metadata.sandboxRequired());
			item.addProperty("world_changing", metadata.worldChanging());
			array.add(item);
		}
		data.add("tools", array);
		return data;
	}

	private static JsonObject promptContextData(String initialContext) {
		JsonObject data = new JsonObject();
		data.addProperty("kind", "initial_run_context");
		data.addProperty("chars", initialContext.length());
		data.addProperty("text", initialContext);
		return data;
	}

	private static JsonObject stepData(int step, int pendingResultCount) {
		JsonObject data = new JsonObject();
		data.addProperty("step", step);
		data.addProperty("pending_tool_results", pendingResultCount);
		return data;
	}

	private static JsonObject modelTurnData(int step, AgentModelTurn turn) {
		JsonObject data = new JsonObject();
		data.addProperty("step", step);
		data.addProperty("visible_text", turn.text());
		data.addProperty("tool_call_count", turn.toolCalls().size());
		JsonArray calls = new JsonArray();
		for (AgentToolCall call : turn.toolCalls()) {
			calls.add(toolCallData(call));
		}
		data.add("tool_calls", calls);
		return data;
	}

	private static JsonObject toolCallData(AgentToolCall call) {
		JsonObject data = new JsonObject();
		data.addProperty("call_id", call.id());
		data.addProperty("tool", call.name());
		data.add("arguments", call.arguments());
		return data;
	}

	private static JsonObject toolResultData(AgentToolResult result) {
		JsonObject data = new JsonObject();
		data.addProperty("call_id", result.callId());
		data.addProperty("tool", result.toolName());
		data.addProperty("ok", result.ok());
		data.addProperty("attached_image_count", result.images().size());
		data.add("attached_images", attachedImageData(result.images()));
		data.add("content", result.content());
		return data;
	}

	private static JsonObject batchRejectionData(BatchValidation validation) {
		JsonObject data = new JsonObject();
		data.addProperty("message", validation.message());
		data.addProperty("allow_queries", validation.allowQueries());
		return data;
	}

	private static JsonArray attachedImageData(List<AgentImageAttachment> images) {
		JsonArray array = new JsonArray();
		for (AgentImageAttachment image : images) {
			JsonObject item = new JsonObject();
			item.addProperty("label", image.label());
			item.addProperty("media_type", image.mediaType());
			item.addProperty("local_path", image.path().toString());
			array.add(item);
		}
		return array;
	}

	private static String toolCallList(List<AgentToolCall> calls) {
		StringBuilder builder = new StringBuilder();
		for (AgentToolCall call : calls) {
			if (!builder.isEmpty()) {
				builder.append('\n');
			}
			builder.append("- ").append(call.name()).append(" call_id=").append(call.id());
		}
		return builder.toString();
	}

	private static String toolResultUiDetail(AgentToolResult result) {
		if (AgentHostToolRegistry.UPDATE_PLAN_TOOL.equals(result.toolName()) && result.ok()) {
			JsonArray plan = result.content().getAsJsonArray("plan");
			int items = plan == null ? 0 : plan.size();
			return "Visible build plan updated with " + items + " item(s).";
		}
		if (!"mineagent_block_palette_query".equals(result.toolName()) || !result.ok()) {
			return result.outputJson();
		}

		JsonObject content = result.content();
		String query = content.has("query") ? content.get("query").getAsString() : "";
		int returned = content.has("returned") ? content.get("returned").getAsInt() : 0;
		List<String> labels = new ArrayList<>();
		JsonArray matches = content.getAsJsonArray("matches");
		if (matches != null) {
			for (int i = 0; i < matches.size(); i++) {
				if (!matches.get(i).isJsonObject()) {
					continue;
				}
				JsonObject match = matches.get(i).getAsJsonObject();
				if (match.has("series_label")) {
					labels.add(match.get("series_label").getAsString());
				} else if (match.has("block_id")) {
					labels.add(match.get("block_id").getAsString());
				}
			}
		}
		return "Palette query \"" + query + "\" returned " + returned + " package(s): " + String.join(", ", labels);
	}

	private static String pretty(com.google.gson.JsonElement element) {
		return PRETTY_GSON.toJson(element);
	}

	private static RaycastMode parseRaycastMode(JsonObject arguments, List<String> warnings) {
		String raw = optionalString(arguments, "mode", RaycastMode.SANDBOX.id());
		RaycastMode mode = RaycastMode.byId(raw);
		if (mode == null) {
			warnings.add("Unsupported raycast mode '" + raw + "'; using sandbox.");
			return RaycastMode.SANDBOX;
		}
		return mode;
	}

	private static int parseAllowedInt(JsonObject arguments, String name, int fallback, int[] allowed, List<String> warnings) {
		int value = fallback;
		if (arguments.has(name) && !arguments.get(name).isJsonNull()) {
			try {
				value = (int) Math.round(arguments.get(name).getAsDouble());
			} catch (RuntimeException exception) {
				warnings.add("Invalid " + name + "; using " + fallback + ".");
				value = fallback;
			}
		} else {
			warnings.add("Missing " + name + "; using " + fallback + ".");
		}

		int closest = allowed[0];
		int bestDistance = Math.abs(value - closest);
		for (int candidate : allowed) {
			int distance = Math.abs(value - candidate);
			if (distance < bestDistance) {
				closest = candidate;
				bestDistance = distance;
			}
		}
		if (closest != value) {
			warnings.add("Adjusted " + name + " from " + value + " to allowed value " + closest + ".");
		}
		return closest;
	}

	private static int parseClampedInt(JsonObject arguments, String name, int fallback, int min, int max, List<String> warnings) {
		int value = fallback;
		if (arguments.has(name) && !arguments.get(name).isJsonNull()) {
			try {
				value = (int) Math.round(arguments.get(name).getAsDouble());
			} catch (RuntimeException exception) {
				warnings.add("Invalid " + name + "; using " + fallback + ".");
				value = fallback;
			}
		} else {
			warnings.add("Missing " + name + "; using " + fallback + ".");
		}
		int clamped = Math.max(min, Math.min(max, value));
		if (clamped != value) {
			warnings.add("Adjusted " + name + " from " + value + " to allowed range " + min + "-" + max + ".");
		}
		return clamped;
	}

	private static double parseClampedDouble(JsonObject arguments, String name, double fallback, double min, double max, List<String> warnings) {
		double value = fallback;
		if (arguments.has(name) && !arguments.get(name).isJsonNull()) {
			try {
				value = arguments.get(name).getAsDouble();
			} catch (RuntimeException exception) {
				warnings.add("Invalid " + name + "; using " + fallback + ".");
				value = fallback;
			}
		} else {
			warnings.add("Missing " + name + "; using " + fallback + ".");
		}
		double clamped = Math.max(min, Math.min(max, value));
		if (Double.compare(clamped, value) != 0) {
			warnings.add("Adjusted " + name + " from " + value + " to allowed range " + min + "-" + max + ".");
		}
		return clamped;
	}

	private static double parseDouble(JsonObject arguments, String name, double fallback, List<String> warnings) {
		if (!arguments.has(name) || arguments.get(name).isJsonNull()) {
			warnings.add("Missing " + name + "; using " + fallback + ".");
			return fallback;
		}
		try {
			return arguments.get(name).getAsDouble();
		} catch (RuntimeException exception) {
			warnings.add("Invalid " + name + "; using " + fallback + ".");
			return fallback;
		}
	}

	private static String optionalString(JsonObject arguments, String name, String fallback) {
		if (!arguments.has(name) || arguments.get(name).isJsonNull()) {
			return fallback;
		}
		try {
			String value = arguments.get(name).getAsString().trim();
			return value.isBlank() ? fallback : value;
		} catch (RuntimeException exception) {
			return fallback;
		}
	}

	private static List<AgentImageAttachment> imageAttachments(RaycastResultPayload payload, String labelPrefix) {
		return imageAttachments(payload.localFiles(), "", labelPrefix);
	}

	private static List<AgentImageAttachment> imageAttachments(GpuCaptureResultPayload payload, String labelPrefix) {
		return imageAttachments(payload.localFiles(), payload.labels(), labelPrefix);
	}

	private static List<AgentImageAttachment> imageAttachments(String localFiles, String labels, String labelPrefix) {
		List<String> paths = splitLines(localFiles);
		List<String> labelParts = splitLabels(labels);
		List<AgentImageAttachment> images = new ArrayList<>();
		for (int i = 0; i < paths.size(); i++) {
			Path path = Path.of(paths.get(i)).toAbsolutePath().normalize();
			if (!Files.isRegularFile(path) || !com.tico.mineagent.network.CaptureResultSecurity.isTrustedImage(path)) {
				continue;
			}
			String label = i < labelParts.size() ? labelParts.get(i) : "image_" + (i + 1);
			images.add(new AgentImageAttachment(labelPrefix + "_" + label, "image/png", path));
		}
		return List.copyOf(images);
	}

	private static List<String> splitLines(String text) {
		if (text == null || text.isBlank()) {
			return List.of();
		}
		return text.lines()
				.map(String::trim)
				.filter(line -> !line.isBlank())
				.toList();
	}

	private static List<String> splitLabels(String labels) {
		if (labels == null || labels.isBlank()) {
			return List.of();
		}
		List<String> parsed = new ArrayList<>();
		for (String label : labels.split(",")) {
			String trimmed = label.trim();
			if (!trimmed.isBlank()) {
				parsed.add(trimmed);
			}
		}
		return List.copyOf(parsed);
	}

	private static JsonArray strings(List<String> values) {
		JsonArray array = new JsonArray();
		for (String value : values) {
			array.add(value);
		}
		return array;
	}

	private static JsonObject raycastResult(RaycastResultPayload payload, List<String> warnings) {
		JsonObject content = new JsonObject();
		content.addProperty("mode", payload.mode());
		content.addProperty("resolution", payload.resolution());
		content.addProperty("fov_degrees", payload.fovDegrees());
		content.addProperty("duration_ms", payload.durationMillis());
		content.addProperty("model_image_pixels_available", true);
		content.addProperty("images_available_in_ui", true);
		content.addProperty("message", payload.message());
		content.addProperty("saved_image_count", splitLines(payload.localFiles()).size());

		JsonObject camera = new JsonObject();
		camera.addProperty("x", payload.cameraX());
		camera.addProperty("y", payload.cameraY());
		camera.addProperty("z", payload.cameraZ());
		content.add("camera", camera);

		JsonObject pixels = new JsonObject();
		pixels.addProperty("hit", payload.hitPixels());
		pixels.addProperty("air", payload.airPixels());
		pixels.addProperty("out_of_sandbox", payload.outOfSandboxPixels());
		content.add("pixels", pixels);

		JsonObject channels = new JsonObject();
		channels.addProperty("color", "textured raycast preview shown in UI only");
		channels.addProperty("depth", "depth preview shown in UI only");
		channels.addProperty("block_id", "block-id color map shown in UI only");
		channels.addProperty("position", "xyz position map shown in UI only");
		content.add("channels", channels);

		JsonArray warningArray = new JsonArray();
		for (String warning : warnings) {
			warningArray.add(warning);
		}
		if (payload.mode().equals(RaycastMode.FREE.id())) {
			warningArray.add("Free raycast is outside sandbox clipping. Prefer sandbox mode for normal agent perception.");
		}
		content.add("warnings", warningArray);
		JsonArray notes = new JsonArray();
		notes.add("Raycast images are attached to the next model request as PNG image inputs when the provider accepts image content.");
		content.add("notes", notes);
		return content;
	}

	private static JsonObject gpuCaptureResult(GpuCaptureResultPayload payload, GpuCaptureRequestPayload request, List<String> warnings) {
		JsonObject content = new JsonObject();
		content.addProperty("type", payload.captureType());
		content.addProperty("width", payload.width());
		content.addProperty("height", payload.height());
		if (GpuCaptureRequestPayload.ORTHOGRAPHIC.equals(request.captureType())) {
            content.addProperty("projection", "orthographic");
            JsonObject target = new JsonObject();
            target.addProperty("x", request.cameraX());
            target.addProperty("y", request.cameraY());
            target.addProperty("z", request.cameraZ());
            content.add("target_center", target);
            content.addProperty("view_height", request.viewHeight());
        } else {
            content.addProperty("projection", "perspective");
            content.addProperty("fov_degrees", payload.fovDegrees());
        }
        content.addProperty("yaw_degrees", request.yawDegrees());
        content.addProperty("pitch_degrees", request.pitchDegrees());
		content.addProperty("duration_ms", payload.durationMillis());
		content.addProperty("image_count", payload.imageCount());
		content.addProperty("image_labels", payload.labels());
		content.addProperty("model_image_pixels_available", true);
		content.addProperty("images_available_in_ui", true);
		content.addProperty("message", payload.message());
		content.addProperty("saved_image_count", splitLines(payload.localFiles()).size());
		JsonArray warningArray = new JsonArray();
		for (String warning : warnings) {
			warningArray.add(warning);
		}
		content.add("warnings", warningArray);
        JsonObject metadata = com.google.gson.JsonParser.parseString(payload.metadataJson()).getAsJsonObject();
        content.add("capture_metadata", metadata);
        if (metadata.has("warnings")) for (com.google.gson.JsonElement warning : metadata.getAsJsonArray("warnings")) warningArray.add(warning);
		JsonArray notes = new JsonArray();
        if (metadata.has("notes")) for (com.google.gson.JsonElement note : metadata.getAsJsonArray("notes")) notes.add(note);
		notes.add("Color is a rendered screenshot. Optional depth is sampled from a GPU depth attachment; it is not CPU raycast perception.");
		notes.add(request.options().has("section") ? "Section uses a private model mesh, normalized model shading, and private targets; no world or player mesh edits." : "GPU capture suppresses overlays and targeting outline, with temporary night-vision normalization and restored client state.");
		notes.add("GPU capture images are attached to the next model request as PNG image inputs when the provider accepts image content.");
		content.add("notes", notes);
		return content;
	}

	private static void addEditBoundsFromOutput(ServerPlayer player, String toolName, AgentToolOutput output) {
		JsonObject content = output.content();
		if (!content.has("has_affected_bounds") || content.get("has_affected_bounds").isJsonNull()) {
			return;
		}
		if (!content.get("has_affected_bounds").getAsBoolean()) {
			return;
		}

		try {
			JsonObject bounds = content.getAsJsonObject("affected_bounds");
			BlockPos min = readPos(bounds.getAsJsonObject("min"));
			BlockPos max = readPos(bounds.getAsJsonObject("max"));
			MineAgentNetworking.showAgentEditBounds(player, min, max, toolName);
		} catch (RuntimeException exception) {
			MineAgent.LOGGER.debug("MineAgent tool result did not contain a valid affected_bounds object for {}", toolName, exception);
		}
	}

	private static BlockPos readPos(JsonObject object) {
		return new BlockPos(
				object.get("x").getAsInt(),
				object.get("y").getAsInt(),
				object.get("z").getAsInt());
	}

	private static void send(MinecraftServer server, UUID playerId, String message) {
		String level = message.toLowerCase(java.util.Locale.ROOT).contains("failed") ? "error" : "info";
		send(server, playerId, level, message);
	}

	private static void send(MinecraftServer server, UUID playerId, String level, String message) {
		sendDetail(server, playerId, level, message, "");
	}

	private static void sendDetail(MinecraftServer server, UUID playerId, String level, String message, String detail) {
		RunningAgent owner = INSTANCE.executingAgent.get();
		server.execute(() -> {
			if (owner != null && INSTANCE.runningAgents.get(playerId) != owner) {
				return;
			}
			ServerPlayer player = server.getPlayerList().getPlayer(playerId);
			if (player != null) {
				MineAgentNetworking.sendAgentLog(player, level, message, detail);
			}
		});
	}

	private static void sendState(MinecraftServer server, UUID playerId) {
		RunningAgent owner = INSTANCE.executingAgent.get();
		server.execute(() -> {
			if (owner != null && INSTANCE.runningAgents.get(playerId) != owner) {
				return;
			}
			ServerPlayer player = server.getPlayerList().getPlayer(playerId);
			if (player != null) {
				MineAgentNetworking.sendAgentState(player);
			}
		});
	}

	private static void clearEditBounds(MinecraftServer server, UUID playerId) {
		RunningAgent owner = INSTANCE.executingAgent.get();
		server.execute(() -> {
			if (owner != null && INSTANCE.runningAgents.get(playerId) != owner) {
				return;
			}
			ServerPlayer player = server.getPlayerList().getPlayer(playerId);
			if (player != null) {
				MineAgentNetworking.clearAgentEditBounds(player);
			}
		});
	}

	public enum StartStatus {
		STARTED,
		MISSING_CONFIG,
		FAILED
	}

	public record StartResult(StartStatus status, String message) {
		private static StartResult started(String providerSummary) {
			return new StartResult(StartStatus.STARTED, "MineAgent agent started with " + providerSummary + ".");
		}

		private static StartResult missingConfig() {
			return new StartResult(StartStatus.MISSING_CONFIG, "MineAgent API config is missing.");
		}

		private static StartResult failed(String message) {
			return new StartResult(StartStatus.FAILED, message);
		}
	}

	private static final class RunningAgent {
		private final UUID playerId;
		private final AgentProviderType provider;
		private final String model;
		private final String profile;
		private final long routeRevision;
		private final String dimension;
		private final java.util.Set<CompletableFuture<?>> pending = ConcurrentHashMap.newKeySet();
		private final AtomicBoolean cancelled = new AtomicBoolean();
		private final AtomicBoolean finished = new AtomicBoolean();
		private final AtomicBoolean awaitingApproval = new AtomicBoolean();
		private volatile CompletableFuture<Boolean> approval;
		private volatile int completedSteps;
		private volatile Future<?> task;
		private volatile AgentRunLogger runLog;

		private RunningAgent(UUID playerId, AgentProviderType provider, String model, String profile, long routeRevision, String dimension) {
			this.playerId = playerId;
			this.provider = provider;
			this.model = model;
			this.profile = profile;
			this.routeRevision = routeRevision;
			this.dimension = dimension;
		}

		private void track(CompletableFuture<?> future) {
			pending.add(future);
			future.whenComplete((value, error) -> pending.remove(future));
			if (cancelled()) future.cancel(true);
		}

		private AgentProviderType provider() {
			return provider;
		}

		private String model() {
			return model;
		}

		private boolean cancelled() {
			return cancelled.get();
		}

		private boolean finished() {
			return finished.get();
		}

		private boolean awaitingApproval() {
			return awaitingApproval.get();
		}

		private int completedSteps() {
			return completedSteps;
		}

		private void setCompletedSteps(int completedSteps) {
			this.completedSteps = completedSteps;
		}

		private CompletableFuture<Boolean> beginApproval(int completedSteps) {
			this.completedSteps = completedSteps;
			CompletableFuture<Boolean> nextApproval = new CompletableFuture<>();
			approval = nextApproval;
			awaitingApproval.set(true);
			return nextApproval;
		}

		private boolean approveContinuation() {
			CompletableFuture<Boolean> currentApproval = approval;
			if (currentApproval == null || !awaitingApproval.get()) {
				return false;
			}
			return currentApproval.complete(true);
		}

		private void clearApproval() {
			awaitingApproval.set(false);
			approval = null;
		}

		private void attachTask(Future<?> task) {
			this.task = task;
			if (cancelled()) {
				task.cancel(true);
			}
		}

		private void cancel() {
			cancelled.set(true);
			for (CompletableFuture<?> future : pending) future.cancel(true);
			if (runLog != null) {
				runLog.finish("stopped", "Agent cancellation requested.");
				runLog.close();
			}
			CompletableFuture<Boolean> currentApproval = approval;
			if (currentApproval != null) {
				currentApproval.complete(false);
			}
			if (task != null) {
				task.cancel(true);
			}
		}

		private void finish() {
			finished.set(true);
		}
	}

	private static final class AgentThreadFactory implements ThreadFactory {
		private final AtomicInteger nextId = new AtomicInteger();

		@Override
		public Thread newThread(Runnable runnable) {
			Thread thread = new Thread(runnable, "MineAgent-Agent-" + nextId.incrementAndGet());
			thread.setDaemon(true);
			return thread;
		}
	}

	private static final class ExternalRequest {
		private final MinecraftServer server;
		private final UUID playerId;
		private final java.util.function.BooleanSupplier revoked;
		private final long routeRevision;
		private volatile String dimension;
		private final AtomicBoolean cancelled = new AtomicBoolean();
		private final java.util.Set<CompletableFuture<?>> pending = ConcurrentHashMap.newKeySet();
		private ExternalRequest(MinecraftServer server, UUID playerId, java.util.function.BooleanSupplier revoked, long routeRevision) {
			this.server = server; this.playerId = playerId; this.revoked = revoked; this.routeRevision = routeRevision;
		}
		private boolean cancelled() { return cancelled.get() || revoked.getAsBoolean(); }
		private void track(CompletableFuture<?> future) {
			pending.add(future); future.whenComplete((value, error) -> pending.remove(future));
			if (cancelled()) future.cancel(true);
		}
		private void cancel() { cancelled.set(true); for (CompletableFuture<?> future : pending) future.cancel(true); }
	}

	private record BatchValidation(boolean ok, boolean allowQueries, String message) {
		private static BatchValidation success() {
			return new BatchValidation(true, true, "");
		}

		private static BatchValidation error(boolean allowQueries, String message) {
			return new BatchValidation(false, allowQueries, message);
		}
	}

	private record ClientSyncResult(boolean ok, String message) {
	}

	private record SandboxExpansionDecision(boolean approved, String message) {
	}

	private record PendingSandboxExpansion(
			int requestId,
			String operation,
			BlockPos currentMin,
			BlockPos currentMax,
			BlockPos requestedMin,
			BlockPos requestedMax,
			long addedVolume,
			List<BlockPos> blockingPositions,
			boolean autoScanSkipped,
			CompletableFuture<Boolean> future) {
		private String summary() {
			String summary = "Current sandbox "
					+ posSummary(currentMin, currentMax)
					+ "; requested sandbox "
					+ posSummary(requestedMin, requestedMax)
					+ "; added block positions: "
					+ addedVolume
					+ ".";
			if (!blockingPositions.isEmpty()) {
				summary += " Non-air positions are marked in purple; showing up to " + MAX_BLOCKING_PREVIEW_POSITIONS + " sampled block(s).";
			}
			if (autoScanSkipped) {
				summary += " Auto air-scan was skipped because the added area is larger than " + EditRegionLimiter.MAX_TRAVERSAL_BLOCKS + " blocks.";
			}
			return summary;
		}
	}
}
