package com.tico.mineagent.scheduler;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CancellationException;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

/**
 * Bounded, single-threaded continuation queue. Jobs never interleave their writes;
 * owners take turns at job boundaries, and each tick has one shared work budget.
 * FAWE's QueueHandler is an architectural reference for bounded tick submission;
 * this implementation intentionally keeps vanilla world access on its owning thread.
 */
public final class TickWorkQueue {
    public interface Work<T> {
        /** Performs at most one bounded unit; true means all phases are complete. */
        boolean step() throws Exception;
        T finish() throws Exception;
        /** Preserve a single undo record for any writes already committed. */
        default void abort(Throwable cause) { }
    }

    @FunctionalInterface
    public interface Factory<T> { Work<T> create() throws Exception; }

    private final int maxJobs;
    private final int maxJobsPerOwner;
    private final LongSupplier clock;
    private final Map<UUID, ArrayDeque<Job<?>>> pending = new HashMap<>();
    private final ArrayDeque<UUID> owners = new ArrayDeque<>();
    private final Map<UUID, Integer> counts = new HashMap<>();
    private Job<?> active;
    private int size;
    private boolean stopped;

    public TickWorkQueue(int maxJobs, int maxJobsPerOwner) {
        this(maxJobs, maxJobsPerOwner, System::nanoTime);
    }

    public TickWorkQueue(int maxJobs, int maxJobsPerOwner, LongSupplier clock) {
        if (maxJobs < 1 || maxJobsPerOwner < 1) throw new IllegalArgumentException("Queue limits must be positive.");
        this.maxJobs = maxJobs;
        this.maxJobsPerOwner = maxJobsPerOwner;
        this.clock = clock;
    }

    public <T> CompletableFuture<T> submit(UUID owner, BooleanSupplier valid, Factory<T> factory) {
        return submit(owner, valid, factory, () -> { });
    }

    public <T> CompletableFuture<T> submit(UUID owner, BooleanSupplier valid, Factory<T> factory, Runnable released) {
        if (stopped || size >= maxJobs || counts.getOrDefault(owner, 0) >= maxJobsPerOwner) {
            return CompletableFuture.failedFuture(new RejectedExecutionException("MineAgent edit queue is full or stopped. Retry after the active operation finishes."));
        }
        Job<T> job = new Job<>(owner, valid, factory, released);
        pending.computeIfAbsent(owner, key -> { owners.addLast(key); return new ArrayDeque<>(); }).addLast(job);
        counts.merge(owner, 1, Integer::sum);
        size++;
        return job.result;
    }

    public int size() { return size; }
    public boolean hasOwner(UUID owner) { return counts.containsKey(owner); }

    public int tick(int maxSteps, long budgetNanos) {
        if (maxSteps < 1 || budgetNanos < 1 || stopped) return 0;
        long start = clock.getAsLong();
        int steps = 0;
        while (steps < maxSteps && clock.getAsLong() - start < budgetNanos) {
            if (active == null) active = next();
            if (active == null) break;
            try {
                if (active.result.isCancelled() || !active.valid.getAsBoolean()) {
                    endActive(new CancellationException("MineAgent edit stopped because its owner, permission, routing, or sandbox changed. Already committed changes remain in one undo record."));
                    continue;
                }
                if (active.work == null) active.create();
                steps++;
                if (active.work.step()) {
                    Job<?> finished = active;
                    endActive(null);
                    // Complete after removing the active job: completion callbacks may
                    // submit or cancel jobs reentrantly on this same server thread.
                    finished.complete();
                }
            } catch (Exception exception) {
                if (active != null) endActive(exception);
            }
        }
        return steps;
    }

    public void cancelOwner(UUID owner) {
        if (active != null && active.owner.equals(owner)) endActive(new CancellationException("MineAgent owner stopped; partial changes remain undoable."));
        ArrayDeque<Job<?>> queue = pending.remove(owner);
        owners.remove(owner);
        if (queue != null) for (Job<?> job : queue) discard(job, new CancellationException("MineAgent owner stopped before this edit began."));
    }

    public void stop() {
        stopped = true;
        if (active != null) endActive(new CancellationException("Minecraft server is stopping; partial changes remain undoable until the session closes."));
        List<Job<?>> drained = new ArrayList<>();
        for (ArrayDeque<Job<?>> queue : pending.values()) drained.addAll(queue);
        pending.clear();
        owners.clear();
        for (Job<?> job : drained) discard(job, new CancellationException("Minecraft server is stopping."));
    }

    private Job<?> next() {
        UUID owner = owners.pollFirst();
        if (owner == null) return null;
        ArrayDeque<Job<?>> queue = pending.get(owner);
        Job<?> job = queue.removeFirst();
        if (queue.isEmpty()) pending.remove(owner); else owners.addLast(owner);
        return job;
    }

    private void endActive(Throwable cause) {
        Job<?> previous = active;
        active = null;
        discard(previous, cause);
    }

    private void discard(Job<?> job, Throwable cause) {
        if (cause != null) {
            if (job.work != null) {
                try { job.work.abort(cause); }
                catch (RuntimeException failure) { cause.addSuppressed(failure); }
            }
            job.result.completeExceptionally(cause);
        }
        size--;
        counts.compute(job.owner, (owner, count) -> count == null || count <= 1 ? null : count - 1);
        job.released.run();
    }

    private static final class Job<T> {
        private final UUID owner;
        private final BooleanSupplier valid;
        private final Factory<T> factory;
        private final Runnable released;
        private final CompletableFuture<T> result = new CompletableFuture<>();
        private Work<T> work;
        private Job(UUID owner, BooleanSupplier valid, Factory<T> factory, Runnable released) { this.owner = owner; this.valid = valid; this.factory = factory; this.released = released; }
        private void create() throws Exception { work = factory.create(); }
        private void complete() {
            try { result.complete(work.finish()); }
            catch (Exception exception) {
                try { work.abort(exception); } catch (RuntimeException failure) { exception.addSuppressed(failure); }
                result.completeExceptionally(exception);
            }
        }
    }
}
