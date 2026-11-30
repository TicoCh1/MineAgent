package com.tico.mineagent;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.HashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;

import com.tico.mineagent.agent.AgentModelCatalog;
import com.tico.mineagent.agent.AgentRuntime;
import com.tico.mineagent.agent.AgentTool;
import com.tico.mineagent.agent.AgentToolCall;
import com.tico.mineagent.agent.AgentToolOutput;
import com.tico.mineagent.geometry.EditRegionLimiter;
import com.tico.mineagent.geometry.GeometryParameterParser;
import com.tico.mineagent.sandbox.SandboxSession;
import com.tico.mineagent.structure.StructureSequenceOptimizer;
import com.tico.mineagent.structure.BlockVolumeSimilarity;
import com.tico.mineagent.util.FileTail;
import com.tico.mineagent.util.ServerTasks;

/** Run with ./gradlew regressionTest. No provider requests or world writes. */
public final class RegressionSuite {
	private static int checks;

	public static void main(String[] args) throws Exception {
		coordinatesAndSandbox();
		fullAccessAndOrthographic();
		queuedWork();
		logTail();
		modelFallback();
		sequences();
		batchPolicy();
		volumeSimilarity();
		checks += CaptureRegressionTests.run();
		checks += MeshRegressionTests.run();
		checks += PythonRegressionTests.run();
		checks += PaletteRegressionTests.run();
		checks += EditSchedulingRegressionTests.run();
		checks += ServerRoutingRegressionTests.run();
		checks += NetworkSecurityRegressionTests.run();
		checks += ProjectAuditRegressionTests.run();
		checks += PromptEvaluationBridge.run();
		System.out.println("MineAgent regression checks passed: " + checks);
	}

	private static void coordinatesAndSandbox() throws Exception {
		SandboxSession sandbox = new SandboxSession();
		BlockPos.MutableBlockPos mutable = new BlockPos.MutableBlockPos(10, 20, 30);
		sandbox.selectPrimary(mutable);
		sandbox.selectSecondary(new BlockPos(20, 30, 40));
		sandbox.setAnchor(" Origin ", mutable);
		mutable.set(100, 200, 300);
		equal(new BlockPos(10, 20, 30), sandbox.min(), "selection must own immutable coordinates");
		equal(new BlockPos(11, 18, 33), GeometryParameterParser.parseBlockPos(BlockPos.ZERO, sandbox, "@origin+1,-2,3").pos(), "anchor coordinates");
		equal(new BlockPos(1, 2, 3), GeometryParameterParser.parseBlockPos(new BlockPos(900, 900, 900), sandbox, "1,2,3").pos(), "absolute coordinates ignore player position");
		reject(CommandSyntaxException.class, () -> GeometryParameterParser.parseBlockPos(BlockPos.ZERO, sandbox, "~,2,3"), "player relative coordinates");
		reject(CommandSyntaxException.class, () -> GeometryParameterParser.parseBlockPos(BlockPos.ZERO, sandbox, "NaN,2,3"), "non-finite coordinates");
		reject(IllegalArgumentException.class, () -> sandbox.setAnchor("bad-name", BlockPos.ZERO), "unparseable anchor names");
		equal(Integer.MAX_VALUE, GeometryParameterParser.parsePositiveHeight("-2147483648").value(), "minimum integer height must not wrap to one");
		equal(3, GeometryParameterParser.parsePositiveHeight("-3").value(), "negative height correction");
		check(!GeometryParameterParser.parsePositiveHeight("-2147483648").warnings().isEmpty(), "height overflow warning");
		sandbox.setBounds(new BlockPos(Integer.MIN_VALUE, 0, 0), new BlockPos(Integer.MAX_VALUE, 1, 1));
		reject(IllegalArgumentException.class, () -> sandbox.createPrototypeSandbox(sandbox.min(), sandbox.max()), "prototype dimension overflow");
		check(!sandbox.hasPrototypeSandbox(), "rejected prototype must not activate");
		reject(IllegalArgumentException.class, () -> sandbox.expand(List.of(Direction.EAST), 1, 0), "sandbox expand overflow");
		equal(Integer.MAX_VALUE, sandbox.max().getX(), "failed expansion is atomic");
		reject(IllegalArgumentException.class, () -> sandbox.shift(List.of(Direction.EAST), 1), "sandbox shift overflow");
		equal(Integer.MIN_VALUE, sandbox.min().getX(), "failed shift is atomic");
		sandbox.setBounds(BlockPos.ZERO, new BlockPos(63, 63, 63));
		equal(4096L, sandbox.createPrototypeSandbox(BlockPos.ZERO, new BlockPos(15, 15, 15)).volume(), "maximum prototype volume");
		reject(IllegalArgumentException.class, () -> sandbox.createPrototypeSandbox(BlockPos.ZERO, new BlockPos(16, 15, 15)), "prototype volume limit");
		equal(Long.MAX_VALUE, EditRegionLimiter.Box.of(new BlockPos(Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE), new BlockPos(Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE)).volume(), "box volume saturates");
		reject(IllegalArgumentException.class, () -> EditRegionLimiter.requireBudget("test", Long.MAX_VALUE), "oversized traversal rejected");
	}

