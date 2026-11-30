package com.tico.mineagent.scheduler;

import java.util.IdentityHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

import com.tico.mineagent.permission.MineAgentPermissions;
import com.tico.mineagent.sandbox.SandboxSession;
import com.tico.mineagent.server.ServerAgentRouter;

/** Shared integrated/dedicated server budget; never dispatches world work to a worker. */
public final class ServerEditScheduler {
    public static final int MAX_STEPS_PER_TICK = 2048;
    public static final long MAX_NANOS_PER_TICK = 4_000_000L;
    private static final Map<MinecraftServer, TickWorkQueue> QUEUES = new IdentityHashMap<>();
    private static final Map<MinecraftServer, List<Reservation>> RESERVATIONS = new IdentityHashMap<>();
    private static final ThreadLocal<Boolean> IN_SCHEDULED_WORK = ThreadLocal.withInitial(() -> false);
    private static boolean registered;

    private ServerEditScheduler() { }

    public static void register() {
        if (registered) return;
        registered = true;
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            TickWorkQueue queue = QUEUES.get(server);
            if (queue != null) {
                IN_SCHEDULED_WORK.set(true);
                try { queue.tick(MAX_STEPS_PER_TICK, MAX_NANOS_PER_TICK); }
                finally { IN_SCHEDULED_WORK.remove(); }
            }
        });
    }

    public static <T> CompletableFuture<T> submit(ServerPlayer owner, ServerLevel level, SandboxSession sandbox, TickWorkQueue.Factory<T> factory) {
        MinecraftServer server = level.getServer();
        requireServerThread(server);
        Boundary boundary = Boundary.capture(sandbox);
        long routingRevision = ServerAgentRouter.revision(owner.getUUID());
        Reservation reservation = new Reservation(level, boundary);
        List<Reservation> reservations = RESERVATIONS.computeIfAbsent(server, ignored -> new ArrayList<>());
        reservations.add(reservation);
        CompletableFuture<T> result = QUEUES.computeIfAbsent(server, ignored -> new TickWorkQueue(32, 4)).submit(owner.getUUID(),
                () -> server.getPlayerList().getPlayer(owner.getUUID()) == owner && owner.level() == level
                        && MineAgentPermissions.canBuild(owner) && (!sandbox.isFullAccess() || MineAgentPermissions.canUseFullAccess(owner))
                        && ServerAgentRouter.revision(owner.getUUID()) == routingRevision && boundary.matches(sandbox), factory,
                () -> reservations.remove(reservation));
        if (result.isCompletedExceptionally()) reservations.remove(reservation);
        return result;
    }

    public static boolean isBusy(MinecraftServer server, UUID owner) {
        requireServerThread(server);
        TickWorkQueue queue = QUEUES.get(server);
        return queue != null && queue.hasOwner(owner);
    }

    public static boolean isDimensionBusy(ServerLevel level) {
        requireServerThread(level.getServer());
        return RESERVATIONS.getOrDefault(level.getServer(), List.of()).stream().anyMatch(reservation -> reservation.level == level);
    }

    /** Legacy synchronous MineAgent writes must not enter an asynchronous job's reservation. */
    public static void requireSynchronousWriteAllowed(ServerLevel level, SandboxSession sandbox) {
        requireServerThread(level.getServer());
        if (IN_SCHEDULED_WORK.get()) return;
        Boundary requested = Boundary.capture(sandbox);
        for (Reservation reservation : RESERVATIONS.getOrDefault(level.getServer(), List.of())) {
            if (reservation.level == level && reservation.boundary.overlaps(requested)) {
                throw new IllegalStateException("A queued/running MineAgent edit reserves this edit boundary. Wait for it to finish or stop its owner before a synchronous edit.");
            }
        }
    }

    public static void requireSynchronousHistoryAllowed(ServerLevel level, BlockPos min, BlockPos max) {
        requireServerThread(level.getServer());
        if (IN_SCHEDULED_WORK.get()) return;
        Boundary requested = new Boundary(null, false, min, max, false, "");
        for (Reservation reservation : RESERVATIONS.getOrDefault(level.getServer(), List.of())) {
            if (reservation.level == level && reservation.boundary.overlaps(requested)) {
                throw new IllegalStateException("A queued/running MineAgent edit reserves this history region. Wait for it to finish before replaying history.");
            }
        }
    }

    public static void cancelOwner(MinecraftServer server, UUID owner) {
        requireServerThread(server);
        TickWorkQueue queue = QUEUES.get(server);
        if (queue != null) queue.cancelOwner(owner);
    }

    public static void stop(MinecraftServer server) {
        requireServerThread(server);
        TickWorkQueue queue = QUEUES.remove(server);
        if (queue != null) queue.stop();
        RESERVATIONS.remove(server);
    }

    /** Loading/generating a chunk is not a bounded block unit and must be explicit. */
    public static void requireLoaded(ServerLevel level, BlockPos pos) {
        if (!level.hasChunkAt(pos)) throw new IllegalStateException("Bulk edit reached an unloaded chunk at " + pos.toShortString()
                + ". Load the area first and retry; any committed partial changes remain in one undo record.");
    }

    private static void requireServerThread(MinecraftServer server) {
        if (!server.isSameThread()) throw new IllegalStateException("MineAgent edit scheduling requires the server thread.");
    }

    private record Reservation(ServerLevel level, Boundary boundary) { }
    private record Boundary(Object mode, boolean full, BlockPos min, BlockPos max, boolean prototype, String project) {
        static Boundary capture(SandboxSession sandbox) {
            return new Boundary(sandbox.permissionMode(), sandbox.isFullAccess(), sandbox.canEdit() && !sandbox.isFullAccess() ? sandbox.editMin().immutable() : null,
                    sandbox.canEdit() && !sandbox.isFullAccess() ? sandbox.editMax().immutable() : null, sandbox.hasPrototypeSandbox(), sandbox.activeProjectId());
        }
        boolean matches(SandboxSession sandbox) { return equals(capture(sandbox)); }
        boolean overlaps(Boundary other) {
            if (full || other.full) return true;
            if (min == null || max == null || other.min == null || other.max == null) return false;
            return min.getX() <= other.max.getX() && max.getX() >= other.min.getX()
                    && min.getY() <= other.max.getY() && max.getY() >= other.min.getY()
                    && min.getZ() <= other.max.getZ() && max.getZ() >= other.min.getZ();
        }
    }
}
