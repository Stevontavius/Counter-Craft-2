package dev.countercraft.gun;

import java.util.Arrays;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BaseFireBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * The crater a C4 blows in survival and hardcore ({@link PlantedC4#craterRadius}), Counter-Craft's own:
 * <ul>
 * <li>a bowl as wide as the instant kill, about half as deep as it is wide, its rim ragged;</li>
 * <li>its blocks go as the shockwave's front reaches them, nearest first, one in {@code radius} dropping as TNT's do
 * (containers spill what they hold); bedrock, obsidian and anything as tough are left, and so is water;</li>
 * <li>once it's dug, its floor is scorched as the dimension's rock chars ({@link #burnt}), some of it burning.</li>
 * </ul>
 * The shockwave's paths ({@link BlastField}) already count it as open: what's in it is about to go.
 */
public final class Crater {
	/** As tough as obsidian or tougher: left standing. */
	private static final float TOUGH = 1200f;
	/** How deep it goes, x its radius. */
	private static final double DEPTH = 0.55;
	/** At most this many blocks a tick (the front can outrun it a little at the outer shells). */
	private static final int PER_TICK = 6000;

	private final BlockPos origin;
	private final double radius;
	private final double[] phase = new double[3];
	/** Its blocks (packed positions), nearest first, and how far each is from the bomb. */
	private long[] blocks;
	private float[] distance;
	private int next;
	/** Floor blocks it bared (packed positions of the air above them), for the scorching. */
	private long[] floor = new long[256];
	private int floors;
	private boolean scorched;

	public Crater(BlockPos origin, double radius, long seed) {
		this.origin = origin;
		this.radius = radius;
		RandomSource r = RandomSource.create(seed);
		for (int i = 0; i < phase.length; i++) {
			phase[i] = r.nextDouble() * Math.PI * 2;
		}
	}

	/** Whether the block at this world position is in it. */
	boolean contains(int x, int y, int z) {
		int dx = x - origin.getX();
		int dy = y - origin.getY();
		int dz = z - origin.getZ();
		double a = Math.atan2(dz, dx);
		double r = radius * (0.86 + 0.07 * Math.sin(3 * a + phase[0]) + 0.05 * Math.sin(5 * a + phase[1]) + 0.03 * Math.sin(9 * a + phase[2]));
		double up = dy < 0 ? dy / DEPTH : dy;
		return dx * dx + dz * dz + up * up <= r * r;
	}

	/** Whether the blast takes this block. */
	static boolean destroys(BlockState s) {
		return !s.isAir() && s.getFluidState().isEmpty() && s.getBlock().getExplosionResistance() < TOUGH;
	}

	/** Every block in it, nearest first (the moment it goes off). */
	private void list() {
		int r = (int) Math.ceil(radius * 1.02) + 1;
		int down = (int) Math.ceil(r * DEPTH) + 1;
		int n = 0;
		long[] b = new long[4096];
		float[] d = new float[4096];
		for (int x = -r; x <= r; x++) {
			for (int z = -r; z <= r; z++) {
				for (int y = -down; y <= r; y++) {
					if (!contains(origin.getX() + x, origin.getY() + y, origin.getZ() + z)) {
						continue;
					}
					if (n == b.length) {
						b = Arrays.copyOf(b, n * 2);
						d = Arrays.copyOf(d, n * 2);
					}
					b[n] = BlockPos.asLong(origin.getX() + x, origin.getY() + y, origin.getZ() + z);
					d[n++] = (float) Math.sqrt(x * x + y * y + z * z);
				}
			}
		}
		// nearest first: sorted by distance through an index
		Integer[] order = new Integer[n];
		for (int i = 0; i < n; i++) {
			order[i] = i;
		}
		float[] dd = d;
		Arrays.sort(order, (i, j) -> Float.compare(dd[i], dd[j]));
		blocks = new long[n];
		distance = new float[n];
		for (int i = 0; i < n; i++) {
			blocks[i] = b[order[i]];
			distance[i] = d[order[i]];
		}
	}

	/** Each tick of the shockwave: the blocks its front has reached go. True once it's dug and scorched. */
	public boolean tick(ServerLevel level, double front, RandomSource random) {
		if (blocks == null) {
			list();
		}
		BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
		int done = 0;
		while (next < blocks.length && distance[next] <= front && done < PER_TICK) {
			m.set(blocks[next++]);
			BlockState s = level.getBlockState(m);
			if (!destroys(s)) {
				continue;
			}
			done++;
			if (random.nextFloat() * radius < 1f) {
				Block.dropResources(s, level, m, level.getBlockEntity(m));
			}
			// at its edge, its neighbours hear of it (water flows in, sand falls); inside, nothing's left to tell
			boolean edge = !contains(m.getX() + 1, m.getY(), m.getZ()) || !contains(m.getX() - 1, m.getY(), m.getZ())
					|| !contains(m.getX(), m.getY() + 1, m.getZ()) || !contains(m.getX(), m.getY() - 1, m.getZ())
					|| !contains(m.getX(), m.getY(), m.getZ() + 1) || !contains(m.getX(), m.getY(), m.getZ() - 1);
			level.setBlock(m, Blocks.AIR.defaultBlockState(), edge ? Block.UPDATE_ALL : Block.UPDATE_CLIENTS);
			if (!contains(m.getX(), m.getY() - 1, m.getZ())) {
				if (floors == floor.length) {
					floor = Arrays.copyOf(floor, floors * 2);
				}
				floor[floors++] = m.asLong();
			}
		}
		if (next < blocks.length) {
			return false;
		}
		if (!scorched) {
			scorched = true;
			scorch(level, random);
		}
		return true;
	}

	/** The bared floor, scorched, some of it burning. */
	private void scorch(ServerLevel level, RandomSource random) {
		BlockPos.MutableBlockPos above = new BlockPos.MutableBlockPos();
		BlockPos.MutableBlockPos below = new BlockPos.MutableBlockPos();
		for (int i = 0; i < floors; i++) {
			above.set(floor[i]);
			below.set(above.getX(), above.getY() - 1, above.getZ());
			BlockState ground = level.getBlockState(below);
			if (!destroys(ground) || !level.getBlockState(above).isAir() || random.nextFloat() > 0.6f) {
				continue;
			}
			BlockState burnt = burnt(level, ground, random.nextFloat()).defaultBlockState();
			level.setBlock(below, burnt, Block.UPDATE_ALL);
			if (random.nextFloat() < (burnt.is(Blocks.NETHERRACK) || burnt.is(Blocks.SOUL_SOIL) ? 0.5f : 0.06f)) {
				level.setBlock(above, BaseFireBlock.getState(level, above), Block.UPDATE_ALL);
			}
		}
	}

	/**
	 * What the blast leaves of a floor block ({@code k}: 0..1 at random), as the dimension's own rock chars: the Overworld's
	 * blackstone, basalt, coarse dirt, magma and netherrack; the Nether's blackstone, basalt, magma and netherrack (soul
	 * sand and soul soil to soul soil, burning blue); the End's fused to obsidian, crying obsidian glowing here and there.
	 */
	private static Block burnt(ServerLevel level, BlockState ground, float k) {
		if (level.dimension() == Level.NETHER) {
			Block rest = ground.is(BlockTags.SOUL_FIRE_BASE_BLOCKS) ? Blocks.SOUL_SOIL : Blocks.NETHERRACK;
			return k < 0.30f ? Blocks.BLACKSTONE : k < 0.52f ? Blocks.BASALT : k < 0.64f ? Blocks.MAGMA_BLOCK : rest;
		}
		if (level.dimension() == Level.END) {
			return k < 0.88f ? Blocks.OBSIDIAN : Blocks.CRYING_OBSIDIAN;
		}
		return k < 0.34f ? Blocks.BLACKSTONE : k < 0.54f ? Blocks.BASALT : k < 0.78f ? Blocks.COARSE_DIRT : k < 0.86f ? Blocks.MAGMA_BLOCK : Blocks.NETHERRACK;
	}
}