	private static void queuedWork() throws Exception {
		List<Runnable> queue = new ArrayList<>();
		AtomicInteger writes = new AtomicInteger();
		AtomicBoolean cancelled = new AtomicBoolean();
		CompletableFuture<Integer> stopped = new CompletableFuture<>();
		ServerTasks.dispatch(queue::add, stopped, cancelled::get, () -> stopped.complete(writes.incrementAndGet()));
		cancelled.set(true);
		queue.removeFirst().run();
		check(stopped.isCancelled() && writes.get() == 0, "stopped run cannot execute queued world work");

		CompletableFuture<Integer> timedOut = new CompletableFuture<>();
		ServerTasks.dispatch(queue::add, timedOut, () -> false, () -> timedOut.complete(writes.incrementAndGet()));
		reject(TimeoutException.class, () -> ServerTasks.await(timedOut, 0), "timeout reported");
		queue.removeFirst().run();
		check(timedOut.isCancelled() && writes.get() == 0, "timed out request cannot execute later");

		CompletableFuture<Integer> interrupted = new CompletableFuture<>();
		ServerTasks.dispatch(queue::add, interrupted, () -> false, () -> interrupted.complete(writes.incrementAndGet()));
		Thread.currentThread().interrupt();
		try {
			reject(InterruptedException.class, () -> ServerTasks.await(interrupted, 1), "interrupt reported");
			check(Thread.currentThread().isInterrupted(), "interrupt flag preserved");
		} finally {
			Thread.interrupted();
		}
		queue.removeFirst().run();
		check(interrupted.isCancelled() && writes.get() == 0, "interrupted request cannot execute later");

		CompletableFuture<Integer> success = new CompletableFuture<>();
		ServerTasks.dispatch(queue::add, success, () -> false, () -> success.complete(writes.incrementAndGet()));
		queue.removeFirst().run();
		equal(1, ServerTasks.await(success, 1), "active request executes once");
		CompletableFuture<Integer> failed = new CompletableFuture<>();
		ServerTasks.dispatch(Runnable::run, failed, () -> false, () -> { throw new IllegalArgumentException("bad request"); });
		check(failed.isCompletedExceptionally(), "dispatch errors complete the request");
	}

