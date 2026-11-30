package com.tico.mineagent.mcp;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Base64;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;

import net.minecraft.commands.CommandBuildContext;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

import com.tico.mineagent.MineAgent;
import com.tico.mineagent.util.ServerTasks;
import com.tico.mineagent.agent.AgentHostMode;
import com.tico.mineagent.agent.AgentHostModes;
import com.tico.mineagent.agent.AgentImageAttachment;
import com.tico.mineagent.agent.AgentRuntime;
import com.tico.mineagent.agent.AgentTool;
import com.tico.mineagent.agent.AgentToolMetadata;
import com.tico.mineagent.agent.AgentToolResult;
import com.tico.mineagent.sandbox.SandboxSession;
import com.tico.mineagent.sandbox.SandboxSessions;
import com.tico.mineagent.permission.MineAgentPermissions;

public final class MineAgentMcpServer {
	private static final MineAgentMcpServer INSTANCE = new MineAgentMcpServer();
	private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
	private static final int DEFAULT_PORT = 39321;
	private static final String ENDPOINT = "/mcp";
	private static final String DEFAULT_PROTOCOL_VERSION = "2025-06-18";

	private HttpServer httpServer;
	private ExecutorService httpExecutor;
	private final McpSessionTokens<ActiveSession> sessions = new McpSessionTokens<>();
	private int port = DEFAULT_PORT;

	private MineAgentMcpServer() {
	}

	public static MineAgentMcpServer instance() {
		return INSTANCE;
	}

	public synchronized StartResult start(ServerPlayer player, CommandBuildContext registryAccess, int requestedPort) {
		MineAgentPermissions.requireHost(player);
		int resolvedPort = requestedPort <= 0 ? DEFAULT_PORT : requestedPort;
		MinecraftServer server = ((ServerLevel) player.level()).getServer();
		if (AgentRuntime.instance().isRunning(player)) return new StartResult(false, "Stop your built-in agent before starting external MCP.", port, "");
		if (httpServer != null && port != resolvedPort) return new StartResult(false, "MCP listener is already on port " + port + "; use that port so other players' sessions stay active.", port, "");
		if (sessions.size() >= 32 && sessions.forOwner(player.getUUID()) == null) return new StartResult(false, "MCP player session limit reached (32).", port, "");
		if (httpServer != null) return issueSession(player, server, registryAccess);

		try {
			httpServer = HttpServer.create(new InetSocketAddress("127.0.0.1", resolvedPort), 0);
			httpServer.createContext(ENDPOINT, this::handle);
			httpExecutor = new ThreadPoolExecutor(2, 8, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(32), runnable -> {
				Thread thread = new Thread(runnable, "MineAgent MCP HTTP");
				thread.setDaemon(true);
				return thread;
			});
			httpServer.setExecutor(httpExecutor);
			httpServer.start();
			port = resolvedPort;
			MineAgent.LOGGER.info("MineAgent MCP server started at {}", url(resolvedPort));
			return issueSession(player, server, registryAccess);
		} catch (IOException exception) {
			httpServer = null;
			if (httpExecutor != null) {
				httpExecutor.shutdownNow();
				httpExecutor = null;
			}
			return new StartResult(false, "MineAgent MCP server failed to start on 127.0.0.1:" + resolvedPort + ": " + exception.getMessage(), resolvedPort, url(resolvedPort));
		}
	}

	private StartResult issueSession(ServerPlayer player, MinecraftServer server, CommandBuildContext registryAccess) {
		var current = sessions.forOwner(player.getUUID());
		if (current != null && current.value().server() == server && current.value().dimension.equals(player.level().dimension().location().toString())) {
			AgentHostModes.set(player, AgentHostMode.EXTERNAL);
			return new StartResult(true, "Your MineAgent MCP session is already running; capture cadence is retained.", port, url(port) + "?token=" + current.token());
		}
		var session = sessions.issue(player.getUUID(), new ActiveSession(server, player.getUUID(), registryAccess, MineAgentMcpRegistry.create(registryAccess), player.level().dimension().location().toString()));
		AgentHostModes.set(player, AgentHostMode.EXTERNAL);
		String privateUrl = url(port) + "?token=" + session.token();
		return new StartResult(true, "MineAgent MCP session ready for " + player.getName().getString() + ". The private URL is a bearer credential.", port, privateUrl);
	}

