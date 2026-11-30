package com.tico.mineagent.geometry;

import com.mojang.brigadier.exceptions.CommandSyntaxException;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import net.minecraft.commands.arguments.blocks.BlockInput;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

import com.tico.mineagent.geometry.mesh.MeshData;
import com.tico.mineagent.geometry.mesh.MeshData.Point;
import com.tico.mineagent.geometry.mesh.ShapeMeshes;
import com.tico.mineagent.geometry.mesh.MeshFitter;
import com.tico.mineagent.history.AgentBlockChange;
import com.tico.mineagent.history.AgentBlockSnapshot;
import com.tico.mineagent.history.AgentEditRecord;
import com.tico.mineagent.sandbox.SandboxSession;
import com.tico.mineagent.scheduler.BlockBoxCursor;
import com.tico.mineagent.scheduler.ServerEditScheduler;
import com.tico.mineagent.scheduler.TickWorkQueue;

public final class GeometryEditService {
	/** Commit a prepared plan across ticks, retaining one history record and final states. */
	public static CompletableFuture<GeometryEditResult> placeMeshAsync(ServerPlayer owner, ServerLevel level, SandboxSession sandbox,
			Map<BlockPos, BlockState> states, com.tico.mineagent.mask.AgentMask mask,
			long preSkippedSandbox, long preSkippedWorld, List<String> warnings, String label) {
		EditRegionLimiter.requireBudget(label, states.size());
		Map<BlockPos, BlockState> plan = new LinkedHashMap<>();
		states.forEach((pos, state) -> plan.put(pos.immutable(), state));
		return ServerEditScheduler.submit(owner, level, sandbox, () -> new TickWorkQueue.Work<>() {
			final EditRun run = new EditRun(level, null, sandbox, sandboxMask(sandbox), warnings, label);
			final Map<BlockPos, AgentBlockSnapshot> before = new LinkedHashMap<>();
			final List<AgentBlockChange> settled = new ArrayList<>();
			Iterator<Map.Entry<BlockPos, BlockState>> placements = plan.entrySet().iterator();
			Iterator<Map.Entry<BlockPos, AgentBlockSnapshot>> reconciliation;
			int reconciled;
			{ run.addPreSkipped(preSkippedSandbox, preSkippedWorld); }
			public boolean step() {
				if (placements.hasNext()) {
					var entry = placements.next();
					BlockPos pos = entry.getKey();
					if (sandboxMask(sandbox).test(pos) && EditRegionLimiter.insideWorld(level, pos)) {
						ServerEditScheduler.requireLoaded(level, pos);
						if (mask != null && !mask.test(level, pos)) { run.skipByMask(); return false; }
						before.put(pos, AgentBlockSnapshot.capture(level, pos));
					}
					run.placeState(pos, entry.getValue());
					return false;
				}
				if (reconciliation == null) reconciliation = before.entrySet().iterator();
				if (reconciliation.hasNext()) {
					var entry = reconciliation.next();
					ServerEditScheduler.requireLoaded(level, entry.getKey());
					AgentBlockSnapshot after = AgentBlockSnapshot.capture(level, entry.getKey());
					AgentBlockChange change = new AgentBlockChange(entry.getValue(), after);
					if (change.changed()) settled.add(change);
					if (!after.state().equals(plan.get(entry.getKey()))) reconciled++;
					return false;
				}
				return true;
			}
			public GeometryEditResult finish() {
				run.changes.clear(); run.changes.addAll(settled);
				if (reconciled > 0) warnings.add(reconciled + " planned mesh state(s) differ after neighbor updates; inspect a synchronized capture before relying on the fitted silhouette.");
				return run.result();
			}
			public void abort(Throwable cause) { run.result(); }
		});
	}

