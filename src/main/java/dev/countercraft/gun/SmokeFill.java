package dev.countercraft.gun;

import java.util.Arrays;
import java.util.PriorityQueue;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * A smoke grenade's cloud, the way CS2 makes it: a grid of half-block cells filled outward from the grenade through
 * the air, round obstacles and through doorways, never through walls or into the ground, the cells nearest the grenade
 * along the way first, until the cloud's volume is used up. It's cheaper going down than across, so smoke on a ledge
 * pours over and down (CS2's waterfall smokes). The same blocks make the same cloud: clients fill their own to draw it
 * (SmokeVolumes), the server its own to know what the smoke covers (fires don't burn in it: GrenadeEntity.smokeAt).
 * APPROXIMATION: CS2's smoke is its own voxel simulation; the volume and the spread are set by eye.
 */
public final class SmokeFill {
	/** The grid (cells) and its cell (blocks). */
	public static final int GX = 24;
	public static final int GY = 24;
	public static final int GZ = 24;
	public static final double CELL = 0.5;
	/** The grenade's cell in the grid: in the middle across, ten cells up (room to pour 5 blocks down a ledge). */
	public static final int START_Y = 10;
	/** Cells filled: in the open, a dome about GrenadeEntity.SMOKE_RADIUS round across the ground. */
	private static final int BUDGET = 2100;
	/**
	 * A step up costs this much more than one across (the cloud spreads along the ground more than it climbs), and a step
	 * down less (it pours over an edge and falls: a waterfall smoke).
	 */
	private static final float UP_COST = 1.35f;
	private static final float DOWN_COST = 0.5f;
	/** A cell's byte: filled 0..FILLED by how far along the fill reached it; EMPTY, not filled. */
	public static final int FILLED = 200;
	public static final int EMPTY = 255;
	/** What a cell is. */
	public static final byte OPEN = 0, WATER = 1, SOLID = 2;

	private SmokeFill() {
	}

	/**
	 * A filled cloud: the grid's corner (world), each cell's fill byte and kind, and the filled cells' bounds (cells:
	 * min x y z, then one past the max, a cell of margin).
	 */
	public record Cloud(Vec3 origin, byte[] reach, byte[] kind, int[] bounds) {
		/** The cell at a world point, or -1 outside the grid. */
		public int index(Vec3 p) {
			int x = (int) Math.floor((p.x - origin.x) / CELL);
			int y = (int) Math.floor((p.y - origin.y) / CELL);
			int z = (int) Math.floor((p.z - origin.z) / CELL);
			return x < 0 || y < 0 || z < 0 || x >= GX || y >= GY || z >= GZ ? -1 : x + y * GX + z * GX * GY;
		}

		/** The cloud covers this point (world) once its burst has got there ({@code grown}: how far along the fill shows, 0..1). */
		public boolean covers(Vec3 p, double grown) {
			int i = index(p);
			if (i < 0) {
				return false;
			}
			int r = reach[i] & 255;
			return r != EMPTY && r <= grown * FILLED + 1e-6;
		}
	}

	/** The cloud of a smoke grenade popped at {@code at}. */
	public static Cloud fill(BlockGetter level, Vec3 at) {
		Vec3 origin = new Vec3(at.x - GX * CELL / 2, Math.floor(at.y / CELL) * CELL - START_Y * CELL, at.z - GZ * CELL / 2);
		int cells = GX * GY * GZ;
		boolean[] solid = new boolean[cells];
		byte[] kind = new byte[cells];
		for (int i = 0; i < cells; i++) {
			solid[i] = solid(level, origin, i % GX, i / GX % GY, i / (GX * GY));
			kind[i] = solid[i] ? SOLID : water(level, origin, i % GX, i / GX % GY, i / (GX * GY)) ? WATER : OPEN;
		}
		float[] cost = new float[cells];
		Arrays.fill(cost, Float.MAX_VALUE);
		int start = GX / 2 + START_Y * GX + GZ / 2 * GX * GY;
		while (start >= 0 && solid[start]) {
			start += GX; // (a grenade in a block's corner: the first open cell above)
			if (start >= cells) {
				start = -1;
			}
		}
		byte[] out = new byte[cells];
		Arrays.fill(out, (byte) EMPTY);
		int[] b = new int[6];
		float reached = 0f;
		if (start >= 0) {
			PriorityQueue<long[]> open = new PriorityQueue<>((p, q) -> Float.compare(Float.intBitsToFloat((int) p[0]), Float.intBitsToFloat((int) q[0])));
			cost[start] = 0f;
			open.add(new long[] {Float.floatToIntBits(0f), start});
			int filled = 0;
			boolean[] done = new boolean[cells];
			int[] order = new int[BUDGET];
			while (!open.isEmpty() && filled < BUDGET) {
				long[] top = open.poll();
				int i = (int) top[1];
				if (done[i]) {
					continue;
				}
				done[i] = true;
				order[filled++] = i;
				reached = cost[i];
				int x = i % GX, y = i / GX % GY, z = i / (GX * GY);
				// all 26 neighbours at their true distance (6 alone grew a diamond, a cone on the ground), a diagonal
				// step only where every cell it brushes is open (no squeezing through a wall's corner)
				for (int dz = -1; dz <= 1; dz++) {
					for (int dy = -1; dy <= 1; dy++) {
						for (int dx = -1; dx <= 1; dx++) {
							int nx = x + dx, ny = y + dy, nz = z + dz;
							if ((dx | dy | dz) == 0 || nx < 0 || ny < 0 || nz < 0 || nx >= GX || ny >= GY || nz >= GZ) {
								continue;
							}
							int j = nx + ny * GX + nz * GX * GY;
							if (solid[j] || done[j] || !clear(solid, x, y, z, dx, dy, dz)) {
								continue;
							}
							float up = dy > 0 ? UP_COST : DOWN_COST;
							float c = cost[i] + (float) Math.sqrt(dx * dx + dy * dy * up * up + dz * dz);
							if (c < cost[j]) {
								cost[j] = c;
								open.add(new long[] {Float.floatToIntBits(c), j});
							}
						}
					}
				}
			}
			b[0] = b[1] = b[2] = Integer.MAX_VALUE;
			for (int k = 0; k < filled; k++) {
				int i = order[k];
				out[i] = (byte) Math.round(cost[i] / Math.max(reached, 1e-3f) * FILLED);
				int x = i % GX, y = i / GX % GY, z = i / (GX * GY);
				b[0] = Math.min(b[0], x);
				b[1] = Math.min(b[1], y);
				b[2] = Math.min(b[2], z);
				b[3] = Math.max(b[3], x + 1);
				b[4] = Math.max(b[4], y + 1);
				b[5] = Math.max(b[5], z + 1);
			}
			// (a cell's worth of margin: the edge's billows reach past the filled cells)
			for (int a = 0; a < 3; a++) {
				b[a] = Math.max(0, b[a] - 1);
				b[3 + a] = Math.min(a == 1 ? GY : a == 0 ? GX : GZ, b[3 + a] + 1);
			}
		}
		return new Cloud(origin, out, kind, b);
	}

	/** A diagonal step from (x, y, z): every cell of the block of cells it crosses is open. */
	private static boolean clear(boolean[] solid, int x, int y, int z, int dx, int dy, int dz) {
		for (int ez = 0; ez <= Math.abs(dz); ez++) {
			for (int ey = 0; ey <= Math.abs(dy); ey++) {
				for (int ex = 0; ex <= Math.abs(dx); ex++) {
					if (solid[x + ex * dx + (y + ey * dy) * GX + (z + ez * dz) * GX * GY]) {
						return false;
					}
				}
			}
		}
		return true;
	}

	/** A cell is blocked when what's there has collision at the cell's middle (a full block, a slab's half...). */
	private static boolean solid(BlockGetter level, Vec3 origin, int x, int y, int z) {
		double cx = origin.x + (x + 0.5) * CELL, cy = origin.y + (y + 0.5) * CELL, cz = origin.z + (z + 0.5) * CELL;
		BlockPos pos = BlockPos.containing(cx, cy, cz);
		VoxelShape shape = level.getBlockState(pos).getCollisionShape(level, pos);
		if (shape.isEmpty()) {
			return false;
		}
		for (AABB box : shape.toAabbs()) {
			if (box.move(pos).contains(cx, cy, cz)) {
				return true;
			}
		}
		return false;
	}

	/** A cell is water when water covers the cell's middle. */
	private static boolean water(BlockGetter level, Vec3 origin, int x, int y, int z) {
		double cx = origin.x + (x + 0.5) * CELL, cy = origin.y + (y + 0.5) * CELL, cz = origin.z + (z + 0.5) * CELL;
		BlockPos pos = BlockPos.containing(cx, cy, cz);
		var fluid = level.getFluidState(pos);
		return fluid.is(FluidTags.WATER) && cy - pos.getY() <= fluid.getHeight(level, pos);
	}
}