	/** Revokes only this player's capability. Other players retain their listener and route. */
	public synchronized void stop(ServerPlayer player) {
		AgentRuntime.instance().stop(player);
		disconnect(player.getUUID());
		AgentHostModes.set(player, AgentHostMode.INTERNAL);
	}

	public synchronized void disconnect(UUID playerId) {
		sessions.revoke(playerId);
		if (sessions.size() == 0) stop();
	}

	public synchronized void stop() {
		if (httpServer != null) {
			httpServer.stop(0);
			httpServer = null;
		}
		if (httpExecutor != null) {
			httpExecutor.shutdownNow();
			httpExecutor = null;
		}
		sessions.clear();
	}

	public synchronized String status() {
		if (httpServer == null) {
			return "external MCP server stopped";
		}
		return "external MCP server running at " + url(port) + " with " + sessions.size() + " player session(s)";
	}

	public synchronized String status(ServerPlayer player) {
		var session = sessions.forOwner(player.getUUID());
		return session == null ? "external MCP session stopped for you" : "external MCP session running at " + url(port) + "?token=" + session.token();
	}

	private void handle(HttpExchange exchange) throws IOException {
		try { handleRequest(exchange); }
		finally { exchange.close(); }
	}

	private void handleRequest(HttpExchange exchange) throws IOException {
		Headers headers = exchange.getResponseHeaders();
		headers.add("Cache-Control", "no-store");
		headers.add("MCP-Protocol-Version", DEFAULT_PROTOCOL_VERSION);
		if (!ENDPOINT.equals(exchange.getRequestURI().getPath())
				|| !McpHttpSecurity.allowsHostAndOrigin(exchange.getRequestHeaders().getFirst("Host"), exchange.getRequestHeaders().getFirst("Origin"), port)) {
			writePlain(exchange, 403, "Untrusted MCP host or origin.");
			return;
		}
		String token = McpHttpSecurity.token(exchange.getRequestHeaders().getFirst("Authorization"), exchange.getRequestURI().getRawQuery());
		var capability = token == null ? null : sessions.resolve(token);
		if (capability == null) { writePlain(exchange, 401, "A current player MCP bearer token is required."); return; }
		if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
			writePlain(exchange, 405, "MineAgent MCP endpoint accepts JSON-RPC POST requests at " + ENDPOINT + ".");
			return;
		}

		String body;
		try { body = new String(McpHttpSecurity.readBody(exchange.getRequestBody()), StandardCharsets.UTF_8); }
		catch (IOException exception) { writePlain(exchange, 413, "MCP request body exceeds 8 MiB."); return; }
		JsonElement parsed;
		try {
			parsed = JsonParser.parseString(body);
		} catch (RuntimeException exception) {
			writeJson(exchange, 200, error(null, -32700, "Parse error: " + exception.getMessage()));
			return;
		}

