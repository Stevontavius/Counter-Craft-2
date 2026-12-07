package dev.countercraft.client.fx;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import dev.countercraft.gun.GrenadeEntity;
import java.util.Arrays;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

/**
 * Smoke grenades' clouds as volumes, the way CS2 makes them: a grid of half-block cells filled outward from the grenade
 * through the air, round obstacles and through doorways, never through walls or into the ground, the cells nearest the
 * grenade along the way first, until the cloud's volume is used up. So it spreads out from the grenade and fills what it
 * can reach. Each client fills its own from its own world (the same blocks: the same cloud). How far along each cell was
 * reached goes to the GPU (one texture, a band of rows per smoke) and a ray march draws it: {@link
 * dev.countercraft.client.gpu.SmokePass} without shaders, CC2 Shaders' composite with them. It's cheaper going down than
 * across, so smoke on a ledge pours over and down (CS2's waterfall smokes). Bullets through it and HE grenades in it
 * clear cells for a moment (each cell's clearing goes up with it and fades as the smoke rolls back). APPROXIMATION:
 * CS2's smoke is its own voxel simulation; the volume, the spread, the clearing and the look are set by eye.
 */
public final class SmokeVolumes {
	/** The grid (cells) and its cell (blocks): SmokeFill's (the fill is shared with the server); up to MAX clouds at once. */
	public static final int GX = dev.countercraft.gun.SmokeFill.GX;
	public static final int GY = dev.countercraft.gun.SmokeFill.GY;
	public static final int GZ = dev.countercraft.gun.SmokeFill.GZ;
	public static final int MAX = 8;
	public static final double CELL = dev.countercraft.gun.SmokeFill.CELL;
	private static final int START_Y = dev.countercraft.gun.SmokeFill.START_Y;
	/** How deep inside the cloud a cell's depth is counted to (cells): past it, all smoke. */
	public static final int DEPTH_MAX = 4;
	/**
	 * A bullet clears cells within this of its line (blocks: a tunnel you can see through), an HE grenade within its
	 * radius (SmokeBlastPayload: about the whole cloud), fully in the middle and less towards the rim.
	 */
	private static final double BULLET_RADIUS = 0.8;
	/**
	 * How much clearing a cell loses a tick, and how much a bullet and an HE clear: a bullet's tunnel stays open about
	 * 1.5 s and is gone by 2.5 s; an HE's for 2 to 4 s, its smoke rolling back in from the rim to the middle.
	 */
	private static final float REFILL_PER_TICK = 1f / 50f;
	private static final float BULLET_CLEAR = 1.3f;
	private static final float BLAST_CLEAR = 3f;
	/** A cell's byte: filled 0..FILLED by how far along the fill reached it; EMPTY, not filled. */
	public static final int FILLED = dev.countercraft.gun.SmokeFill.FILLED;
	public static final int EMPTY = dev.countercraft.gun.SmokeFill.EMPTY;
	/** Seconds the cloud takes to burst out to its full size (CS2's: most of it at once), and to thin out from its edges at the end of its 18. */
	private static final double EXPAND_SECONDS = 0.6;
	private static final double FADE_SECONDS = 3.0;
	/**
	 * Where a cloud's light is read (blocks from its middle, a block and a half up): the brightest of them, block light
	 * and sky light each (the middle alone, in a tree's trunk or a wall beside the grenade, read 0: a black cloud).
	 */
	private static final int[][] LIGHT_PROBES = {{0, 0, 0}, {0, -1, 0}, {0, 1, 0}, {0, 2, 0}, {2, 0, 0}, {-2, 0, 0}, {0, 0, 2}, {0, 0, -2}};

	/** Per slot: the grenade's entity id (-1 free) and the grid's corner (world). */
	private static final int[] ENTITY = new int[MAX];
	private static final Vec3[] ORIGIN = new Vec3[MAX];
	/**
	 * Per slot: when it popped, on the smoke's clock ({@link #clock}: the server's tick count, which reaches the client in
	 * uneven steps, made the burst stutter; it only sets this, backdated, when the cloud is first seen).
	 */
	private static final double[] POPPED = new double[MAX];
	/** The smoke's clock (seconds): real time while the game runs, stopped while it's paused (the server waits too). */
	private static double clock;
	private static long clockAt;
	/** Per slot: the filled cells' bounds (cells: min x y z, then one past the max), what the march goes through. */
	private static final int[][] BOUNDS = new int[MAX][6];
	/** Per slot: each cell's fill byte (as uploaded) and how cleared it is now (0 not, 1 and up: all). */
	private static final byte[][] REACH = new byte[MAX][];
	private static final float[][] CLEAR = new float[MAX][];
	/** Per slot: how deep inside the cloud each cell is (cells to the nearest one not filled, up to DEPTH_MAX). */
	private static final byte[][] DEPTH = new byte[MAX][];
	/** Per slot: what each cell is, OPEN, WATER or SOLID (the vanilla pass carries a cloud on under a water surface by it). */
	private static final byte[][] KIND = new byte[MAX][];
	private static final byte WATER = dev.countercraft.gun.SmokeFill.WATER, SOLID = dev.countercraft.gun.SmokeFill.SOLID;
	private static final boolean[] CLEARING = new boolean[MAX];
	private static NativeImage image;
	private static GpuTexture texture;
	private static GpuTextureView view;
	private static boolean dirty;

