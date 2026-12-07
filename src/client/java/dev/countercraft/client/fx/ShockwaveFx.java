package dev.countercraft.client.fx;

import dev.countercraft.CounterCraft;
import dev.countercraft.gun.PlantedC4;
import dev.countercraft.net.BlastWavePayload;
import dev.countercraft.net.ShockwavePayload;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.resources.sounds.AbstractTickableSoundInstance;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.core.BlockPos;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.phys.Vec3;

/**
 * A C4's shockwave on this client.
 * <ul>
 * <li>As it goes off (BlastWavePayload): the wave, spreading through the world from the bomb in every direction (drawn
 * by {@link dev.countercraft.client.gpu.ShockwavePass}), and its rumble (c4.shockwave.rumble, built from CS2's audio),
 * coming from the bomb's side and swelling as the front closes in on you, fading once it's past.</li>
 * <li>As it reaches you, if it struck you (ShockwavePayload, timed by the server along its real path): a loud crack
 * (c4.shockwave.crack) with CS2's debris after it, and the struck effect: the screen shakes, with a quick blur easing
 * in and out.</li>
 * </ul>
 */
public final class ShockwaveFx {
	/** How long the struck effect lasts. */
	public static final double HIT_SECONDS = 0.9;
	/** The rumble swells over the front's last this-many blocks to you (about two thirds of a second). */
	private static final double RUMBLE_LEAD = 40;
	private static final RandomSource RANDOM = RandomSource.create();

	/** The grey dust the wave leaves in the air where it went clears with the black smoke: kept until it's gone. */
	public static final double DUST_SECONDS = C4Explosion.SMOKE_SECONDS;

	/**
	 * A wave on its way out (then its dust settling): where from, when (System.nanoTime), its bomb's scale (1 in
	 * Minecraft Retakes; survival and hardcore: PlantedC4.SURVIVAL_SCALE, a bigger blast and a burning sky) and the air
	 * it went off in.
	 */
	public record Wave(Vec3 centre, long start, float scale, Air air) {
		/** How far its front has got (blocks). */
		public double front() {
			return age() * PlantedC4.WAVE_SPEED;
		}

		/** How far it's heard and seen (blocks): 1.5x its damage's reach. */
		public double heard() {
			return PlantedC4.WAVE_HEARD * scale;
		}

		/** A survival bomb's (bigger, craters, sets the sky burning). */
		public boolean survival() {
			return scale > 1f;
		}

		/** Seconds since it went off. */
		public double age() {
			return (System.nanoTime() - start) / 1e9;
		}
	}

	/**
	 * The colours of a wave's dust (and of its glow while the sky burns) and of the sky it burns ({@code burn}: null, it
	 * leaves the sky as it is), by the dimension it went off in: the Overworld's grey dust and orange sky; the Nether's
	 * dust its biome's ash and its sky a deep red; the End's dust the colour of the blocks round the bomb, its sky left be.
	 */
	public record Air(float[] dust, float[] glow, float[] burn) {
		public static final Air OVERWORLD = new Air(new float[] {0.60f, 0.60f, 0.62f}, new float[] {0.78f, 0.50f, 0.30f}, new float[] {1.0f, 0.50f, 0.16f});
		private static final float[] NETHER_GLOW = {0.60f, 0.22f, 0.13f};
		private static final float[] NETHER_SKY = {0.55f, 0.06f, 0.04f};
		/** The End's dust: its blocks' map colours, this dark (end stone's pale yellow to about the Overworld dust's grey). */
		private static final float END_SHADE = 0.55f;

