package dev.countercraft.retakes;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;

/**
 * Where a match's team spawns and its intro is shot: a flat, open patch near {@code origin}, outside the match's
 * structure ({@code avoid}), with room for CS2's lineup (five agents
 * in a row, about 0.8 m apart, and the camera some 2.5-3 m in front of them, as CS2's team intro editor models place
 * them) on one level, out in the open where there's a sky, with clear air for the camera, away from water, and with
 * no lava, fire or magma anywhere near the lineup, the rows behind it or the camera.
 * The chunks around the origin are scanned a few a tick as they load (the loading screen shows how far along it is),
 * then every standing place and facing is scored: the flatter and drier around it, and the nearer the origin, the
 * better.
 */
final class LineupSpot {
	/** How far from the origin the lineup may stand (blocks). */
	private static final int RADIUS = 32;
	/** Room looked at around a spot (blocks): the lineup's width, the camera's depth and the scoring area fit in it. */
	private static final int MARGIN = 6;
	private static final int SIZE = 2 * (RADIUS + MARGIN) + 1;
	/** Chunks scanned per tick. */
	private static final int CHUNKS_PER_TICK = 4;
	/** Chunks still unloaded after this long (ticks) are left out: the search goes on with what's there. */
	private static final int PATIENCE = 200;
	/** Facings toward the camera: south, west, north, east (x, z). */
	private static final int[][] FACINGS = {{0, 1}, {-1, 0}, {0, -1}, {1, 0}};

	/** The lineup's middle (the block its middle agent stands in) and the way it faces, toward the camera (x, z). */
	record Spot(BlockPos feet, int fx, int fz) {
	}

	private final ServerLevel level;
	private final BlockPos origin;
	/** Where the lineup mustn't stand (a match's structure: the team spawns outside it), or null. */
	private final net.minecraft.world.level.levelgen.structure.BoundingBox avoid;
	private final int x0;
	private final int z0;
	private final int yMin;
	/** Per column, bit b: y = yMin + b. Floor: something solid to stand on, 3 blocks clear above. */
	private final long[] floor = new long[SIZE * SIZE];
	/** Bit b: 3 blocks clear from y up (the camera can be there; nothing in the way). */
	private final long[] air = new long[SIZE * SIZE];
	/** Bit b: water or lava at y or just under it. */
	private final long[] wet = new long[SIZE * SIZE];
	/** Bit b: lava, fire or magma at y, just under it or just over it (nothing that burns may be near a spawn). */
	private final long[] hot = new long[SIZE * SIZE];
	/** The first y above everything that blocks the sky (leaves too); a dimension with a ceiling doesn't use it. */
	private final int[] top = new int[SIZE * SIZE];
	private final boolean[] known = new boolean[SIZE * SIZE];
	private final List<ChunkPos> todo = new ArrayList<>();
	private final int chunks;
	private int waited;
	private boolean done;
	private Spot result;

	LineupSpot(ServerLevel level, BlockPos origin, net.minecraft.world.level.levelgen.structure.BoundingBox avoid) {
		this.level = level;
		this.origin = origin;
		this.avoid = avoid;
		x0 = origin.getX() - RADIUS - MARGIN;
		z0 = origin.getZ() - RADIUS - MARGIN;
		yMin = Math.max(level.getMinY() + 1, Math.min(origin.getY() - 24, level.getMaxY() - 66));
		for (int cx = x0 >> 4; cx <= (x0 + SIZE - 1) >> 4; cx++) {
			for (int cz = z0 >> 4; cz <= (z0 + SIZE - 1) >> 4; cz++) {
				todo.add(new ChunkPos(cx, cz));
			}
		}
		chunks = todo.size();
	}

	/** One tick of the search; true once it's finished ({@link #result}). */
	boolean step() {
		if (done) {
			return true;
		}
		if (waited % 100 == 0) {
			// load them if no player does (the run's start); a portal ticket times out by itself
			level.getChunkSource().addTicketWithRadius(TicketType.PORTAL, ChunkPos.containing(origin), (RADIUS + MARGIN >> 4) + 1);
		}
		int scanned = 0;
		for (Iterator<ChunkPos> it = todo.iterator(); it.hasNext() && scanned < CHUNKS_PER_TICK;) {
			ChunkPos c = it.next();
			LevelChunk chunk = level.getChunkSource().getChunkNow(c.x(), c.z());
			if (chunk != null) {
				scan(chunk);
				it.remove();
				scanned++;
			}
		}
		if (todo.isEmpty() || ++waited > PATIENCE) {
			result = best(true);
			if (result == null) {
				result = best(false);
			}
			done = true;
		}
		return done;
	}

	/** How far along (0..1). */
	float progress() {
		return done ? 1f : 0.95f * (chunks - todo.size()) / chunks;
	}

	/** The best place found, or null (nowhere fits: the intro is shot where the players are). */
	Spot result() {
		return result;
	}

