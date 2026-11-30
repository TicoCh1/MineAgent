package com.tico.mineagent.client.capture;

import java.util.function.LongSupplier;

/** Readiness is checked between indivisible vanilla section builds, never by blocking on an async graph. */
public final class CaptureTerrainBudget {
    public static final int MAX_REBUILDS = 32;
    public static final long READINESS_MILLIS = 1000;
    private final LongSupplier clock;
    private final long start;
    private int rebuilt;

    public CaptureTerrainBudget() { this(System::nanoTime); }
    CaptureTerrainBudget(LongSupplier clock) { this.clock = clock; start = clock.getAsLong(); }

    public void beforeRebuild() {
        checkTime();
        if (rebuilt >= MAX_REBUILDS) throw incomplete("more than " + MAX_REBUILDS + " section rebuilds are required");
        rebuilt++;
    }

    public void checkTime() {
        if (clock.getAsLong() - start >= READINESS_MILLIS * 1_000_000L)
            throw incomplete("section readiness exceeded " + READINESS_MILLIS + " ms");
    }

    public int rebuilt() { return rebuilt; }

    public static IllegalStateException incomplete(String reason) {
        return new IllegalStateException("Capture terrain is incomplete: " + reason + ". Move the player closer, let loaded terrain settle, or request a smaller view.");
    }
}