	public static CompletableFuture<GeometryEditResult> fillBoxAsync(ServerPlayer owner, ServerLevel level, SandboxSession sandbox,
			BlockInput block, BlockPos first, BlockPos second, List<String> warnings) {
		EditRegionLimiter.ClippedBox region = EditRegionLimiter.clipBox(level, sandbox, min(first, second), max(first, second), warnings, "box");
		return ServerEditScheduler.submit(owner, level, sandbox, () -> new TickWorkQueue.Work<>() {
			final EditRun run = new EditRun(level, block, sandbox, sandboxMask(sandbox), warnings, "box");
			final Iterator<BlockPos> positions = region.hasBlocks() ? new BlockBoxCursor(region.min(), region.max()) : java.util.Collections.emptyIterator();
			{ run.addPreSkipped(region.skippedOutsideSandbox(), region.skippedOutsideWorld()); }
			public boolean step() {
				if (!positions.hasNext()) return true;
				BlockPos pos = positions.next(); ServerEditScheduler.requireLoaded(level, pos); run.place(pos); return false;
			}
			public GeometryEditResult finish() { return run.result(); }
			public void abort(Throwable cause) { run.result(); }
		});
	}
	/** Apply a fully prepared mesh plan as one history record, with final-state snapshots. */
	public static GeometryEditResult placeMesh(ServerLevel level, SandboxSession sandbox,
			java.util.Map<BlockPos, BlockState> states, com.tico.mineagent.mask.AgentMask mask,
			long preSkippedSandbox, long preSkippedWorld, List<String> warnings, String label) {
		if (!level.getServer().isSameThread()) throw new IllegalStateException("Mesh writes require the server thread.");
		EditRegionLimiter.requireBudget(label, states.size());
		EditRun run = new EditRun(level, null, sandbox, sandboxMask(sandbox), warnings, label);
		run.addPreSkipped(preSkippedSandbox, preSkippedWorld);
		java.util.Map<BlockPos, AgentBlockSnapshot> before = new java.util.LinkedHashMap<>();
		for (BlockPos pos : states.keySet()) {
			if (sandboxMask(sandbox).test(pos) && EditRegionLimiter.insideWorld(level, pos)) {
				before.put(pos, AgentBlockSnapshot.capture(level, pos));
			}
		}
		for (var entry : states.entrySet()) {
			BlockPos pos = entry.getKey();
			if (before.containsKey(pos) && mask != null && !mask.test(level, pos)) run.skipByMask();
			else run.placeState(pos, entry.getValue());
		}
		// Later placements may update an earlier wall/stair. Record settled states, not intermediate templates.
		run.changes.clear();
		int reconciled = 0;
		for (var entry : before.entrySet()) {
			AgentBlockSnapshot after = AgentBlockSnapshot.capture(level, entry.getKey());
			AgentBlockChange change = new AgentBlockChange(entry.getValue(), after);
			if (change.changed()) run.changes.add(change);
			if (!level.getBlockState(entry.getKey()).equals(states.get(entry.getKey()))) reconciled++;
		}
		if (reconciled > 0) warnings.add(reconciled + " planned mesh state(s) differ after placement/masking/neighbor updates; inspect a synchronized capture before relying on the fitted silhouette.");
		return run.result();
	}
	private GeometryEditService() {
	}

	public static GeometryEditResult setBlock(ServerLevel level, SandboxSession sandbox, BlockInput block, BlockPos pos, List<String> warnings) throws CommandSyntaxException {
		EditRegionLimiter.ensureSandboxCanContain(level, sandbox, pos, pos, warnings, "set_block");
		EditRun run = new EditRun(level, block, sandbox, sandboxMask(sandbox), warnings, "set_block");
		run.place(pos);
		return run.result();
	}

	public static GeometryEditResult fillBox(ServerLevel level, SandboxSession sandbox, BlockInput block, BlockPos first, BlockPos second, List<String> warnings) throws CommandSyntaxException {
		return fillBox(level, sandbox, block, first, second, warnings, "box");
	}