	private void scan(LevelChunk chunk) {
		BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
		boolean[] clear = new boolean[67];
		boolean[] solid = new boolean[67];
		boolean[] liquid = new boolean[67];
		boolean[] burns = new boolean[67];
		int bx = chunk.getPos().getMinBlockX();
		int bz = chunk.getPos().getMinBlockZ();
		for (int dx = 0; dx < 16; dx++) {
			for (int dz = 0; dz < 16; dz++) {
				int i = bx + dx - x0;
				int k = bz + dz - z0;
				if (i < 0 || k < 0 || i >= SIZE || k >= SIZE) {
					continue;
				}
				for (int j = 0; j < 67; j++) {
					p.set(bx + dx, yMin - 1 + j, bz + dz);
					BlockState s = chunk.getBlockState(p);
					liquid[j] = !s.getFluidState().isEmpty();
					burns[j] = s.getFluidState().is(net.minecraft.tags.FluidTags.LAVA) || s.is(Blocks.FIRE) || s.is(Blocks.SOUL_FIRE) || s.is(Blocks.MAGMA_BLOCK)
							|| s.is(Blocks.CAMPFIRE) || s.is(Blocks.SOUL_CAMPFIRE);
					clear[j] = !liquid[j] && s.getCollisionShape(level, p).isEmpty() && !hazard(s);
					solid[j] = !liquid[j] && s.isFaceSturdy(level, p, Direction.UP) && !s.is(BlockTags.LEAVES) && !s.is(Blocks.MAGMA_BLOCK)
							&& !s.is(Blocks.CAMPFIRE) && !s.is(Blocks.SOUL_CAMPFIRE);
				}
				long f = 0;
				long a = 0;
				long w = 0;
				long hb = 0;
				for (int b = 0; b < 64; b++) {
					int j = b + 1;
					if (clear[j] && clear[j + 1] && clear[j + 2]) {
						a |= 1L << b;
						if (solid[j - 1]) {
							f |= 1L << b;
						}
					}
					if (liquid[j] || liquid[j - 1]) {
						w |= 1L << b;
					}
					if (burns[j] || burns[j - 1] || burns[j + 1]) {
						hb |= 1L << b;
					}
				}
				int c = i * SIZE + k;
				floor[c] = f;
				air[c] = a;
				wet[c] = w;
				hot[c] = hb;
				top[c] = chunk.getHeight(Heightmap.Types.MOTION_BLOCKING, dx, dz) + 1;
				known[c] = true;
			}
		}
	}

	/** Nothing to stand in or film through, though it doesn't block. */
	private static boolean hazard(BlockState s) {
		return s.is(Blocks.FIRE) || s.is(Blocks.SOUL_FIRE) || s.is(Blocks.COBWEB) || s.is(Blocks.SWEET_BERRY_BUSH) || s.is(Blocks.POWDER_SNOW)
				|| s.is(Blocks.NETHER_PORTAL) || s.is(Blocks.END_PORTAL) || s.is(Blocks.END_GATEWAY);
	}

	private boolean bit(long[] m, int i, int k, int b) {
		return i >= 0 && k >= 0 && i < SIZE && k < SIZE && known[i * SIZE + k] && (m[i * SIZE + k] >>> b & 1L) != 0;
	}

	private boolean open(int i, int k, int b) {
		return level.dimensionType().hasCeiling() || yMin + b >= top[i * SIZE + k];
	}

	/**
	 * The best spot. Strict: the lineup's row and the one behind it (5 wide) all on the same level under the sky, and the
	 * camera's 3 blocks in front clear. Loose (nothing strict fits): the row alone, a narrower view.
	 */
	private Spot best(boolean strict) {
		Spot best = null;
		double bestScore = Double.NEGATIVE_INFINITY;
		int mid = RADIUS + MARGIN;
		for (int i = MARGIN; i < SIZE - MARGIN; i++) {
			for (int k = MARGIN; k < SIZE - MARGIN; k++) {
				double dist = Math.hypot(i - mid, k - mid);
				if (dist > RADIUS || !known[i * SIZE + k] || avoid != null && avoid.intersects(x0 + i - 4, z0 + k - 4, x0 + i + 4, z0 + k + 4)) {
					continue;
				}
				for (long f = floor[i * SIZE + k]; f != 0; f &= f - 1) {
					int b = Long.numberOfTrailingZeros(f);
					for (int[] d : FACINGS) {
						int fx = d[0];
						int fz = d[1];
						int rx = -fz;
						int rz = fx;
						if (!fits(i, k, b, fx, fz, rx, rz, strict)) {
							continue;
						}
						double score = -0.2 * dist - 0.3 * Math.abs(yMin + b - origin.getY());
						for (int l = -4; l <= 4; l++) {
							for (int dep = -3; dep <= 5; dep++) {
								int ci = i + l * rx + dep * fx;
								int ck = k + l * rz + dep * fz;
								if (bit(floor, ci, ck, b)) {
									score += 2;
								} else if (bit(air, ci, ck, b)) {
									score += 0.5;
								}
								if (bit(wet, ci, ck, b)) {
									score -= 6;
								}
							}
						}
						if (score > bestScore) {
							bestScore = score;
							best = new Spot(new BlockPos(x0 + i, yMin + b, z0 + k), fx, fz);
						}
					}
				}
			}
		}
		return best;
	}

	private boolean fits(int i, int k, int b, int fx, int fz, int rx, int rz, boolean strict) {
		// nothing that burns round the lineup (its rows behind too) or the camera's way
		for (int l = -3; l <= 3; l++) {
			for (int dep = -3; dep <= 4; dep++) {
				if (bit(hot, i + l * rx + dep * fx, k + l * rz + dep * fz, b)) {
					return false;
				}
			}
		}
		for (int l = -2; l <= 2; l++) {
			for (int dep = strict ? -1 : 0; dep <= 0; dep++) {
				int ci = i + l * rx + dep * fx;
				int ck = k + l * rz + dep * fz;
				if (!bit(floor, ci, ck, b) || bit(wet, ci, ck, b) || !open(ci, ck, b)) {
					return false;
				}
			}
			if (strict || Math.abs(l) <= 1) {
				for (int dep = 1; dep <= 3; dep++) {
					if (!bit(air, i + l * rx + dep * fx, k + l * rz + dep * fz, b)) {
						return false;
					}
				}
			}
		}
		return true;
	}
}
