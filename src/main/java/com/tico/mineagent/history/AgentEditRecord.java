package com.tico.mineagent.history;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

import com.tico.mineagent.geometry.GeometryEditResult;
import com.tico.mineagent.geometry.EditRegionLimiter;
import com.tico.mineagent.sandbox.SandboxSession;
import com.tico.mineagent.scheduler.ServerEditScheduler;
import com.tico.mineagent.scheduler.TickWorkQueue;

public record AgentEditRecord(String label, List<AgentBlockChange> changes, BlockPos affectedMin, BlockPos affectedMax, String dimension) {
	public AgentEditRecord {
		changes = List.copyOf(changes);
		affectedMin = affectedMin.immutable();
		affectedMax = affectedMax.immutable();
	}

	public boolean empty() {
		return changes.isEmpty();
	}

	public CompletableFuture<GeometryEditResult> undoAsync(ServerPlayer owner, SandboxSession sandbox) {
		return applyAsync(owner, sandbox, true);
	}

	public CompletableFuture<GeometryEditResult> redoAsync(ServerPlayer owner, SandboxSession sandbox) {
		return applyAsync(owner, sandbox, false);
	}

	private CompletableFuture<GeometryEditResult> applyAsync(ServerPlayer owner, SandboxSession sandbox, boolean undo) {
		ServerLevel level = (ServerLevel) owner.level();
		requireDimension(level);
		// A transform can touch both a full source and a disjoint target region.
		if (changes.size() > EditRegionLimiter.MAX_TRAVERSAL_BLOCKS * 2L) throw new IllegalStateException("History record exceeds the bounded replay budget.");
		if (!sandbox.allowsEditPosition(affectedMin.getX(), affectedMin.getY(), affectedMin.getZ())
				|| !sandbox.allowsEditPosition(affectedMax.getX(), affectedMax.getY(), affectedMax.getZ())) {
			throw new IllegalStateException("History record is outside the active edit boundary; restore its sandbox before retrying.");
		}
		return ServerEditScheduler.submit(owner, level, sandbox, () -> new TickWorkQueue.Work<>() {
			int index, changed, unchanged, conflicts;
			public boolean step() {
				if (index == changes.size()) return true;
				AgentBlockChange change = changes.get(undo ? changes.size() - 1 - index++ : index++);
				ServerEditScheduler.requireLoaded(level, change.before().pos());
				// MineAgent diverges deliberately from force-overwrite history: another player or
				// agent owns any block whose current data no longer matches our expected state.
				if (!(undo ? change.currentMatchesAfter(level) : change.currentMatchesBefore(level))) { conflicts++; return false; }
				if (undo ? change.undo(level) : change.redo(level)) changed++; else unchanged++;
				return false;
			}
			public GeometryEditResult finish() {
				List<String> warnings = conflicts == 0 ? List.of() : List.of((undo ? "Undo" : "Redo") + " skipped " + conflicts
						+ " block change(s) whose current data differed from the expected history state; another player/agent edit was retained.");
				return new GeometryEditResult(changes.size(), changed, unchanged, 0, 0, conflicts, changed > 0, affectedMin, affectedMax, warnings);
			}
		});
	}

	public GeometryEditResult undo(ServerLevel level) {
		requireServerThread(level);
		ServerEditScheduler.requireSynchronousHistoryAllowed(level, affectedMin, affectedMax);
		requireDimension(level);
		List<String> warnings = new ArrayList<>();
		int changed = 0;
		int unchanged = 0;
		int conflicts = 0;
		for (int i = changes.size() - 1; i >= 0; i--) {
			AgentBlockChange change = changes.get(i);
			if (!change.currentMatchesAfter(level)) {
				conflicts++;
				continue;
			}
			if (change.undo(level)) {
				changed++;
			} else {
				unchanged++;
			}
		}
		if (conflicts > 0) {
			warnings.add("Undo skipped " + conflicts + " block(s) changed after the original MineAgent edit; their current state was retained.");
		}
		return result(changed, unchanged, conflicts, warnings);
	}

	public GeometryEditResult redo(ServerLevel level) {
		requireServerThread(level);
		ServerEditScheduler.requireSynchronousHistoryAllowed(level, affectedMin, affectedMax);
		requireDimension(level);
		List<String> warnings = new ArrayList<>();
		int changed = 0;
		int unchanged = 0;
		int conflicts = 0;
		for (AgentBlockChange change : changes) {
			if (!change.currentMatchesBefore(level)) {
				conflicts++;
				continue;
			}
			if (change.redo(level)) {
				changed++;
			} else {
				unchanged++;
			}
		}
		if (conflicts > 0) {
			warnings.add("Redo skipped " + conflicts + " block(s) changed since undo; their current state was retained.");
		}
		return result(changed, unchanged, conflicts, warnings);
	}

	private static void requireServerThread(ServerLevel level) {
		if (!level.getServer().isSameThread()) throw new IllegalStateException("History writes require the server thread.");
	}

	private void requireDimension(ServerLevel level) {
		if (dimension == null || !dimension.equals(level.dimension().location().toString())) {
			throw new IllegalStateException("History record belongs to dimension " + dimension + "; return to that dimension before replaying it. No blocks were changed.");
		}
	}

	private GeometryEditResult result(int changed, int unchanged, int conflicts, List<String> warnings) {
		return new GeometryEditResult(
				changes.size(),
				changed,
				unchanged,
				0,
				0,
				conflicts,
				changed > 0,
				affectedMin,
				affectedMax,
				warnings);
	}
}