	private static GeometryEditResult fillBox(ServerLevel level, SandboxSession sandbox, BlockInput block, BlockPos first, BlockPos second, List<String> warnings, String label) throws CommandSyntaxException {
		BlockPos min = min(first, second);
		BlockPos max = max(first, second);
		EditRegionLimiter.ClippedBox region = EditRegionLimiter.clipBox(level, sandbox, min, max, warnings, label);
		EditRun run = new EditRun(level, block, sandbox, sandboxMask(sandbox), warnings, label);
		run.addPreSkipped(region.skippedOutsideSandbox(), region.skippedOutsideWorld());
		if (region.hasBlocks()) {
			forEachInBox(region.min(), region.max(), run::place);
		}
		return run.result();
	}

	public static GeometryEditResult fillBoxFromOrigin(ServerLevel level, SandboxSession sandbox, BlockInput block, BlockPos origin, int sizeX, int sizeY, int sizeZ, List<String> warnings) throws CommandSyntaxException {
		BlockPos second = new BlockPos(
				endpoint(origin.getX(), sizeX, "size_x endpoint", warnings),
				endpoint(origin.getY(), sizeY, "size_y endpoint", warnings),
				endpoint(origin.getZ(), sizeZ, "size_z endpoint", warnings));
		return fillBox(level, sandbox, block, origin, second, warnings, "box_origin");
	}

	public static GeometryEditResult makeEllipsoid(ServerLevel level, SandboxSession sandbox, BlockInput block, double centerX, double centerY, double centerZ, double radiusX, double radiusY, double radiusZ, List<String> warnings) throws CommandSyntaxException {
		// Manual command coordinates retain their block-center convention. The occupancy
		// geometry now follows MoreScript, intentionally replacing the old analytic voxel test.
		var data = new ShapeMeshes.ShapeData(); data.radius = 1;
		MeshData mesh = ShapeMeshes.create("sphere", data).transform(
				new Point(centerX + .5, centerY + .5, centerZ + .5),
				new Point(radiusX + .5, radiusY + .5, radiusZ + .5), new Point(0, 0, 0));
		return placeCoarseMesh(level, sandbox, block, mesh, warnings, "ellipsoid");
	}

	public static GeometryEditResult makeEllipsoidInBox(ServerLevel level, SandboxSession sandbox, BlockInput block, BlockPos first, BlockPos second, List<String> warnings) throws CommandSyntaxException {
		BlockPos min = min(first, second);
		BlockPos max = max(first, second);
		double centerX = midpoint(min.getX(), max.getX());
		double centerY = midpoint(min.getY(), max.getY());
		double centerZ = midpoint(min.getZ(), max.getZ());
		double radiusX = ((long) max.getX() - min.getX()) / 2.0D;
		double radiusY = ((long) max.getY() - min.getY()) / 2.0D;
		double radiusZ = ((long) max.getZ() - min.getZ()) / 2.0D;
		return makeEllipsoid(level, sandbox, block, centerX, centerY, centerZ, radiusX, radiusY, radiusZ, warnings);
	}

	public static GeometryEditResult makeCylinder(ServerLevel level, SandboxSession sandbox, BlockInput block, BlockPos center, GeometryAxisDirection axisDirection, int height, double radius, List<String> warnings) throws CommandSyntaxException {
		Direction direction = axisDirection.direction();
		Point rotation = switch (direction) {
			case EAST -> new Point(0, 0, -90);
			case WEST -> new Point(0, 0, 90);
			case SOUTH -> new Point(0, 90, 0);
			case NORTH -> new Point(0, -90, 0);
			case DOWN -> new Point(0, 0, 180);
			case UP -> new Point(0, 0, 0);
		};
		var data = new ShapeMeshes.ShapeData(); data.radius = 1; data.height = 1;
		double halfOffset = (height - 1) / 2.0;
		MeshData mesh = ShapeMeshes.create("cylinder", data).transform(
				new Point(center.getX() + .5 + direction.getStepX() * halfOffset,
						center.getY() + .5 + direction.getStepY() * halfOffset,
						center.getZ() + .5 + direction.getStepZ() * halfOffset),
				new Point(radius + .5, height, radius + .5), rotation);
		return placeCoarseMesh(level, sandbox, block, mesh, warnings, "cylinder");
	}