	private static void fullAccessAndOrthographic() throws Exception {
		var mode = com.tico.mineagent.sandbox.SandboxPermissionMode.FULL;
		SandboxSession session = new SandboxSession();
		var requested = EditRegionLimiter.Box.of(new BlockPos(100, 20, 100), new BlockPos(110, 30, 110));
		reject(IllegalStateException.class, () -> EditRegionLimiter.clipToSandbox(session, requested), "strict incomplete edits rejected");
		session.setPermissionMode(mode);
		check(session.canEdit() && !session.hasCompleteBounds(), "full mode needs no selection");
		equal(requested, EditRegionLimiter.clipToSandbox(session, requested), "full mode keeps explicit request without sandbox clipping");
		check(session.allowsEditPosition(-5000, 100, 5000), "full positional predicate supports both sides of origin");
		reject(IllegalStateException.class, () -> session.createPrototypeSandbox(BlockPos.ZERO, new BlockPos(1, 1, 1)), "full has no prototype sandbox");
		session.setPermissionMode(com.tico.mineagent.sandbox.SandboxPermissionMode.STRICT);
		check(!session.canEdit() && !session.allowsEditPosition(0, 0, 0), "leaving unselected full mode does not create an origin sandbox");
		session.setBounds(BlockPos.ZERO, new BlockPos(10, 10, 10));
		session.createPrototypeSandbox(BlockPos.ZERO, new BlockPos(1, 1, 1));
		session.setPermissionMode(mode);
		check(!session.hasPrototypeSandbox() && !session.toPayload(true).complete(), "full clears prototype and hides sandbox overlay");
		equal(requested, EditRegionLimiter.clipToSandbox(session, requested), "full ignores previous selected bounds");
		session.setPermissionMode(com.tico.mineagent.sandbox.SandboxPermissionMode.STRICT);
		equal(new BlockPos(10, 10, 10), session.max(), "strict restores previous selection");
		check(EditRegionLimiter.clipToSandbox(session, requested) == null, "strict again rejects out-of-bounds edits");
		check(!session.allowsEditPosition(100, 20, 100), "strict positional clipping restored");
		var applyConfig = com.tico.mineagent.sandbox.SandboxConfigStore.class.getDeclaredMethod("applyToSession", SandboxSession.class, com.google.gson.JsonObject.class);
		applyConfig.setAccessible(true);
		var fullConfig = com.google.gson.JsonParser.parseString("{\"permission_mode\":\"full\",\"complete\":false}").getAsJsonObject();
		applyConfig.invoke(null, session, fullConfig);
		check(session.isFullAccess() && session.canEdit(), "full config loads without fake min/max");
		var strictConfig = com.google.gson.JsonParser.parseString("{\"permission_mode\":\"strict\",\"complete\":false}").getAsJsonObject();
		applyConfig.invoke(null, session, strictConfig);
		check(!session.isFullAccess() && !session.canEdit(), "saved incomplete strict config revokes full without stale bounds");
		strictConfig.add("min", com.google.gson.JsonParser.parseString("{\"x\":1,\"y\":2,\"z\":3}"));
		strictConfig.add("max", com.google.gson.JsonParser.parseString("{\"x\":4,\"y\":5,\"z\":6}"));
		strictConfig.addProperty("complete", true);
		applyConfig.invoke(null, session, strictConfig);
		check(session.canEdit() && session.allowsEditPosition(4, 5, 6) && !session.allowsEditPosition(5, 5, 6), "bounded config restores clipping");
		var cameraCommand = com.tico.mineagent.command.MineAgentCommands.class.getDeclaredMethod("orthographicCapture", String.class);
		cameraCommand.setAccessible(true);
		for (String alias : List.of("axo", "parallel", "orthographic")) {
			var dispatcher = new com.mojang.brigadier.CommandDispatcher<net.minecraft.commands.CommandSourceStack>();
			@SuppressWarnings("unchecked")
			var node = (com.mojang.brigadier.builder.LiteralArgumentBuilder<net.minecraft.commands.CommandSourceStack>) cameraCommand.invoke(null, alias);
			dispatcher.register(node);
			for (String coordinate : List.of("100,70,100", "@origin+1,2,3")) {
				var parsed = dispatcher.parse(alias + " \"" + coordinate + "\" 135 35.264 48 1024 768", null);
				check(parsed.getExceptions().isEmpty() && !parsed.getReader().canRead() && parsed.getContext().getCommand() != null, "camera command accepts quoted absolute and anchor targets: " + alias);
			}
		}
		var target = new net.minecraft.world.phys.Vec3(100, 20, -30);
		var front = com.tico.mineagent.capture.OrthographicView.cameraPosition(target, 180, 0, 16);
		check(front.distanceTo(new net.minecraft.world.phys.Vec3(100, 20, 18)) < 1e-9, "target and yaw determine parallel camera position");
		var above = com.tico.mineagent.capture.OrthographicView.cameraPosition(target, 0, 90, 16);
		check(above.distanceTo(new net.minecraft.world.phys.Vec3(100, 68, -30)) < 1e-9, "top view uses elevation without eight-view framing");
		reject(IllegalArgumentException.class, () -> com.tico.mineagent.capture.OrthographicView.cameraPosition(target, 0, 91, 16), "invalid elevation rejected");
		reject(IllegalArgumentException.class, () -> com.tico.mineagent.capture.OrthographicView.validateHeight(Double.NaN), "nonfinite view size rejected");
		var args = com.google.gson.JsonParser.parseString("{\"target\":\"100,20,-30\",\"yaw_degrees\":123,\"pitch_degrees\":27,\"view_height\":16,\"width\":800,\"height\":600}").getAsJsonObject();
		com.tico.mineagent.capture.OrthographicView.validateArguments(args);
		args.remove("target");
		reject(IllegalArgumentException.class, () -> com.tico.mineagent.capture.OrthographicView.validateArguments(args), "parallel camera never silently substitutes sandbox target");
		args.addProperty("target", "~1,0,0");
		reject(IllegalArgumentException.class, () -> com.tico.mineagent.capture.OrthographicView.validateArguments(args), "parallel camera rejects player-relative syntax");
	}

