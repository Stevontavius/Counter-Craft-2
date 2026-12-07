package dev.countercraft.gun;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * A molotov / incendiary's fire, spread over the ground the way CS2's inferno spreads (from where it burst, flames
 * running along the floor, down steps and over ledges, never up a wall or through one) rather than a flat circle:
 * half-block cells of the ground reached within {@link #reach} of the burst, walking. So in the open it's a ragged
 * patch about CS2's 150 units across each way, and in a tight space it stays as tight as the space (walls end it; it
 * doesn't run on down a corridor to make up its area). Ground that's under water, or in a smoke grenade's cloud, doesn't
 * light, and the fire doesn't spread through it. The cells light from the middle out over the first second. Worked out
 * by the server when it bursts; clients get the cells (FireAreaPayload) to draw the flames where they burn.
 * APPROXIMATION: CS2's inferno spawns flame points along the ground; the reach, the ragged edge and the climb / drop
 * limits are set by eye.
 */
public final class FireArea {
	public static final double CELL = 0.5;
	/** A cell can be this much higher than the one it spreads from (a step, a slab), or this much lower (a ledge). */
	private static final double STEP_UP = 0.6;
	private static final double DROP = 2.5;
	/** The room a flame needs above the ground. */
	private static final double HEADROOM = 0.45;
	/** The fire's edge: the reach in each direction varies by this much either way (ragged, not a circle). */
	private static final double RAGGED = 0.18;
	/** Cells within this share of the reach are alight at once; the rest light over GROW_TICKS. */
	private static final double FIRST = 0.35;
	public static final int GROW_TICKS = 20;
	/** Ground this much below the burst still counts as the floor it landed on. */
	private static final double LANDED = 1.0;

	/** One cell: its column (world cell indices), the ground's height there, when it lights (ticks after the burst). */
	public record Cell(int x, int z, float y, int lightsAt) {
		public double cx() {
			return (x + 0.5) * CELL;
		}

		public double cz() {
			return (z + 0.5) * CELL;
		}
	}

	private final List<Cell> cells;
	private final boolean[] out;
	/** Column key -> its cells (a column can hold two: a floor and a roof the fire ran onto). */
	private final Map<Long, List<Integer>> columns = new HashMap<>();

	public FireArea(List<Cell> cells, boolean[] out) {
		this.cells = cells;
		this.out = out;
		for (int i = 0; i < cells.size(); i++) {
			columns.computeIfAbsent(key(cells.get(i).x(), cells.get(i).z()), k -> new ArrayList<>()).add(i);
		}
	}

	public List<Cell> cells() {
		return cells;
	}

	public boolean[] out() {
		return out;
	}

	private static long key(int x, int z) {
		return (long) x << 32 ^ (z & 0xFFFFFFFFL);
	}

	/** Cell {@code i} is burning {@code age} ticks after the burst. */
	public boolean burning(int i, int age) {
		return !out[i] && age >= cells.get(i).lightsAt();
	}

	/** Some cell is still to burn (alight or yet to light). */
	public boolean anyLeft() {
		for (boolean o : out) {
			if (!o) {
				return true;
			}
		}
		return false;
	}

	/** A burning cell under (or round) this box: its feet in the flames, within the fire's height. */
	public boolean touches(AABB box, int age, double margin) {
		return touching(box, age, margin) >= 0;
	}

	/** Which cells burn on ground {@code test} picks (the block each burns on). */
	public boolean[] onGround(Level level, Predicate<net.minecraft.world.level.block.state.BlockState> test) {
		boolean[] on = new boolean[cells.size()];
		for (int i = 0; i < on.length; i++) {
			Cell c = cells.get(i);
			on[i] = test.test(level.getBlockState(BlockPos.containing(c.cx(), c.y() - 0.05, c.cz())));
		}
		return on;
	}

	/** The burning cell under (or round) this box, or -1 (see {@link #touches}). */
	public int touching(AABB box, int age, double margin) {
		int x0 = (int) Math.floor((box.minX - margin) / CELL), x1 = (int) Math.floor((box.maxX + margin) / CELL);
		int z0 = (int) Math.floor((box.minZ - margin) / CELL), z1 = (int) Math.floor((box.maxZ + margin) / CELL);
		for (int x = x0; x <= x1; x++) {
			for (int z = z0; z <= z1; z++) {
				List<Integer> col = columns.get(key(x, z));
				if (col == null) {
					continue;
				}
				for (int i : col) {
					double y = cells.get(i).y();
					if (burning(i, age) && box.minY < y + 1.5 && box.maxY > y - 0.3) {
						return i;
					}
				}
			}
		}
		return -1;
	}

	/** Puts out the cells {@code covered} says are covered (a smoke's cloud): true if any went out. */
	public boolean douse(Predicate<Vec3> covered) {
		boolean any = false;
		for (int i = 0; i < cells.size(); i++) {
			Cell c = cells.get(i);
			if (!out[i] && covered.test(new Vec3(c.cx(), c.y() + 0.3, c.cz()))) {
				out[i] = true;
				any = true;
			}
		}
		return any;
	}

	/**
	 * The fire of a molotov burst at {@code at} (on the floor): reach {@code reach} blocks walking, the edge ragged by
	 * {@code seed}; ground in water or in smoke ({@code smoke}) doesn't light.
	 */
	public static FireArea spread(Level level, Vec3 at, double reach, long seed, Predicate<Vec3> smoke) {
		java.util.Random rnd = new java.util.Random(seed);
		double p1 = rnd.nextDouble() * Math.PI * 2, p2 = rnd.nextDouble() * Math.PI * 2, p3 = rnd.nextDouble() * Math.PI * 2;
		// where it lit: the highest ground under the grenade, not just under its centre, which on an edge or a corner (or
		// between two blocks that meet at a corner) hangs out over the drop while the grenade sits on the blocks
		int sx = 0, sz = 0;
		double sy = Double.NaN;
		double hull = GrenadeEntity.HALF + 0.01;
		for (double dx : new double[] {0, -hull, hull}) {
			for (double dz : new double[] {0, -hull, hull}) {
				int x = (int) Math.floor((at.x + dx) / CELL), z = (int) Math.floor((at.z + dz) / CELL);
				double y = ground(level, x, z, at.y + 0.3, 0.3 + LANDED);
				if (!Double.isNaN(y) && (Double.isNaN(sy) || y > sy + 1e-6)) {
					sx = x;
					sz = z;
					sy = y;
				}
			}
		}
		List<Cell> cells = new ArrayList<>();
		if (Double.isNaN(sy)) {
			return new FireArea(cells, new boolean[0]);
		}
		// Dijkstra over the ground's cells: 8 neighbours, a diagonal only where both its sides are open
		record Node(int x, int z, double y, double d) {
		}
		PriorityQueue<Node> open = new PriorityQueue<>((a, b) -> Double.compare(a.d(), b.d()));
		Map<Long, Double> best = new HashMap<>();
		Map<Long, Boolean> done = new HashMap<>();
		open.add(new Node(sx, sz, sy, 0));
		best.put(key(sx, sz), 0.0);
		int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}, {1, 1}, {1, -1}, {-1, 1}, {-1, -1}};
		while (!open.isEmpty() && cells.size() < 1024) {
			Node n = open.poll();
			long k = key(n.x(), n.z());
			if (done.containsKey(k)) {
				continue;
			}
			done.put(k, true);
			Vec3 flame = new Vec3((n.x() + 0.5) * CELL, n.y() + 0.3, (n.z() + 0.5) * CELL);
			// under water or in smoke: nothing burns here, and the fire goes no further this way
			if (wet(level, n.x(), n.z(), n.y()) || smoke.test(flame)) {
				continue;
			}
			double t = n.d() / reach;
			int lights = t <= FIRST ? 0 : (int) Math.round((t - FIRST) / (1 - FIRST) * GROW_TICKS);
			cells.add(new Cell(n.x(), n.z(), (float) n.y(), lights));
			for (int[] dv : dirs) {
				int nx = n.x() + dv[0], nz = n.z() + dv[1];
				long nk = key(nx, nz);
				if (done.containsKey(nk)) {
					continue;
				}
				double step = dv[0] != 0 && dv[1] != 0 ? Math.sqrt(2) * CELL : CELL;
				double d = n.d() + step;
				// the reach this way: a ragged edge (three smooth waves round the burst)
				double ang = Math.atan2((nz + 0.5) * CELL - at.z, (nx + 0.5) * CELL - at.x);
				double wave = Math.sin(3 * ang + p1) * 0.5 + Math.sin(5 * ang + p2) * 0.3 + Math.sin(2 * ang + p3) * 0.2;
				if (d > reach * (1 + RAGGED * wave)) {
					continue;
				}
				double ny = step(level, n.x(), n.z(), n.y(), nx, nz);
				if (Double.isNaN(ny)) {
					continue;
				}
				if (dv[0] != 0 && dv[1] != 0 && (Double.isNaN(step(level, n.x(), n.z(), n.y(), nx, n.z()))
						|| Double.isNaN(step(level, n.x(), n.z(), n.y(), n.x(), nz)))) {
					continue; // (no squeezing past a wall's corner)
				}
				d += Math.abs(ny - n.y()) * 0.5; // (a drop or a step uses a little of the reach)
				Double b = best.get(nk);
				if (b == null || d < b) {
					best.put(nk, d);
					open.add(new Node(nx, nz, ny, d));
				}
			}
		}
		return new FireArea(cells, new boolean[cells.size()]);
	}

	/**
	 * The ground of column (nx, nz) reached from the flame at (x, z) on ground y: across at the flame's height (no wall in
	 * the way), then down to the first floor (up to DROP below), or up onto a step (up to STEP_UP); NaN if it can't.
	 */
	private static double step(Level level, int x, int z, double y, int nx, int nz) {
		// a wall between them at the flame's height stops it
		double h = y + 0.3;
		Vec3 a = new Vec3((x + 0.5) * CELL, h, (z + 0.5) * CELL);
		Vec3 b = new Vec3((nx + 0.5) * CELL, h, (nz + 0.5) * CELL);
		if (solidAt(level, b.x, y + STEP_UP + 0.05, b.z) || solidAt(level, a.lerp(b, 0.5).x, y + STEP_UP + 0.05, a.lerp(b, 0.5).z)) {
			return Double.NaN;
		}
		return ground(level, nx, nz, y + STEP_UP, STEP_UP + DROP);
	}

	/** The highest floor in column (x, z) at or below {@code top}, with room for a flame, at most {@code depth} down; NaN if none. */
	private static double ground(Level level, int x, int z, double top, double depth) {
		double cx = (x + 0.5) * CELL, cz = (z + 0.5) * CELL;
		int bx = (int) Math.floor(cx), bz = (int) Math.floor(cz);
		double fx = cx - bx, fz = cz - bz;
		for (int by = (int) Math.floor(top); by >= Math.floor(top - depth) - 1; by--) {
			BlockPos p = new BlockPos(bx, by, bz);
			VoxelShape shape = level.getBlockState(p).getCollisionShape(level, p);
			double surface = Double.NaN;
			for (AABB box : shape.toAabbs()) {
				if (fx >= box.minX && fx <= box.maxX && fz >= box.minZ && fz <= box.maxZ && by + box.maxY <= top + 1e-6) {
					surface = Double.isNaN(surface) ? by + box.maxY : Math.max(surface, by + box.maxY);
				} else if (fx >= box.minX && fx <= box.maxX && fz >= box.minZ && fz <= box.maxZ && by + box.minY < top) {
					return Double.NaN; // something in the way on the way down (the column's blocked above its floor)
				}
			}
			if (!Double.isNaN(surface)) {
				if (surface < top - depth || solidAt(level, cx, surface + HEADROOM, cz)) {
					return Double.NaN;
				}
				return surface;
			}
		}
		return Double.NaN;
	}

	private static boolean solidAt(Level level, double x, double y, double z) {
		BlockPos p = BlockPos.containing(x, y, z);
		VoxelShape shape = level.getBlockState(p).getCollisionShape(level, p);
		for (AABB box : shape.toAabbs()) {
			if (box.move(p).contains(x, y, z)) {
				return true;
			}
		}
		return false;
	}

	/** Water at the flame: on its ground or over it. */
	private static boolean wet(Level level, int x, int z, double y) {
		double cx = (x + 0.5) * CELL, cz = (z + 0.5) * CELL;
		for (double h : new double[] {0.05, 0.4}) {
			BlockPos p = BlockPos.containing(cx, y + h, cz);
			var f = level.getFluidState(p);
			if (f.is(FluidTags.WATER) && y + h - p.getY() <= f.getHeight(level, p) + 1e-3) {
				return true;
			}
		}
		return false;
	}
}