	/** Manual shape commands share the same bounded occupancy engine as the MCP tools. */
	private static GeometryEditResult placeCoarseMesh(ServerLevel level, SandboxSession sandbox, BlockInput block,
			MeshData mesh, List<String> warnings, String label) throws CommandSyntaxException {
		Point lo = mesh.min(), hi = mesh.max();
		BlockPos min = new BlockPos((int) Math.floor(lo.x()), (int) Math.floor(lo.y()), (int) Math.floor(lo.z()));
		BlockPos max = new BlockPos((int) Math.ceil(hi.x()) - 1, (int) Math.ceil(hi.y()) - 1, (int) Math.ceil(hi.z()) - 1);
		var region = EditRegionLimiter.clipBox(level, sandbox, min, max, warnings, label);
		EditRun run = new EditRun(level, block, sandbox, sandboxMask(sandbox), warnings, label);
		run.addPreSkipped(region.skippedOutsideSandbox(), region.skippedOutsideWorld());
		if (region.hasBlocks()) {
			var result = MeshFitter.voxelize(mesh, region.min().getX(), region.min().getY(), region.min().getZ(),
					region.max().getX(), region.max().getY(), region.max().getZ(), 0, false);
			for (var cell : result.cells()) run.place(new BlockPos(cell.x(), cell.y(), cell.z()));
		}
		return run.result();
	}

	public static GeometryEditResult makeLine(ServerLevel level, SandboxSession sandbox, BlockInput block, BlockPos first, BlockPos second, double thickness, List<String> warnings) throws CommandSyntaxException {
		EditRegionLimiter.requireBudget("line rasterization", lineStepCount(first, second));
		Set<BlockPos> positions = linePositions(first, second);
		return placePositions(level, sandbox, block, ballooned(positions, thickness), warnings, "line");
	}

	public static GeometryEditResult makeCurve(ServerLevel level, SandboxSession sandbox, BlockInput block, List<BlockPos> points, double thickness, int degree, List<String> warnings) throws CommandSyntaxException {
		if (points.size() < 3) {
			throw new IllegalArgumentException("Curve requires at least 3 points.");
		}
		if (degree < 1) {
			throw new IllegalArgumentException("Curve degree must be >= 1.");
		}
		int effectiveDegree = Math.min(degree, points.size() - 1);
		if (effectiveDegree != degree) {
			warnings.add("curve degree " + degree + " exceeded available points and was reduced to " + effectiveDegree + ".");
		}
		double length = Math.max(1.0D, polylineLength(points));
		long sampleCount = Math.max(1L, (long) Math.ceil(length * 10.0D));
		EditRegionLimiter.requireBudget("curve sampling", sampleCount);
		long workPerSample = effectiveDegree == 3 ? 1L : EditRegionLimiter.saturatedMultiply(effectiveDegree + 1L, effectiveDegree + 1L);
		EditRegionLimiter.requireBudget("curve interpolation", EditRegionLimiter.saturatedMultiply(sampleCount + 1L, workPerSample));
		int samples = (int) sampleCount;

		List<Vec3> nodes = centered(points);
		Set<BlockPos> positions = new HashSet<>();
		for (int i = 0; i <= samples; i++) {
			double u = (points.size() - 1) * (i / (double) samples);
			Vec3 point = effectiveDegree == 3 ? cubicPosition(nodes, u) : polynomialPosition(nodes, u, effectiveDegree);
			positions.add(toBlockPos(point));
		}
		return placePositions(level, sandbox, block, ballooned(positions, thickness), warnings, "curve");
	}