	private static void logTail() throws Exception {
		Path file = Files.createTempFile(Path.of("."), "captures-", ".jsonl");
		try {
			for (String separator : List.of("\n", "\r\n")) {
				for (boolean trailing : List.of(false, true)) {
					List<String> entries = new ArrayList<>();
					for (int i = 0; i < 300; i++) {
						entries.add(i + ": " + "建筑🌍".repeat(i % 100));
					}
					Files.writeString(file, String.join(separator, entries) + (trailing ? separator : ""), StandardCharsets.UTF_8);
					for (int limit : List.of(1, 24, 299, 300, 500)) {
						equal(entries.subList(Math.max(0, entries.size() - limit), entries.size()), FileTail.readLastLines(file, limit), "UTF-8 tail across buffer and line boundaries");
					}
				}
			}
			Files.writeString(file, "a\n\nb\n\n");
			equal(List.of("b", ""), FileTail.readLastLines(file, 2), "blank lines preserved");
			Files.writeString(file, "");
			equal(List.of(), FileTail.readLastLines(file, 24), "empty index");
			equal(List.of(), FileTail.readLastLines(file, 0), "zero limit");
		} finally {
			Files.deleteIfExists(file);
		}
	}

	private static void modelFallback() throws Exception {
		var onlineResult = AgentModelCatalog.class.getDeclaredMethod("onlineResult", String.class, List.class);
		onlineResult.setAccessible(true);
		for (String provider : List.of("openai", "claude")) {
			AgentModelCatalog.Result result = AgentModelCatalog.refresh(provider, "").get();
			equal("fallback", result.source(), "missing key must not claim online data");
			equal(AgentModelCatalog.defaults(provider), result.models(), "one shared fallback catalog");
			AgentModelCatalog.Result empty = (AgentModelCatalog.Result) onlineResult.invoke(null, provider, List.of());
			equal("fallback", empty.source(), "empty provider model list must be labeled fallback");
			check(!empty.models().isEmpty() && !empty.message().isBlank(), "empty provider list remains usable with an explanation");
			AgentModelCatalog.Result online = (AgentModelCatalog.Result) onlineResult.invoke(null, provider, List.of("model-b", "model-a", "model-b"));
			equal(List.of("model-b", "model-a"), online.models(), "provider model ordering survives deduplication");
			equal("online", online.source(), "real model list remains online");
		}
	}

	private static void sequences() throws Exception {

		var sequence = StructureSequenceOptimizer.optimize(List.of("Facade=[Bay,Bay,Gap]", "Bay=[Column,Window]"), List.of("Bay=5", "Column=1", "Gap=2"), "Facade", 3, 20);
		check(sequence.get("complete_search").getAsBoolean(), "small sequence search completes");
		equal(1, sequence.get("result_count").getAsInt(), "nested sequence has one solution");
		reject(IllegalArgumentException.class, () -> StructureSequenceOptimizer.optimize(List.of("A=[B]", "B=[A]"), List.of(), "A", 1, 10), "sequence cycles rejected");
		List<String> explosive = new ArrayList<>();
		for (int i = 0; i < 6; i++) {
			explosive.add("N" + i + "=[N" + (i + 1) + "*4096]");
		}
		reject(ArithmeticException.class, () -> StructureSequenceOptimizer.optimize(explosive, List.of(), "N0", 1, 10), "nested coefficient overflow cannot produce bogus lengths");
		var unsatisfiable = StructureSequenceOptimizer.optimize(List.of("Root=[A*2,B*2,C*2,D*2,E*2,F*2,G*2,H*2]"), List.of("Root=321"), "Root", 1, 40);
		check(!unsatisfiable.get("complete_search").getAsBoolean(), "infeasible search with no leaves still has a work limit");
		check(unsatisfiable.get("visited_search_nodes").getAsInt() <= 1_000_001, "search work stays bounded");
		check(!unsatisfiable.getAsJsonArray("warnings").isEmpty(), "incomplete search is reported");
	}