	static {
		Arrays.fill(ENTITY, -1);
	}

	private SmokeVolumes() {
	}

	/**
	 * The smoke's clock, seconds: real time (smooth, unlike the server's ticks), but it stops while the game is paused,
	 * so a paused game's smoke doesn't fade, churn or run out.
	 */
	public static double clock() {
		long now = System.nanoTime();
		if (clockAt != 0 && !Minecraft.getInstance().isPaused()) {
			clock += (now - clockAt) / 1e9;
		}
		clockAt = now;
		return clock;
	}

	/** The clouds' texture for the GPU passes (null until the first one). */
	public static GpuTextureView view() {
		return view;
	}

	/** The texture's GL name (CC2 Shaders binds it for its composite), or 0. */
	public static int glId() {
		return view instanceof com.mojang.renderpearl.backend.opengl.GlTextureView v ? v.glId() : 0;
	}

	/**
	 * This frame's clouds, camera-relative, into {@code box} (per cloud: the grid's corner xyz, its slot in the texture),
	 * {@code look} (how far along the fill shows now 0..1, its density 0..1, the block and sky light where it is 0..1)
	 * and {@code lo} / {@code hi} (the filled cells' bounds, xyz and 0), at most {@code max}; how many.
	 */
	public static int frame(Vec3 cam, float partial, float[] box, float[] look, float[] lo, float[] hi, int max) {
		Minecraft mc = Minecraft.getInstance();
		ClientLevel level = mc.level;
		if (level == null || view == null) {
			return 0;
		}
		int n = 0;
		double total = GrenadeEntity.smokeTicks(level) / 20.0;
		for (int s = 0; s < MAX && n < max; s++) {
			if (ENTITY[s] < 0 || !(level.getEntity(ENTITY[s]) instanceof GrenadeEntity g)) {
				continue;
			}
			double age = clock() - POPPED[s];
			double grow = Math.min(1.0, age / EXPAND_SECONDS);
			grow = 1 - (1 - grow) * (1 - grow) * (1 - grow); // (fast at first, as a smoke bursts out, then settling)
			double left = Math.max(0.0, Math.min(1.0, (total - age) / FADE_SECONDS));
			Vec3 o = ORIGIN[s].subtract(cam);
			box[n * 4] = (float) o.x;
			box[n * 4 + 1] = (float) o.y;
			box[n * 4 + 2] = (float) o.z;
			box[n * 4 + 3] = s; // (the slot: its rows in the texture)
			BlockPos mid = BlockPos.containing(ORIGIN[s].add(GX * CELL / 2, START_Y * CELL + 1.5, GZ * CELL / 2));
			int blockLight = 0;
			int skyLight = 0;
			for (int[] d : LIGHT_PROBES) {
				int light = LightCoordsUtil.getLightCoords(level, mid.offset(d[0], d[1], d[2]));
				blockLight = Math.max(blockLight, LightCoordsUtil.block(light));
				skyLight = Math.max(skyLight, LightCoordsUtil.sky(light));
			}
			look[n * 4] = (float) ((0.1 + 0.9 * grow) * (0.3 + 0.7 * left));
			look[n * 4 + 1] = (float) Math.min(1.0, left * 1.5);
			look[n * 4 + 2] = blockLight / 15f;
			look[n * 4 + 3] = skyLight / 15f;
			int[] b = BOUNDS[s];
			for (int a = 0; a < 3; a++) {
				lo[n * 4 + a] = (float) (box[n * 4 + a] + b[a] * CELL);
				hi[n * 4 + a] = (float) (box[n * 4 + a] + b[3 + a] * CELL);
			}
			lo[n * 4 + 3] = 0f;
			hi[n * 4 + 3] = 0f;
			n++;
		}
		return n;
	}

	/**
	 * Client tick (outside any drawing: the texture can't be written mid-frame): new clouds are filled and uploaded,
	 * gone ones free their slot.
	 */
	public static void tick(Minecraft mc) {
		if (mc.level == null) {
			Arrays.fill(ENTITY, -1);
			return;
		}
		track(mc.level);
		for (int s = 0; s < MAX && !mc.isPaused(); s++) {
			if (CLEARING[s]) {
				refill(s); // (bullets' and HE's holes fill back in only while the game runs)
			}
		}
		upload();
	}