	private static GeometryEditResult placePositions(ServerLevel level, SandboxSession sandbox, BlockInput block, Set<BlockPos> positions, List<String> warnings, String label) throws CommandSyntaxException {
		EditRegionLimiter.Box bounds = boundsOf(positions);
		if (bounds != null) {
			EditRegionLimiter.ensureSandboxCanContain(level, sandbox, bounds.min(), bounds.max(), warnings, label);
		}
		EditRun run = new EditRun(level, block, sandbox, sandboxMask(sandbox), warnings, label);
		for (BlockPos pos : positions) {
			run.place(pos);
		}
		return run.result();
	}

	private static Set<BlockPos> linePositions(BlockPos first, BlockPos second) {
		Set<BlockPos> positions = new HashSet<>();
		int x1 = first.getX();
		int y1 = first.getY();
		int z1 = first.getZ();
		int x2 = second.getX();
		int y2 = second.getY();
		int z2 = second.getZ();
		int dx = Math.abs(x2 - x1);
		int dy = Math.abs(y2 - y1);
		int dz = Math.abs(z2 - z1);
		if (dx + dy + dz == 0) {
			positions.add(first);
			return positions;
		}

		int dMax = Math.max(Math.max(dx, dy), dz);
		if (dMax == dx) {
			for (int step = 0; step <= dx; step++) {
				int x = x1 + step * sign(x2 - x1);
				int y = (int) Math.round(y1 + step * (dy / (double) dx) * sign(y2 - y1));
				int z = (int) Math.round(z1 + step * (dz / (double) dx) * sign(z2 - z1));
				positions.add(new BlockPos(x, y, z));
			}
		} else if (dMax == dy) {
			for (int step = 0; step <= dy; step++) {
				int y = y1 + step * sign(y2 - y1);
				int x = (int) Math.round(x1 + step * (dx / (double) dy) * sign(x2 - x1));
				int z = (int) Math.round(z1 + step * (dz / (double) dy) * sign(z2 - z1));
				positions.add(new BlockPos(x, y, z));
			}
		} else {
			for (int step = 0; step <= dz; step++) {
				int z = z1 + step * sign(z2 - z1);
				int y = (int) Math.round(y1 + step * (dy / (double) dz) * sign(y2 - y1));
				int x = (int) Math.round(x1 + step * (dx / (double) dz) * sign(x2 - x1));
				positions.add(new BlockPos(x, y, z));
			}
		}
		return positions;
	}

	private static Set<BlockPos> ballooned(Set<BlockPos> positions, double radius) {
		if (radius == 0.0D) {
			return positions;
		}
		Set<BlockPos> result = new HashSet<>();
		int ceilRadius = (int) Math.ceil(radius);
		double radiusSquare = radius * radius;
		long diameter = ceilRadius * 2L + 1L;
		long kernelVolume = EditRegionLimiter.saturatedMultiply(EditRegionLimiter.saturatedMultiply(diameter, diameter), diameter);
		EditRegionLimiter.requireBudget("thickness expansion", EditRegionLimiter.saturatedMultiply(positions.size(), kernelVolume));
		for (BlockPos pos : positions) {
			for (long x = (long) pos.getX() - ceilRadius; x <= (long) pos.getX() + ceilRadius; x++) {
				for (long y = (long) pos.getY() - ceilRadius; y <= (long) pos.getY() + ceilRadius; y++) {
					for (long z = (long) pos.getZ() - ceilRadius; z <= (long) pos.getZ() + ceilRadius; z++) {
						if (lengthSq(x - pos.getX(), y - pos.getY(), z - pos.getZ()) <= radiusSquare) {
							if (isBlockCoordinate(x) && isBlockCoordinate(y) && isBlockCoordinate(z)) {
								result.add(new BlockPos((int) x, (int) y, (int) z));
							}
						}
					}
				}
			}
		}
		return result;
	}

	private static int sign(int value) {
		return value > 0 ? 1 : value < 0 ? -1 : 0;
	}

	private static boolean isBlockCoordinate(long value) {
		return value >= Integer.MIN_VALUE && value <= Integer.MAX_VALUE;
	}