	private static void batchPolicy() throws Exception {
		Map<String, AgentTool> tools = new HashMap<>();
		for (String name : List.of("mineagent_set_block", "mineagent_copy", "mineagent_block_find", "mineagent_mask_define", "mineagent_orthographic_capture", "mineagent_python_execute")) {
			tools.put(name, new AgentTool(name, "test", new com.google.gson.JsonObject(), false, (context, arguments) -> AgentToolOutput.ok(new com.google.gson.JsonObject())));
		}
		check(validBatch(tools,List.of(call("mineagent_python_execute"))), "sole Python wrapper accepted");
		check(!validBatch(tools,List.of(call("mineagent_python_execute"),call("mineagent_set_block"))), "Python cannot hide operations inside another batch");
		List<AgentToolCall> calls = new ArrayList<>();
		calls.add(call("mineagent_mask_define"));
		for (int i = 0; i < 4; i++) calls.add(call("mineagent_set_block"));
		calls.add(call("mineagent_orthographic_capture"));
		check(validBatch(tools, calls), "setup is not counted and four edits plus capture is valid");
		calls.removeLast();
		check(!validBatch(tools, calls), "missing capture rejected before writes");
		calls.add(call("mineagent_copy"));
		calls.add(call("mineagent_orthographic_capture"));
		check(!validBatch(tools, calls), "copy counts toward four-operation cadence");
		calls.clear();
		for (int i = 0; i < 17; i++) calls.add(call("mineagent_block_find"));
		check(!validBatch(tools, calls), "query batch maximum enforced");
		calls.clear();
		for (int i = 0; i < 17; i++) {
			calls.add(call("mineagent_set_block"));
			calls.add(call("mineagent_orthographic_capture"));
		}
		check(!validBatch(tools, calls), "counted-operation batch maximum enforced");
	}

	private static boolean validBatch(Map<String, AgentTool> tools, List<AgentToolCall> calls) throws Exception {
		var validate = AgentRuntime.class.getDeclaredMethod("validateBatch", Map.class, List.class);
		validate.setAccessible(true);
		Object result = validate.invoke(null, tools, calls);
		var ok = result.getClass().getDeclaredMethod("ok");
		ok.setAccessible(true);
		return (boolean) ok.invoke(result);
	}

	private static AgentToolCall call(String name) {
		return new AgentToolCall(name, name, new com.google.gson.JsonObject());
	}

	private static void volumeSimilarity() {
		List<BlockVolumeSimilarity.Voxel> voxels = List.of(
				new BlockVolumeSimilarity.Voxel(0, 0, 0, "stone", null),
				new BlockVolumeSimilarity.Voxel(1, 0, 0, "glass", null),
				new BlockVolumeSimilarity.Voxel(1, 1, 2, "wood", null));
		var first = new BlockVolumeSimilarity.Volume(3, 3, 3, voxels);
		var shifted = new BlockVolumeSimilarity.Volume(8, 8, 8, voxels.stream().map(v -> new BlockVolumeSimilarity.Voxel(v.x() + 3, v.y() + 2, v.z() + 1, v.signature(), null)).toList());
		var options = new BlockVolumeSimilarity.Options(true, true, 10, 3, 256);
		var result = BlockVolumeSimilarity.compare(first, shifted, options);
		equal(1.0D, result.best().score(), "translated matching blocks align exactly");
		equal(new BlockVolumeSimilarity.Offset(-3, -2, -1), result.best().offset(), "translation recovered");
		List<BlockVolumeSimilarity.Voxel> dense = new ArrayList<>();
		for (int x = 0; x < 8; x++) for (int y = 0; y < 8; y++) for (int z = 0; z < 8; z++) {
			dense.add(new BlockVolumeSimilarity.Voxel(x, y, z, "stone", null));
		}
		var cube = new BlockVolumeSimilarity.Volume(8, 8, 8, dense);
		var sampled = BlockVolumeSimilarity.compare(cube, cube, new BlockVolumeSimilarity.Options(false, false, 0, 1, 1));
		equal(1.0D, sampled.best().score(), "dense identical structures match");
		check(sampled.votePairs() <= 65_536, "actual sampled pairs obey the signature work limit");
		check(sampled.votePairs() < (long) dense.size() * dense.size(), "reported work is sampled rather than theoretical");
	}

	private static void check(boolean condition, String label) {
		checks++;
		if (!condition) {
			throw new AssertionError(label);
		}
	}

	private static void equal(Object expected, Object actual, String label) {
		check(expected.equals(actual), label + ": expected " + expected + ", got " + actual);
	}

	private static void reject(Class<? extends Throwable> type, CheckedAction action, String label) throws Exception {
		try {
			action.run();
		} catch (Throwable exception) {
			check(type.isInstance(exception), label + ": unexpected " + exception);
			return;
		}
		throw new AssertionError(label + ": expected " + type.getSimpleName());
	}

	@FunctionalInterface
	private interface CheckedAction {
		void run() throws Exception;
	}
}