		static Air at(ClientLevel level, Vec3 c) {
			if (level.dimension() == Level.NETHER) {
				var b = level.getBiome(BlockPos.containing(c));
				// (darker than the Overworld's grey: the Nether's air is as lit everywhere, and dim)
				float[] dust = b.is(Biomes.CRIMSON_FOREST) ? new float[] {0.36f, 0.14f, 0.13f}
						: b.is(Biomes.WARPED_FOREST) ? new float[] {0.16f, 0.26f, 0.26f}
						: b.is(Biomes.SOUL_SAND_VALLEY) ? new float[] {0.24f, 0.28f, 0.28f}
						: b.is(Biomes.BASALT_DELTAS) ? new float[] {0.33f, 0.31f, 0.34f}
						: new float[] {0.34f, 0.18f, 0.14f}; // the wastes' netherrack (and any other Nether biome's)
				return new Air(dust, NETHER_GLOW, NETHER_SKY);
			}
			if (level.dimension() == Level.END) {
				// the blocks round the bomb and under it (end stone's if there are none: it went off over the void)
				float[] dust = {0.97f * END_SHADE, 0.91f * END_SHADE, 0.64f * END_SHADE};
				float[] sum = new float[3];
				int n = 0;
				BlockPos o = BlockPos.containing(c);
				for (BlockPos q : BlockPos.betweenClosed(o.offset(-4, -3, -4), o.offset(4, 1, 4))) {
					int col = level.getBlockState(q).getMapColor(level, q).col;
					if (col != 0) {
						sum[0] += (col >> 16 & 255) / 255f;
						sum[1] += (col >> 8 & 255) / 255f;
						sum[2] += (col & 255) / 255f;
						n++;
					}
				}
				for (int i = 0; n > 0 && i < 3; i++) {
					dust[i] = sum[i] / n * END_SHADE;
				}
				return new Air(dust, dust, null);
			}
			return OVERWORLD;
		}
	}

	private static final List<Wave> WAVES = new ArrayList<>();
	private static long hitAt = -1;
	private static float strength;
	private static Vec3 dir = new Vec3(0, 0, 1);
	private static float seed;

	private ShockwaveFx() {
	}

	/** A bomb went off: its bang, its wave, and the wave's rumble if it can reach us. */
	public static void wave(BlastWavePayload p) {
		ClientLevel level = Minecraft.getInstance().level;
		LocalPlayer pl = Minecraft.getInstance().player;
		if (pl == null || level == null) {
			return;
		}
		Vec3 centre = new Vec3(p.x(), p.y(), p.z());
		Wave w = new Wave(centre, System.nanoTime(), p.scale(), Air.at(level, centre));
		WAVES.add(w);
		C4Explosion.start(w.centre(), p.scale(), w.air().dust());
		double d = pl.getEyePosition().distanceTo(w.centre());
		float bang = bangVolume(d / p.scale()); // (a survival bomb's carries 2.5x as far)
		if (Boolean.getBoolean("countercraft.grenadeTest")) {
			boolean curve = bangVolume(0) == 1f && bangVolume(16) == 1f && Math.abs(bangVolume(96) - 0.15f) < 1e-4
					&& bangVolume(60) < bangVolume(40) && bangVolume(128) == 0f;
			CounterCraft.LOG.info("[countercraft] selftest c4_bang_range: {} here {} m: {}", curve && bang > 0 ? "PASS" : "FAIL",
					String.format("%.1f", d), String.format("%.2f", bang));
		}
		if (bang > 0f) {
			Vec3 toward = w.centre().subtract(pl.getEyePosition());
			Vec3 from = toward.lengthSqr() < 1e-6 ? pl.getEyePosition() : pl.getEyePosition().add(toward.normalize().scale(Math.min(d, 6)));
			// c4.explode's own volume (sounds.json) is 0.5: twice this is full
			sound("c4.explode", from, 2 * bang, 0);
		}
		if (d <= w.heard()) {
			Minecraft.getInstance().getSoundManager().play(new Rumble(w));
		}
	}

	/**
	 * The bang's loudness at {@code d} blocks (0..1): full within a chunk of the bomb, easing to faint (0.15) six
	 * chunks out, gone by eight. Minecraft's own fall-off went silent at about four.
	 */
	static float bangVolume(double d) {
		if (d <= 16) {
			return 1f;
		}
		if (d <= 96) {
			return (float) (1 - 0.85 * Math.pow((d - 16) / 80, 0.7));
		}
		return (float) Math.max(0, 0.15 * (1 - (d - 96) / 32));
	}

	/**
	 * The dust a wave leaves where it went (per block of the line of sight through it, at its thickest): about 40 %
	 * over 30 blocks, 80 % over 100. It clears as the black smoke does ({@link C4Explosion#smokeLeft}).
	 */
	public static final float DUST = 0.018f;