	private static List<Vec3> centered(List<BlockPos> points) {
		List<Vec3> result = new ArrayList<>(points.size());
		for (BlockPos point : points) {
			result.add(new Vec3(point.getX() + 0.5D, point.getY() + 0.5D, point.getZ() + 0.5D));
		}
		return result;
	}

	private static double polylineLength(List<BlockPos> points) {
		double length = 0.0D;
		for (int i = 0; i < points.size() - 1; i++) {
			length += distance(points.get(i), points.get(i + 1));
		}
		return length;
	}

	private static double distance(BlockPos a, BlockPos b) {
		long dx = (long) b.getX() - a.getX();
		long dy = (long) b.getY() - a.getY();
		long dz = (long) b.getZ() - a.getZ();
		return Math.sqrt(lengthSq(dx, dy, dz));
	}

	private static Vec3 cubicPosition(List<Vec3> nodes, double u) {
		int last = nodes.size() - 1;
		if (u >= last) {
			return nodes.get(last);
		}
		int i = Math.max(0, Math.min((int) Math.floor(u), last - 1));
		double t = u - i;
		Vec3 p0 = nodes.get(Math.max(0, i - 1));
		Vec3 p1 = nodes.get(i);
		Vec3 p2 = nodes.get(Math.min(last, i + 1));
		Vec3 p3 = nodes.get(Math.min(last, i + 2));
		double t2 = t * t;
		double t3 = t2 * t;
		return new Vec3(
				0.5D * ((2.0D * p1.x()) + (-p0.x() + p2.x()) * t + (2.0D * p0.x() - 5.0D * p1.x() + 4.0D * p2.x() - p3.x()) * t2 + (-p0.x() + 3.0D * p1.x() - 3.0D * p2.x() + p3.x()) * t3),
				0.5D * ((2.0D * p1.y()) + (-p0.y() + p2.y()) * t + (2.0D * p0.y() - 5.0D * p1.y() + 4.0D * p2.y() - p3.y()) * t2 + (-p0.y() + 3.0D * p1.y() - 3.0D * p2.y() + p3.y()) * t3),
				0.5D * ((2.0D * p1.z()) + (-p0.z() + p2.z()) * t + (2.0D * p0.z() - 5.0D * p1.z() + 4.0D * p2.z() - p3.z()) * t2 + (-p0.z() + 3.0D * p1.z() - 3.0D * p2.z() + p3.z()) * t3));
	}

	private static Vec3 polynomialPosition(List<Vec3> nodes, double u, int degree) {
		int window = Math.min(degree + 1, nodes.size());
		int start = Math.max(0, Math.min((int) Math.floor(u) - degree / 2, nodes.size() - window));
		Vec3 result = new Vec3(0.0D, 0.0D, 0.0D);
		for (int i = start; i < start + window; i++) {
			double basis = 1.0D;
			for (int j = start; j < start + window; j++) {
				if (i != j) {
					basis *= (u - j) / (double) (i - j);
				}
			}
			Vec3 node = nodes.get(i);
			result = result.add(node.multiply(basis));
		}
		return result;
	}

	private static BlockPos toBlockPos(Vec3 point) {
		return new BlockPos((int) Math.floor(point.x()), (int) Math.floor(point.y()), (int) Math.floor(point.z()));
	}

	private static EditRegionLimiter.Box boundsOf(Set<BlockPos> positions) {
		if (positions.isEmpty()) {
			return null;
		}
		int minX = Integer.MAX_VALUE;
		int minY = Integer.MAX_VALUE;
		int minZ = Integer.MAX_VALUE;
		int maxX = Integer.MIN_VALUE;
		int maxY = Integer.MIN_VALUE;
		int maxZ = Integer.MIN_VALUE;
		for (BlockPos pos : positions) {
			minX = Math.min(minX, pos.getX());
			minY = Math.min(minY, pos.getY());
			minZ = Math.min(minZ, pos.getZ());
			maxX = Math.max(maxX, pos.getX());
			maxY = Math.max(maxY, pos.getY());
			maxZ = Math.max(maxZ, pos.getZ());
		}
		return new EditRegionLimiter.Box(new BlockPos(minX, minY, minZ), new BlockPos(maxX, maxY, maxZ));
	}