		JsonElement response;
		ActiveSession session = capability.value();
		if (!session.requestLock.tryLock()) { writePlain(exchange, 409, "A request is already executing for this player; retry after it completes."); return; }
		try {
			if (!sessions.active(capability)) { writePlain(exchange, 401, "MCP session was revoked."); return; }
			response = parsed.isJsonArray() ? handleBatch(session, parsed.getAsJsonArray()) : handleOne(session, parsed);
		} finally { session.requestLock.unlock(); }
		if (response == null || response.isJsonNull()) {
			exchange.sendResponseHeaders(202, -1);
			return;
		}
		writeJson(exchange, 200, response);
	}

	private JsonElement handleBatch(ActiveSession session, JsonArray requests) {
		if (requests.isEmpty() || requests.size() > 64) return error(null, -32600, "MCP extension batches must contain 1-64 requests.");
		String policyError = batchPolicyError(session, requests);
		if (policyError != null) return error(null, -32602, policyError);
		JsonArray responses = new JsonArray();
		boolean failed = false;
		for (JsonElement item : requests) {
			JsonElement response;
			if (failed && isNonQueryToolRequest(session, item)) {
				JsonObject request = item.getAsJsonObject();
				response = request.has("id") ? error(request.get("id"), -32000, "Skipped after an earlier non-query failure in this batch.") : JsonNull.INSTANCE;
			} else {
				response = handleOne(session, item);
				if (isNonQueryToolRequest(session, item) && response != null && response.isJsonObject()) {
					JsonObject object = response.getAsJsonObject();
					failed = object.has("error") || (object.has("result") && object.getAsJsonObject("result").has("isError") && object.getAsJsonObject("result").get("isError").getAsBoolean());
				}
			}
			if (response != null && !response.isJsonNull()) {
				responses.add(response);
			}
		}
		return responses.isEmpty() ? JsonNull.INSTANCE : responses;
	}

	private static String batchPolicyError(ActiveSession session, JsonArray requests) {
		java.util.List<String> names = new java.util.ArrayList<>();
		for (JsonElement element : requests) {
			if (!element.isJsonObject()) return "Every batch entry must be a JSON-RPC request.";
			JsonObject request = element.getAsJsonObject();
			if (!request.has("method") || !request.get("method").isJsonPrimitive()) return "Every batch entry requires a method.";
			if (!"tools/call".equals(request.get("method").getAsString())) continue;
			if (!request.has("id")) return "Tool calls require request IDs; notifications may not edit the world.";
			if (!request.has("params") || !request.get("params").isJsonObject()) return "Tool call parameters must be an object.";
			JsonObject params = request.getAsJsonObject("params");
			if (!params.has("name") || !params.get("name").isJsonPrimitive()) return "Tool calls require a name.";
			String name = params.get("name").getAsString();
			if (!session.registry().toolsByName().containsKey(name)) return "Unknown MineAgent tool: " + name;
			names.add(name);
		}
		return McpBatchPolicy.validate(names, session.operationsSinceCapture);
	}

	private static boolean isNonQueryToolRequest(ActiveSession session, JsonElement element) {
		if (!element.isJsonObject()) return false;
		JsonObject request = element.getAsJsonObject();
		if (!request.has("method") || !request.get("method").isJsonPrimitive() || !"tools/call".equals(request.get("method").getAsString())) return false;
		if (!request.has("params") || !request.get("params").isJsonObject()) return false;
		JsonObject params = request.getAsJsonObject("params");
		if (!params.has("name") || !params.get("name").isJsonPrimitive()) return false;
		AgentTool tool = session.registry().toolsByName().get(params.get("name").getAsString());
		return tool == null || !tool.metadata().queryTool();
	}

	private JsonElement handleOne(ActiveSession session, JsonElement requestElement) {
		if (requestElement == null || !requestElement.isJsonObject()) {
			return error(null, -32600, "Invalid request.");
		}
		JsonObject request = requestElement.getAsJsonObject();
		JsonElement id = request.has("id") ? request.get("id") : null;
		String method = request.has("method") && request.get("method").isJsonPrimitive() ? request.get("method").getAsString() : "";
		JsonObject params = request.has("params") && request.get("params").isJsonObject() ? request.getAsJsonObject("params") : new JsonObject();
		boolean notification = id == null || id.isJsonNull();
		try {
			if (!"2.0".equals(request.has("jsonrpc") ? request.get("jsonrpc").getAsString() : "")) throw new JsonRpcException(-32600, "JSON-RPC version must be 2.0.");
			if (notification && ("tools/call".equals(method) || "resources/read".equals(method))) throw new JsonRpcException(-32600, "Tool/resource calls require a request ID.");
			JsonObject result = switch (method) {
				case "initialize" -> initialize(params);
				case "ping" -> new JsonObject();
				case "tools/list" -> toolsList(session);
				case "tools/call" -> toolsCall(session, params);
				case "resources/list" -> resourcesList(session);
				case "resources/templates/list" -> resourceTemplatesList();
				case "resources/read" -> resourcesRead(session, params);
				case "notifications/initialized", "notifications/cancelled" -> null;
				default -> throw new JsonRpcException(-32601, "Method not found: " + method);
			};
			if (notification) {
				return JsonNull.INSTANCE;
			}
			return success(id, result == null ? new JsonObject() : result);
		} catch (JsonRpcException exception) {
			if (notification) {
				return JsonNull.INSTANCE;
			}
			return error(id, exception.code(), exception.getMessage());
		} catch (Exception exception) {
			MineAgent.LOGGER.warn("MineAgent MCP request failed: {}", method, exception);
			if (notification) {
				return JsonNull.INSTANCE;
			}
			return error(id, -32603, exception.getMessage());
		}
	}

	private JsonObject initialize(JsonObject params) {
		JsonObject result = new JsonObject();
		String protocolVersion = params.has("protocolVersion") && params.get("protocolVersion").isJsonPrimitive()
				? params.get("protocolVersion").getAsString()
				: DEFAULT_PROTOCOL_VERSION;
		result.addProperty("protocolVersion", protocolVersion);
		JsonObject capabilities = new JsonObject();
		JsonObject tools = new JsonObject();
		tools.addProperty("listChanged", false);
		capabilities.add("tools", tools);
		JsonObject resources = new JsonObject();
		resources.addProperty("subscribe", false);
		resources.addProperty("listChanged", false);
		capabilities.add("resources", resources);
		result.add("capabilities", capabilities);
		JsonObject serverInfo = new JsonObject();
		serverInfo.addProperty("name", "mineagent");
		serverInfo.addProperty("version", "1.0.0");
		result.add("serverInfo", serverInfo);
		result.addProperty("instructions", "MineAgent exposes Minecraft building tools plus small read-only resources. Read sandbox://current for the selected permission mode: full requires no selection and has no sandbox or spatial edit boundary; other modes enforce sandbox bounds. World limits and work budgets still apply. Project/design resources are scoped to the active target player's UUID; hosts should read projects://index and select an active project before design work. Use mineagent_block_palette_query for palette search. mineagent_orthographic_capture returns one parallel/axonometric image using explicit target, yaw_degrees, pitch_degrees, view_height, width and height, independent of sandbox bounds. mineagent_depth_capture adds GPU depth PNG/PFM/calibration; virtual and parallel cameras also accept include_depth. mineagent_section_capture uses an independent camera, bounded read region and cutting plane, without world edits. Choose viewpoints freely; no fixed startup images or eight-view set is generated. All calls execute sequentially for the authenticated player. MCP array batches are a legacy bounded extension: at most 16 counted operations and 16 queries, with a capture after every group of 1-4 operations and before batch end. Separate tools/call requests carry capture debt and block the fifth counted operation until a successful capture; finish each operation group with a capture. A failed edit can leave undoable partial changes and still incurs capture debt. A concurrent request for the same player returns HTTP 409.");
		result.addProperty("instructions", result.get("instructions").getAsString() + " " + com.tico.mineagent.agent.AgentModelingGuide.MCP_SUMMARY);
		return result;
	}

	private JsonObject toolsList(ActiveSession session) {
		MineAgentMcpRegistry registry = session.registry();
		JsonObject result = new JsonObject();
		JsonArray tools = new JsonArray();
		for (AgentTool tool : registry.tools()) {
			AgentToolMetadata metadata = tool.metadata();
			JsonObject item = new JsonObject();
			item.addProperty("name", tool.name());
			item.addProperty("title", metadata.title());
			item.addProperty("description", tool.description());
			item.add("inputSchema", tool.inputSchema());
			JsonObject annotations = new JsonObject();
			annotations.addProperty("title", metadata.title());
			annotations.addProperty("readOnlyHint", metadata.readOnly());
			annotations.addProperty("destructiveHint", metadata.destructive());
			annotations.addProperty("idempotentHint", false);
			annotations.addProperty("openWorldHint", false);
			item.add("annotations", annotations);
			tools.add(item);
		}
		result.add("tools", tools);
		return result;
	}

	private JsonObject toolsCall(ActiveSession session, JsonObject params) {
		if (!active(session)) throw new JsonRpcException(-32002, "MCP session was revoked.");
		String name = requireString(params, "name");
		AgentToolMetadata metadata = AgentToolMetadata.forName(name);
		if (metadata.countedOperation() && session.operationsSinceCapture >= 4) throw new JsonRpcException(-32602, "A successful capture is required before the next counted operation (maximum 4 per capture).");
		if (com.tico.mineagent.agent.python.PythonTools.EXECUTE.equals(name) && session.operationsSinceCapture > 0) throw new JsonRpcException(-32602, "Capture pending edits before executing a Python plan.");
		JsonObject arguments = params.has("arguments") && params.get("arguments").isJsonObject()
				? params.getAsJsonObject("arguments")
				: new JsonObject();
		AgentToolResult result = AgentRuntime.instance().executeExternalMcpToolCall(
				session.server(),
				session.playerId(),
				session.registryAccess(),
				session.registry().toolsByName(),
				name,
				arguments, () -> !active(session), session.dimension);
		if (metadata.captureTool() && result.ok()) session.operationsSinceCapture = 0;
		else if (com.tico.mineagent.agent.python.PythonTools.EXECUTE.equals(name))
			session.operationsSinceCapture = McpCaptureDebt.afterPython(session.operationsSinceCapture, arguments, result.ok(), result.content());
		else if (metadata.countedOperation()) session.operationsSinceCapture++;

		JsonObject response = new JsonObject();
		response.addProperty("isError", !result.ok());
		JsonArray content = new JsonArray();
		JsonObject text = new JsonObject();
		text.addProperty("type", "text");
		text.addProperty("text", result.outputJson());
		content.add(text);
		for (AgentImageAttachment image : result.images()) {
			JsonObject imageContent = imageContent(image);
			if (imageContent != null) {
				content.add(imageContent);
			}
		}
		response.add("content", content);
		return response;
	}

	private JsonObject resourcesList(ActiveSession session) {
		MineAgentMcpRegistry registry = session.registry();
		JsonObject result = new JsonObject();
		JsonArray resources = new JsonArray();
		for (MineAgentMcpResource resource : registry.resources()) {
			JsonObject item = new JsonObject();
			item.addProperty("uri", resource.uri());
			item.addProperty("name", resource.name());
			item.addProperty("title", resource.title());
			item.addProperty("description", resource.description());
			item.addProperty("mimeType", resource.mimeType());
			resources.add(item);
		}
		result.add("resources", resources);
		return result;
	}

	private JsonObject resourceTemplatesList() {
		JsonObject result = new JsonObject();
		JsonArray templates = new JsonArray();
		templates.add(resourceTemplate(
				"design://features/{feature_id}.md",
				"design_feature_file",
				"MineAgent feature markdown file",
				"Read one safe MineAgent feature markdown file from the current player's active-project design/features directory."));
		templates.add(resourceTemplate(
				"design://images/{image_name}.png",
				"design_image_file",
				"MineAgent design image file",
				"Read one safe MineAgent design image from the current player's active-project design/images directory as JSON metadata plus base64."));
		result.add("resourceTemplates", templates);
		return result;
	}

	private JsonObject resourcesRead(ActiveSession session, JsonObject params) throws Exception {
		String uri = requireString(params, "uri");
		MineAgentMcpResource resource = resourceByUri(session, uri);
		if (resource == null) {
			throw new JsonRpcException(-32602, "Unknown MineAgent resource URI: " + uri);
		}
		JsonObject data = readResourceOnServerThread(session, resource);
		JsonObject result = new JsonObject();
		JsonArray contents = new JsonArray();
		JsonObject content = new JsonObject();
		content.addProperty("uri", resource.uri());
		content.addProperty("mimeType", resource.mimeType());
		content.addProperty("text", GSON.toJson(data));
		contents.add(content);
		result.add("contents", contents);
		return result;
	}

	private JsonObject readResourceOnServerThread(ActiveSession session, MineAgentMcpResource resource) throws Exception {
		CompletableFuture<JsonObject> future = new CompletableFuture<>();
		ServerTasks.dispatch(session.server(), future, () -> !active(session), () -> {
			try {
				ServerPlayer player = session.server().getPlayerList().getPlayer(session.playerId());
				if (player == null) {
					future.completeExceptionally(new IllegalStateException("MineAgent MCP target player is no longer online."));
					return;
				}
				MineAgentPermissions.requireBuild(player);
				MineAgentPermissions.requireHost(player);
				if (AgentHostModes.get(player) != AgentHostMode.EXTERNAL || !active(session)) throw new IllegalStateException("MCP player route was revoked or switched to the built-in host.");
				if (!session.dimension.equals(player.level().dimension().location().toString())) throw new IllegalStateException("MCP session belongs to another dimension; start a new MCP session here.");
				SandboxSession sandbox = SandboxSessions.get(player);
				future.complete(resource.reader().read(new MineAgentMcpContext(player, sandbox, session.registryAccess())));
			} catch (Exception exception) {
				future.completeExceptionally(exception);
			}
		});
		try {
			return ServerTasks.await(future, 12);
		} catch (TimeoutException exception) {
			throw new IllegalStateException("Timed out while reading MineAgent MCP resource " + resource.uri() + ".", exception);
		}
	}

	private MineAgentMcpResource resourceByUri(ActiveSession session, String uri) {
		for (MineAgentMcpResource resource : session.registry().resources()) {
			if (resource.uri().equals(uri)) {
				return resource;
			}
		}
		return MineAgentMcpResources.dynamic(uri);
	}

	private static JsonObject resourceTemplate(String uriTemplate, String name, String title, String description) {
		JsonObject object = new JsonObject();
		object.addProperty("uriTemplate", uriTemplate);
		object.addProperty("name", name);
		object.addProperty("title", title);
		object.addProperty("description", description);
		object.addProperty("mimeType", "application/json");
		return object;
	}

	private boolean active(ActiveSession session) {
		var current = sessions.forOwner(session.playerId());
		return current != null && current.value() == session;
	}

	private static JsonObject imageContent(AgentImageAttachment image) {
		try {
			if (!com.tico.mineagent.network.CaptureResultSecurity.isTrustedImage(image.path())) {
				return null;
			}
			JsonObject object = new JsonObject();
			object.addProperty("type", "image");
			object.addProperty("mimeType", image.mediaType());
			object.addProperty("data", Base64.getEncoder().encodeToString(Files.readAllBytes(image.path())));
			return object;
		} catch (IOException exception) {
			MineAgent.LOGGER.debug("Skipping unreadable MineAgent MCP image {}", image.path(), exception);
			return null;
		}
	}

	private static String requireString(JsonObject params, String name) {
		if (!params.has(name) || params.get(name).isJsonNull()) {
			throw new JsonRpcException(-32602, "Missing required parameter: " + name);
		}
		String value = params.get(name).getAsString().trim();
		if (value.isBlank()) {
			throw new JsonRpcException(-32602, "Parameter must not be blank: " + name);
		}
		return value;
	}

	private static JsonObject success(JsonElement id, JsonObject result) {
		JsonObject response = new JsonObject();
		response.addProperty("jsonrpc", "2.0");
		response.add("id", id == null ? JsonNull.INSTANCE : id);
		response.add("result", result);
		return response;
	}

	private static JsonObject error(JsonElement id, int code, String message) {
		JsonObject response = new JsonObject();
		response.addProperty("jsonrpc", "2.0");
		response.add("id", id == null ? JsonNull.INSTANCE : id);
		JsonObject error = new JsonObject();
		error.addProperty("code", code);
		error.addProperty("message", message == null ? "MineAgent MCP request failed." : message);
		response.add("error", error);
		return response;
	}

	private static void writeJson(HttpExchange exchange, int statusCode, JsonElement body) throws IOException {
		byte[] bytes = GSON.toJson(body).getBytes(StandardCharsets.UTF_8);
		exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
		exchange.sendResponseHeaders(statusCode, bytes.length);
		try (OutputStream output = exchange.getResponseBody()) {
			output.write(bytes);
		}
	}

	private static void writePlain(HttpExchange exchange, int statusCode, String body) throws IOException {
		byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
		exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
		exchange.sendResponseHeaders(statusCode, bytes.length);
		try (OutputStream output = exchange.getResponseBody()) {
			output.write(bytes);
		}
	}

	private static String url(int port) {
		return "http://127.0.0.1:" + port + ENDPOINT;
	}

	public static int defaultPort() {
		return DEFAULT_PORT;
	}

	public record StartResult(boolean ok, String message, int port, String url) {
	}

	private static final class ActiveSession {
		final MinecraftServer server;
		final UUID playerId;
		final CommandBuildContext registryAccess;
		final MineAgentMcpRegistry registry;
		final String dimension;
		final java.util.concurrent.locks.ReentrantLock requestLock = new java.util.concurrent.locks.ReentrantLock();
		int operationsSinceCapture;
		ActiveSession(MinecraftServer server, UUID playerId, CommandBuildContext registryAccess, MineAgentMcpRegistry registry, String dimension) {
			this.server = server; this.playerId = playerId; this.registryAccess = registryAccess; this.registry = registry;
			this.dimension = dimension;
		}
		MinecraftServer server() { return server; }
		UUID playerId() { return playerId; }
		CommandBuildContext registryAccess() { return registryAccess; }
		MineAgentMcpRegistry registry() { return registry; }
	}

	private static final class JsonRpcException extends RuntimeException {
		private final int code;

		private JsonRpcException(int code, String message) {
			super(message);
			this.code = code;
		}

		private int code() {
			return code;
		}
	}
}
