package com.tico.mineagent;

import com.tico.mineagent.scheduler.TickWorkQueue;
import com.tico.mineagent.scheduler.BlockBoxCursor;
import net.minecraft.core.BlockPos;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/** Tests real continuation/cancellation behavior without a Minecraft world. */
final class EditSchedulingRegressionTests {
    private static int checks;
    static int run() {
        checks = 0;
        UUID a = new UUID(0, 1), b = new UUID(0, 2);
        List<String> writes = new ArrayList<>();
        TickWorkQueue queue = new TickWorkQueue(8, 4, () -> 0);
        var first = queue.submit(a, () -> true, () -> work("a1", 5, writes, null));
        var second = queue.submit(b, () -> true, () -> work("b1", 1, writes, null));
        queue.submit(a, () -> true, () -> work("a2", 1, writes, null));
        check(queue.tick(2, 1) == 2 && !first.isDone() && writes.equals(List.of("a1", "a1")), "step budget yields an unfinished operation");
        queue.tick(2, 1);
        check(!second.isDone() && writes.size() == 4, "another owner's writes cannot interleave one operation");
        queue.tick(20, 1);
        check(writes.equals(List.of("a1", "a1", "a1", "a1", "a1", "b1", "a2")), "owners alternate at operation boundaries");
        check(queue.size() == 0 && first.join() == 5 && second.join() == 1, "results finish exactly once");

        AtomicLong clock = new AtomicLong();
        TickWorkQueue timed = new TickWorkQueue(8, 4, clock::getAndIncrement);
        List<String> timedWrites = new ArrayList<>();
        timed.submit(a, () -> true, () -> work("time", 10, timedWrites, null));
        check(timed.tick(100, 3) == 2 && timedWrites.size() == 2, "wall-time budget shared by all steps");

        AtomicInteger historyRecords = new AtomicInteger();
        List<String> partial = new ArrayList<>();
        TickWorkQueue cancellation = new TickWorkQueue(4, 2, () -> 0);
        var cancelled = cancellation.submit(a, () -> true, () -> work("partial", 8, partial, historyRecords));
        cancellation.tick(2, 1); cancelled.cancel(false); cancellation.tick(20, 1);
        check(partial.size() == 2 && historyRecords.get() == 1 && cancellation.size() == 0, "cancellation stops later writes and finalizes partial history once");
        AtomicBoolean allowed = new AtomicBoolean(true);
        var revoked = cancellation.submit(a, allowed::get, () -> work("revoked", 8, partial, historyRecords));
        cancellation.tick(1, 1); allowed.set(false); cancellation.tick(20, 1);
        check(revoked.isCompletedExceptionally() && partial.size() == 3 && historyRecords.get() == 2, "permission/boundary invalidation stops after committed prefix");
        AtomicInteger created = new AtomicInteger();
        var stale = cancellation.submit(b, () -> false, () -> { created.incrementAndGet(); return work("stale", 1, partial, historyRecords); });
        cancellation.tick(20, 1);
        check(stale.isCompletedExceptionally() && created.get() == 0, "invalid queued work never snapshots or writes a world");

        TickWorkQueue limited = new TickWorkQueue(3, 2, () -> 0);
        limited.submit(a, () -> true, () -> work("one", 10, partial, historyRecords));
        limited.submit(a, () -> true, () -> work("two", 10, partial, historyRecords));
        check(limited.submit(a, () -> true, () -> work("three", 10, partial, historyRecords)).isCompletedExceptionally(), "per-owner backpressure");
        limited.submit(b, () -> true, () -> work("four", 10, partial, historyRecords));
        check(limited.submit(new UUID(0, 3), () -> true, () -> work("five", 10, partial, historyRecords)).isCompletedExceptionally(), "server-wide backpressure");
        limited.tick(1, 1); limited.cancelOwner(a);
        check(limited.size() == 1 && historyRecords.get() == 3, "owner stop aborts one active job and removes its queued jobs");
        limited.stop();
        check(limited.size() == 0 && limited.submit(b, () -> true, () -> work("late", 1, partial, null)).isCompletedExceptionally(), "server stop drains and rejects future jobs");

        TickWorkQueue failure = new TickWorkQueue(4, 2, () -> 0);
        var broken = failure.submit(a, () -> true, () -> new TickWorkQueue.Work<Integer>() {
            public boolean step() { throw new IllegalStateException("simulated placement failure"); }
            public Integer finish() { throw new AssertionError("failed job must not finish"); }
            public void abort(Throwable cause) { historyRecords.incrementAndGet(); }
        });
        var afterFailure = failure.submit(b, () -> true, () -> work("survived", 1, partial, null));
        failure.tick(20, 1);
        check(broken.isCompletedExceptionally() && afterFailure.join() == 1 && failure.size() == 0, "failed edit does not strand other owners");
        var reentrant = failure.submit(a, () -> true, () -> work("callback", 1, partial, null));
        reentrant.whenComplete((value, error) -> failure.cancelOwner(a)); failure.tick(20, 1);
        check(failure.size() == 0, "completion callback cancellation does not double-remove active work");

        AtomicInteger released = new AtomicInteger();
        var reserved = failure.submit(a, () -> true, () -> work("reserved", 5, partial, historyRecords), released::incrementAndGet);
        failure.tick(1, 1); reserved.cancel(false);
        check(released.get() == 0 && failure.hasOwner(a), "future cancellation retains the reservation until server-thread cleanup");
        failure.tick(20, 1);
        check(released.get() == 1 && !failure.hasOwner(a), "partial history cleanup releases the reservation exactly once");
        var invalidGuard = failure.submit(a, () -> { throw new IllegalStateException("revoked guard"); }, () -> work("invalid", 1, partial, null));
        failure.tick(20, 1);
        check(invalidGuard.isCompletedExceptionally() && failure.size() == 0, "guard failure cannot crash or strand the tick queue");

        BlockBoxCursor cursor = new BlockBoxCursor(new BlockPos(1, 2, 3), new BlockPos(2, 3, 4));
        List<BlockPos> positions = new ArrayList<>(); cursor.forEachRemaining(positions::add);
        check(positions.size() == 8 && positions.get(0).equals(new BlockPos(1,2,3))
                && positions.get(1).equals(new BlockPos(2,2,3)) && positions.get(2).equals(new BlockPos(1,2,4))
                && positions.get(7).equals(new BlockPos(2,3,4)), "lazy traversal preserves Y/Z/X order");
        BlockBoxCursor endpoint = new BlockBoxCursor(new BlockPos(Integer.MAX_VALUE,0,0), new BlockPos(Integer.MAX_VALUE,0,0));
        check(endpoint.next().getX() == Integer.MAX_VALUE && !endpoint.hasNext(), "box traversal does not overflow its integer endpoint");
        return checks;
    }
    private static TickWorkQueue.Work<Integer> work(String name, int units, List<String> writes, AtomicInteger history) {
        return new TickWorkQueue.Work<>() {
            int index;
            boolean recorded;
            public boolean step() { if (index == units) return true; writes.add(name); index++; return false; }
            public Integer finish() { record(); return index; }
            public void abort(Throwable cause) { record(); }
            private void record() { if (!recorded && index > 0 && history != null) history.incrementAndGet(); recorded = true; }
        };
    }
    private static void check(boolean condition, String message) { checks++; if (!condition) throw new AssertionError(message); }
}