	private static GeometryMask sandboxMask(SandboxSession sandbox) {
		return pos -> sandbox.allowsEditPosition(pos.getX(), pos.getY(), pos.getZ());
	}

	private static int endpointOffset(int size) {
		return size > 0 ? size - 1 : size + 1;
	}

	private static int endpoint(int origin, int size, String name, List<String> warnings) {
		return EditRegionLimiter.clampToBlockCoordinate((long) origin + endpointOffset(size), name, warnings);
	}

	private static double midpoint(int min, int max) {
		return min + (((long) max - min) / 2.0D);
	}

	private static long lineStepCount(BlockPos first, BlockPos second) {
		long dx = Math.abs((long) second.getX() - first.getX());
		long dy = Math.abs((long) second.getY() - first.getY());
		long dz = Math.abs((long) second.getZ() - first.getZ());
		return Math.max(Math.max(dx, dy), dz) + 1L;
	}

	private static void forEachInBox(BlockPos min, BlockPos max, BlockConsumer consumer) throws CommandSyntaxException {
		for (long y = min.getY(); y <= max.getY(); y++) {
			for (long z = min.getZ(); z <= max.getZ(); z++) {
				for (long x = min.getX(); x <= max.getX(); x++) {
					consumer.accept(new BlockPos((int) x, (int) y, (int) z));
				}
			}
		}
	}

	private static BlockPos min(BlockPos first, BlockPos second) {
		return new BlockPos(
				Math.min(first.getX(), second.getX()),
				Math.min(first.getY(), second.getY()),
				Math.min(first.getZ(), second.getZ()));
	}

	private static BlockPos max(BlockPos first, BlockPos second) {
		return new BlockPos(
				Math.max(first.getX(), second.getX()),
				Math.max(first.getY(), second.getY()),
				Math.max(first.getZ(), second.getZ()));
	}

	private static double lengthSq(double x, double y, double z) {
		return x * x + y * y + z * z;
	}

	private interface BlockConsumer {
		void accept(BlockPos pos) throws CommandSyntaxException;
	}

	private record Vec3(double x, double y, double z) {
		private Vec3 add(Vec3 other) {
			return new Vec3(x + other.x, y + other.y, z + other.z);
		}

		private Vec3 multiply(double scalar) {
			return new Vec3(x * scalar, y * scalar, z * scalar);
		}
	}

	private static final class EditRun {
		private final ServerLevel level;
		private final BlockInput block;
		private final SandboxSession sandbox;
		private final GeometryMask hardMask;
		private final List<String> warnings;
		private final String label;
		private final List<AgentBlockChange> changes = new ArrayList<>();
		private boolean historyRecorded;
		private long candidates;
		private int changed;
		private int unchanged;
		private long skippedOutsideSandbox;
		private long skippedOutsideWorld;
		private long skippedByMask;
		private boolean hasAffectedBounds;
		private int minX;
		private int minY;
		private int minZ;
		private int maxX;
		private int maxY;
		private int maxZ;

		private EditRun(ServerLevel level, BlockInput block, SandboxSession sandbox, GeometryMask hardMask, List<String> warnings, String label) {
			if (!level.getServer().isSameThread()) throw new IllegalStateException("World edits require the server thread.");
			ServerEditScheduler.requireSynchronousWriteAllowed(level, sandbox);
			sandbox.requirePrototypeEditSlot(label);
			this.level = level;
			this.block = block;
			this.sandbox = sandbox;
			this.hardMask = hardMask;
			this.warnings = warnings;
			this.label = label;
		}

