package com.tico.mineagent.util;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;

/** Queued world work must not outlive the request or run that scheduled it. */
public final class ServerTasks {
	private ServerTasks() {
	}

	public static void dispatch(Executor executor, CompletableFuture<?> result, BooleanSupplier cancelled, Runnable action) {
		executor.execute(() -> {
			if (result.isDone() || cancelled.getAsBoolean()) {
				result.cancel(false);
				return;
			}
			try {
				action.run();
			} catch (Exception exception) {
				result.completeExceptionally(exception);
			}
		});
	}

	public static <T> T await(Future<T> result, long seconds) throws InterruptedException, ExecutionException, TimeoutException {
		try {
			return result.get(seconds, TimeUnit.SECONDS);
		} catch (InterruptedException exception) {
			result.cancel(true);
			Thread.currentThread().interrupt();
			throw exception;
		} catch (TimeoutException exception) {
			result.cancel(true);
			throw exception;
		}
	}
}