	/** A bullet from {@code from} to {@code to} (world): the smoke along its line cleared, rolling back in. */
	public static void bullet(Vec3 from, Vec3 to) {
		Vec3 d = to.subtract(from);
		double len = d.length();
		if (len < 1e-3) {
			return;
		}
		Vec3 dir = d.scale(1 / len);
		for (int s = 0; s < MAX; s++) {
			if (ENTITY[s] < 0 || CLEAR[s] == null) {
				continue;
			}
			// the stretch of the line inside the grid, cells near it
			Vec3 o = ORIGIN[s];
			double[] t = clip(from.subtract(o), dir, len);
			if (t == null) {
				continue;
			}
			boolean hit = false;
			for (double u = t[0]; u <= t[1]; u += CELL * 0.5) {
				Vec3 p = from.subtract(o).add(dir.scale(u));
				hit |= clearAround(s, p, BULLET_RADIUS, BULLET_CLEAR, 2.0);
			}
			CLEARING[s] |= hit;
		}
	}

	/** An HE grenade went off at {@code at} (world), clearing the smoke within {@code radius} for a moment. */
	public static void blast(Vec3 at, double radius) {
		for (int s = 0; s < MAX; s++) {
			if (ENTITY[s] >= 0 && CLEAR[s] != null) {
				CLEARING[s] |= clearAround(s, at.subtract(ORIGIN[s]), radius, BLAST_CLEAR, 1.6);
			}
		}
	}

	/**
	 * Cells of slot {@code s} within {@code radius} of grid point {@code p} (blocks) cleared to {@code amount}: all of it
	 * within 1/{@code core} of the radius, less out to the rim.
	 */
	private static boolean clearAround(int s, Vec3 p, double radius, float amount, double core) {
		int r = (int) Math.ceil(radius / CELL);
		int cx = (int) Math.floor(p.x / CELL), cy = (int) Math.floor(p.y / CELL), cz = (int) Math.floor(p.z / CELL);
		boolean any = false;
		for (int z = cz - r; z <= cz + r; z++) {
			for (int y = cy - r; y <= cy + r; y++) {
				for (int x = cx - r; x <= cx + r; x++) {
					if (x < 0 || y < 0 || z < 0 || x >= GX || y >= GY || z >= GZ) {
						continue;
					}
					int i = x + y * GX + z * GX * GY;
					if ((REACH[s][i] & 255) == EMPTY) {
						continue;
					}
					double dx = (x + 0.5) * CELL - p.x, dy = (y + 0.5) * CELL - p.y, dz = (z + 0.5) * CELL - p.z;
					double k = 1 - Math.sqrt(dx * dx + dy * dy + dz * dz) / radius;
					if (k > 0) {
						float a = (float) (amount * Math.min(1, k * core));
						if (a > CLEAR[s][i]) {
							CLEAR[s][i] = a;
							any = true;
						}
					}
				}
			}
		}
		return any;
	}

	/** The part of the ray {@code p + dir t}, 0 <= t <= len (grid space), inside the grid, or null. */
	private static double[] clip(Vec3 p, Vec3 dir, double len) {
		double t0 = 0, t1 = len;
		double[] o = {p.x, p.y, p.z}, d = {dir.x, dir.y, dir.z}, hi = {GX * CELL, GY * CELL, GZ * CELL};
		for (int a = 0; a < 3; a++) {
			if (Math.abs(d[a]) < 1e-9) {
				if (o[a] < 0 || o[a] > hi[a]) {
					return null;
				}
				continue;
			}
			double u = -o[a] / d[a], v = (hi[a] - o[a]) / d[a];
			t0 = Math.max(t0, Math.min(u, v));
			t1 = Math.min(t1, Math.max(u, v));
		}
		return t0 <= t1 ? new double[] {t0, t1} : null;
	}

	/** A tick of the smoke rolling back into what was cleared. */
	private static void refill(int s) {
		boolean left = false;
		float[] c = CLEAR[s];
		for (int i = 0; i < c.length; i++) {
			if (c[i] > 0) {
				c[i] = Math.max(0, c[i] - REFILL_PER_TICK);
				left |= c[i] > 0;
			}
		}
		CLEARING[s] = left;
		write(s);
	}