	/**
	 * What the nearest wave's dust and fire do where the camera is: its front and radius, the dust's density now, the
	 * light here (the dust bright by day, dim at night; always lit where there's no sky), how far the sky burns
	 * ({@code orange}, whatever the dimension's colour: a survival bomb's, once its front has reached you)
	 * and how much dust fills the sky around you on average ({@code skyDust}: given to Minecraft's own sky and fog
	 * colours, so the C4's translucent smoke shows the dusty, burning sky behind it).
	 */
	public record Tint(Wave wave, double front, float density, double radius, float light, float orange, float skyDust) {
		/** The dust's colour, lit as where you are (glowing with the fire while the sky burns). */
		public float[] dust() {
			float k = orange * 0.6f;
			float[] d = wave.air().dust();
			float[] g = wave.air().glow();
			return new float[] {(d[0] + (g[0] - d[0]) * k) * light, (d[1] + (g[1] - d[1]) * k) * light, (d[2] + (g[2] - d[2]) * k) * light};
		}

		/** The burning sky's colour, lit as where you are (black where it doesn't burn). */
		public float[] burn() {
			float[] b = wave.air().burn();
			float bright = 0.35f + 0.65f * light;
			return b == null ? new float[3] : new float[] {b[0] * bright, b[1] * bright, b[2] * bright};
		}

		/** Minecraft's sky or fog colour as the dust and fire turn it. */
		public float[] apply(float r, float g, float b) {
			float[] d = dust();
			r += (d[0] - r) * skyDust;
			g += (d[1] - g) * skyDust;
			b += (d[2] - b) * skyDust;
			float[] s = burn();
			float o = 0.7f * orange;
			return new float[] {r + (s[0] - r) * o, g + (s[1] - g) * o, b + (s[2] - b) * o};
		}
	}

	/** The tint where the camera is ({@code cam}), or null when no wave's dust is about. */
	public static Tint tint(Vec3 cam) {
		Minecraft mc = Minecraft.getInstance();
		if (mc.level == null) {
			return null;
		}
		Wave w = null;
		for (Wave x : waves()) {
			w = w == null || x.centre().distanceToSqr(cam) < w.centre().distanceToSqr(cam) ? x : w;
		}
		if (w == null) {
			return null;
		}
		double front = w.front();
		double left = C4Explosion.smokeLeft(w.age());
		float density = (float) (DUST * left);
		double radius = Math.min(front, w.heard());
		BlockPos at = BlockPos.containing(cam);
		// (the Nether and the End have no sky light: their air is as lit everywhere)
		boolean open = mc.level.dimensionType().hasSkyLight();
		float day = open ? 1f - mc.level.getSkyDarken() / 11f : 1f;
		float sky = open ? mc.level.getBrightness(net.minecraft.world.level.LightLayer.SKY, at) / 15f : 1f;
		float lamp = mc.level.getBrightness(net.minecraft.world.level.LightLayer.BLOCK, at) / 15f;
		float light = 0.12f + 0.88f * Math.max(sky * day, lamp * 0.7f);
		double here = cam.distanceTo(w.centre());
		float orange = 0f;
		if (w.survival() && w.air().burn() != null && here <= w.heard() && front >= here) {
			orange = (float) (Math.min(1, (front - here) / PlantedC4.WAVE_SPEED / 0.6) * left);
		}
		// inside the dust, a line of sight runs through about (radius - distance / 2) of it, on average
		float skyDust = here < radius ? (float) (1 - Math.exp(-density * (radius - 0.5 * here))) : 0f;
		return new Tint(w, front, density, radius, light, orange, skyDust);
	}

	/** The waves still spreading, or whose dust is still settling ({@link #DUST_SECONDS}). */

	public static List<Wave> waves() {
		WAVES.removeIf(w -> w.age() > DUST_SECONDS);
		return WAVES;
	}

