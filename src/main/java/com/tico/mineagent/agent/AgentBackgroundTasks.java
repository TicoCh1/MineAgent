package com.tico.mineagent.agent;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Bounded pure CPU planning only. Callers snapshot registry/shape data on the server thread first. */
public final class AgentBackgroundTasks {
    private static final ThreadPoolExecutor POOL = new ThreadPoolExecutor(2, 2, 30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(16), runnable -> {
                Thread thread = new Thread(runnable, "MineAgent geometry planning"); thread.setDaemon(true); return thread;
            });
    static { POOL.allowCoreThreadTimeOut(true); }
    private AgentBackgroundTasks() { }

    public static <T> CompletableFuture<T> submit(Callable<T> action) {
        CompletableFuture<T> result = new CompletableFuture<>();
        AtomicReference<Future<?>> task = new AtomicReference<>();
        result.whenComplete((value, failure) -> {
            if (result.isCancelled() && task.get() != null) task.get().cancel(true);
        });
        try {
            task.set(POOL.submit(() -> {
                if (result.isDone()) return;
                try { result.complete(action.call()); }
                catch (Exception exception) { result.completeExceptionally(exception); }
            }));
            if (result.isCancelled()) task.get().cancel(true);
        } catch (java.util.concurrent.RejectedExecutionException exception) {
            result.completeExceptionally(new IllegalStateException("Geometry planning queue is full; retry after existing jobs finish."));
        }
        return result;
    }
}
