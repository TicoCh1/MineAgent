package com.tico.mineagent.agent;

import com.google.gson.JsonObject;
import java.util.concurrent.CompletableFuture;

/** A deferred output is completed by server-tick work, never by blocking the server thread. */
public record AgentToolOutput(boolean ok, JsonObject content, CompletableFuture<AgentToolOutput> completion) {
	public AgentToolOutput(boolean ok, JsonObject content) {
		this(ok, content, null);
	}

	public static AgentToolOutput deferred(CompletableFuture<AgentToolOutput> completion) {
		return new AgentToolOutput(false, new JsonObject(), java.util.Objects.requireNonNull(completion));
	}

	/** Cancellation must reach the edit job; CompletableFuture.thenApply alone does not do that. */
	public static <T> AgentToolOutput deferred(CompletableFuture<T> source, OutputMapper<T> mapper) {
		CompletableFuture<AgentToolOutput> output = new CompletableFuture<>();
		output.whenComplete((value, failure) -> { if (output.isCancelled()) source.cancel(false); });
		source.whenComplete((value, failure) -> {
			if (failure != null) { output.completeExceptionally(failure); return; }
			if (output.isDone()) return;
			try { output.complete(mapper.map(value)); }
			catch (Exception exception) { output.completeExceptionally(exception); }
		});
		return deferred(output);
	}

	@FunctionalInterface
	public interface OutputMapper<T> { AgentToolOutput map(T result) throws Exception; }
	public static AgentToolOutput ok(JsonObject content) {
		return new AgentToolOutput(true, content);
	}

	public static AgentToolOutput error(String message) {
		JsonObject content = new JsonObject();
		content.addProperty("error", message == null || message.isBlank()
				? "Tool failed without a diagnostic message." : message);
		return new AgentToolOutput(false, content);
	}
}