		private void place(BlockPos pos) {
			candidates = EditRegionLimiter.saturatedAdd(candidates, 1L);
			if (!hardMask.test(pos)) {
				skippedOutsideSandbox = EditRegionLimiter.saturatedAdd(skippedOutsideSandbox, 1L);
				return;
			}
			if (!EditRegionLimiter.insideWorld(level, pos)) {
				skippedOutsideWorld = EditRegionLimiter.saturatedAdd(skippedOutsideWorld, 1L);
				return;
			}

			includeAffected(pos);
			mutate(pos, () -> block.place(level, pos, Block.UPDATE_ALL));
		}

		private void placeState(BlockPos pos, BlockState state) {
			candidates = EditRegionLimiter.saturatedAdd(candidates, 1L);
			if (!hardMask.test(pos)) {
				skippedOutsideSandbox = EditRegionLimiter.saturatedAdd(skippedOutsideSandbox, 1L);
				return;
			}
			if (!EditRegionLimiter.insideWorld(level, pos)) {
				skippedOutsideWorld = EditRegionLimiter.saturatedAdd(skippedOutsideWorld, 1L);
				return;
			}

			includeAffected(pos);
			mutate(pos, () -> level.setBlock(pos, state, Block.UPDATE_ALL));
		}

		private void mutate(BlockPos pos, java.util.function.BooleanSupplier action) {
			AgentBlockSnapshot before = AgentBlockSnapshot.capture(level, pos);
			Throwable mutationFailure = null;
			try {
				if (action.getAsBoolean()) changed++; else unchanged++;
			} catch (RuntimeException | Error exception) {
				mutationFailure = exception;
				throw exception;
			} finally {
				try {
					AgentBlockChange change = new AgentBlockChange(before, AgentBlockSnapshot.capture(level, pos));
					if (change.changed()) changes.add(change);
				} catch (RuntimeException | Error snapshotFailure) {
					if (mutationFailure == null) throw snapshotFailure;
					if (snapshotFailure != mutationFailure) mutationFailure.addSuppressed(snapshotFailure);
				}
			}
		}

		private void skipByMask() {
			candidates = EditRegionLimiter.saturatedAdd(candidates, 1L);
			skippedByMask = EditRegionLimiter.saturatedAdd(skippedByMask, 1L);
		}

		private void addPreSkipped(long outsideSandbox, long outsideWorld) {
			skippedOutsideSandbox = EditRegionLimiter.saturatedAdd(skippedOutsideSandbox, outsideSandbox);
			skippedOutsideWorld = EditRegionLimiter.saturatedAdd(skippedOutsideWorld, outsideWorld);
			candidates = EditRegionLimiter.saturatedAdd(candidates, EditRegionLimiter.saturatedAdd(outsideSandbox, outsideWorld));
		}

		private GeometryEditResult result() {
			BlockPos affectedMin = hasAffectedBounds ? new BlockPos(minX, minY, minZ) : BlockPos.ZERO;
			BlockPos affectedMax = hasAffectedBounds ? new BlockPos(maxX, maxY, maxZ) : BlockPos.ZERO;
			if (!historyRecorded && !changes.isEmpty()) {
				sandbox.recordEdit(new AgentEditRecord(label, changes, affectedMin, affectedMax, level.dimension().location().toString()));
				historyRecorded = true;
			}
			return new GeometryEditResult(candidates, changed, unchanged, skippedOutsideSandbox, skippedOutsideWorld, skippedByMask, hasAffectedBounds, affectedMin, affectedMax, List.copyOf(warnings));
		}

		private void includeAffected(BlockPos pos) {
			if (!hasAffectedBounds) {
				hasAffectedBounds = true;
				minX = maxX = pos.getX();
				minY = maxY = pos.getY();
				minZ = maxZ = pos.getZ();
				return;
			}

			minX = Math.min(minX, pos.getX());
			minY = Math.min(minY, pos.getY());
			minZ = Math.min(minZ, pos.getZ());
			maxX = Math.max(maxX, pos.getX());
			maxY = Math.max(maxY, pos.getY());
			maxZ = Math.max(maxZ, pos.getZ());
		}
	}
}