	/** New clouds (a grenade that has popped) get a slot and their fill; gone ones free theirs. */
	private static void track(ClientLevel level) {
		for (int s = 0; s < MAX; s++) {
			if (ENTITY[s] >= 0 && !(level.getEntity(ENTITY[s]) instanceof GrenadeEntity g && g.state() == GrenadeEntity.SMOKING)) {
				ENTITY[s] = -1;
			}
		}
		for (Entity e : level.entitiesForRendering()) {
			if (!(e instanceof GrenadeEntity g) || g.state() != GrenadeEntity.SMOKING || tracked(g.getId())) {
				continue;
			}
			int slot = -1;
			for (int s = 0; s < MAX && slot < 0; s++) {
				if (ENTITY[s] < 0) {
					slot = s;
				}
			}
			if (slot < 0) {
				return; // (all slots busy: it waits for one)
			}
			ENTITY[slot] = g.getId();
			POPPED[slot] = clock() - g.stateAge() / 20.0;
			CLEARING[slot] = false;
			fill(level, g.position(), slot);
		}
	}

	private static boolean tracked(int id) {
		for (int e : ENTITY) {
			if (e == id) {
				return true;
			}
		}
		return false;
	}

	/** The fill from the grenade at {@code at} (SmokeFill, as the server's), into slot {@code slot}'s rows of the image. */
	private static void fill(ClientLevel level, Vec3 at, int slot) {
		dev.countercraft.gun.SmokeFill.Cloud c = dev.countercraft.gun.SmokeFill.fill(level, at);
		ORIGIN[slot] = c.origin();
		REACH[slot] = c.reach();
		KIND[slot] = c.kind();
		System.arraycopy(c.bounds(), 0, BOUNDS[slot], 0, 6);
		CLEAR[slot] = new float[c.reach().length];
		DEPTH[slot] = depth(c.reach());
		write(slot);
	}

	/**
	 * Each cell's depth inside the cloud: 0 not filled, 1 filled at its rim, more further in (up to DEPTH_MAX). The smoke
	 * is drawn by this, so what pours over an edge is as solid as the rest; the fill's order only says when it shows.
	 */
	private static byte[] depth(byte[] reach) {
		int cells = reach.length;
		byte[] d = new byte[cells];
		int[] queue = new int[cells];
		int head = 0, tail = 0;
		for (int i = 0; i < cells; i++) {
			if ((reach[i] & 255) == EMPTY) {
				d[i] = 0;
				queue[tail++] = i;
			} else {
				d[i] = (byte) DEPTH_MAX;
			}
		}
		while (head < tail) {
			int i = queue[head++];
			int x = i % GX, y = i / GX % GY, z = i / (GX * GY);
			int next = d[i] + 1;
			for (int k = 0; k < 6; k++) {
				int nx = x + (k == 0 ? 1 : k == 1 ? -1 : 0), ny = y + (k == 2 ? 1 : k == 3 ? -1 : 0), nz = z + (k == 4 ? 1 : k == 5 ? -1 : 0);
				if (nx < 0 || ny < 0 || nz < 0 || nx >= GX || ny >= GY || nz >= GZ) {
					continue;
				}
				int j = nx + ny * GX + nz * GX * GY;
				if (d[j] > next) {
					d[j] = (byte) next;
					queue[tail++] = j;
				}
			}
		}
		return d;
	}

	/**
	 * Slot {@code slot}'s cells into the image: red how far along the fill reached them, green how cleared they are, blue
	 * how deep inside the cloud they are, alpha what the cell is (255 open, 128 water, 0 solid).
	 */
	private static void write(int slot) {
		if (image == null) {
			image = new NativeImage(GX * GZ, GY * MAX, false);
		}
		byte[] reach = REACH[slot];
		float[] clear = CLEAR[slot];
		byte[] depth = DEPTH[slot];
		byte[] kind = KIND[slot];
		for (int z = 0; z < GZ; z++) {
			for (int y = 0; y < GY; y++) {
				for (int x = 0; x < GX; x++) {
					int i = x + y * GX + z * GX * GY;
					int v = reach[i] & 255;
					int c = Math.round(Math.min(1f, clear[i]) * 255);
					int dp = depth[i] * 255 / DEPTH_MAX;
					int a = kind[i] == SOLID ? 0 : kind[i] == WATER ? 128 : 255;
					image.setPixel(z * GX + x, slot * GY + y, a << 24 | v << 16 | c << 8 | dp);
				}
			}
		}
		dirty = true;
	}

	private static void upload() {
		if (!dirty || image == null) {
			return;
		}
		if (texture == null) {
			texture = RenderSystem.getDevice().createTexture(() -> "countercraft smoke volumes", GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_COPY_DST,
					GpuFormat.RGBA8_UNORM, GX * GZ, GY * MAX, 1, 1);
			view = RenderSystem.getDevice().createTextureView(texture);
		}
		RenderSystem.getDevice().createCommandEncoder().writeToTexture(texture, image);
		dirty = false;
	}
}