	/** The wave reached us. */
	public static void on(ShockwavePayload p) {
		LocalPlayer pl = Minecraft.getInstance().player;
		if (pl == null) {
			return;
		}
		if (Boolean.getBoolean("countercraft.grenadeTest")) {
			CounterCraft.LOG.info("[countercraft] selftest c4_shockwave_reached: {} strike={} loudness={}", p.loudness() > 0 ? "PASS" : "FAIL",
					String.format("%.2f", p.strike()), String.format("%.2f", p.loudness()));
		}
		if (p.strike() <= 0f) {
			return; // it went past (the rumble says so): only a hit cracks
		}
		Vec3 d = new Vec3(p.dx(), p.dy(), p.dz());
		Vec3 eye = pl.getEyePosition();
		Vec3 from = eye.subtract(d.scale(3));
		// in the blast, the full crack and debris raining down; past it (no damage) a weaker crack, fainter further out
		boolean blast = p.strike() >= PlantedC4.STRUCK_EDGE;
		sound("c4.shockwave.crack", from, blast ? 0.75 + 0.25 * p.strike() : 0.75 * (0.35 + 0.65 * p.strike() / PlantedC4.STRUCK_EDGE), 0);
		if (blast) {
			sound("c4.shockwave.debris", eye, 1.0, 2);
		}
		if (hitTime() < 0 || p.strike() >= strength) {
			hitAt = System.nanoTime();
			strength = p.strike();
			dir = d;
			seed = RANDOM.nextFloat() * 100f;
		}
	}

	/** Seconds since it struck you, or -1 when the struck effect isn't running. */
	public static double hitTime() {
		if (hitAt < 0) {
			return -1;
		}
		double t = (System.nanoTime() - hitAt) / 1e9;
		return t > HIT_SECONDS ? -1 : t;
	}

	public static float strength() {
		return strength;
	}

	/** Which way the wave was going where it struck you (a unit vector). */
	public static Vec3 direction() {
		return dir;
	}

	public static float seed() {
		return seed;
	}

	/**
	 * Positioned for direction, without Minecraft's distance attenuation (the loudness is worked out here). The volume
	 * multiplies the sound's own (sounds.json); Minecraft caps the result at full.
	 */
	private static void sound(String id, Vec3 at, double volume, int delayTicks) {
		Minecraft.getInstance().getSoundManager().play(new SimpleSoundInstance(CounterCraft.id(id), SoundSource.BLOCKS,
				(float) volume, 1f, RANDOM, false, delayTicks, SoundInstance.Attenuation.NONE, at.x, at.y, at.z, false));
	}

	/**
	 * The rumble of a wave on its way: a loop from the bomb's side, silent until the front is {@link #RUMBLE_LEAD}
	 * blocks out, then swelling (and rising in pitch) as it closes in, quieter the further you are from the bomb; once
	 * the front has passed it dies away over half a second.
	 */
	private static final class Rumble extends AbstractTickableSoundInstance {
		private final Wave wave;

		Rumble(Wave wave) {
			super(SoundEvent.createVariableRangeEvent(CounterCraft.id("c4.shockwave.rumble")), SoundSource.BLOCKS, SoundInstance.createUnseededRandom());
			this.wave = wave;
			this.looping = true;
			this.attenuation = SoundInstance.Attenuation.NONE;
			this.volume = 0.001f;
			place();
		}

		private void place() {
			LocalPlayer p = Minecraft.getInstance().player;
			if (p == null) {
				return;
			}
			Vec3 eye = p.getEyePosition();
			Vec3 toward = wave.centre().subtract(eye);
			Vec3 at = toward.lengthSqr() < 1e-6 ? eye : eye.add(toward.normalize().scale(3));
			x = at.x;
			y = at.y;
			z = at.z;
		}

		@Override
		public void tick() {
			LocalPlayer p = Minecraft.getInstance().player;
			if (p == null) {
				stop();
				return;
			}
			place();
			double d = p.getEyePosition().distanceTo(wave.centre());
			double ahead = d - wave.front();
			float far = (float) Math.max(0.2, 1 - d / wave.heard());
			if (ahead > 0) {
				float k = (float) Math.max(0, 1 - ahead / (RUMBLE_LEAD * Math.sqrt(wave.scale())));
				volume = Math.max(0.001f, far * k * k);
				pitch = 0.75f + 0.25f * k;
			} else {
				double since = -ahead / PlantedC4.WAVE_SPEED;
				volume = Math.max(0.001f, far * (float) Math.max(0, 1 - since / 0.5));
				if (since > 0.5) {
					stop();
				}
			}
		}
	}
}
