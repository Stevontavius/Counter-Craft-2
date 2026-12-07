package dev.countercraft.client.fx;

import dev.countercraft.gun.PlantedC4;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.SingleQuadParticle;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ParticleStatus;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/**
 * A C4 going off, as Minecraft would draw it, only far bigger: Minecraft's own particle art throughout (its explosion
 * puffs, its flame, its campfire smoke, its lava embers and block debris), each in Minecraft's pixels, scaled up.
 * <ul>
 * <li>The blast (the first third of a second): yellow-hot explosion puffs bursting out to 14 blocks.</li>
 * <li>The fireball (the first second): big flames rolling out and up into a column, mushrooming at the top, cooling from
 * yellow through orange and red to soot as they go.</li>
 * <li>Embers and debris: lava sparks arcing out, and the ground the bomb lay on, broken and flung.</li>
 * <li>Black smoke: a dark column about 30 blocks high and its cap, growing, rising, drifting with the wind and clearing
 * gradually over 20 to 30 s.</li>
 * </ul>
 * A survival bomb's ({@code scale} 2.5: Minecraft Retakes' is 1) is a catastrophe: a blinding flash, a fireball and
 * debris 2.5 times as wide, a column of fire climbing twice as high and burning twice as long, a surge of dust
 * rolling out along the ground, twice the black smoke rising 75 blocks, and embers and flames licking up across the
 * crater for ten seconds. Its smoke clears on the same schedule ({@link #smokeLeft}).
 * <p>Client side, from BlastWavePayload (everyone who can see or hear it), so it's seen from afar; fewer particles at
 * Minecraft's Decreased / Minimal particle settings.</p>
 */
public final class C4Explosion {
	private static final int FULL_BRIGHT = 0xF000F0;
	private static final List<C4Explosion> LIVE = new ArrayList<>();
	/** The black smoke: puffed out from this tick to that after the blast, each puff lasting between these (ticks). */
	private static final int SMOKE_FROM = 3;
	private static final int SMOKE_TO = 80;
	private static final int SMOKE_LIFE_MIN = 400;
	private static final int SMOKE_LIFE_MAX = 600;
	/** When the last of the smoke has cleared (seconds after the blast). */
	public static final double SMOKE_SECONDS = (SMOKE_TO + SMOKE_LIFE_MAX) / 20.0;

	/**
	 * How much of the black smoke is left, seconds after the blast: 1 while it's all there, easing to 0 as it clears (its
	 * puffs' fade, (1 - age / life)^1.6, averaged over when they were puffed out and how long they last).
	 */
	public static double smokeLeft(double seconds) {
		double sum = 0;
		int n = 0;
		for (int e = SMOKE_FROM; e < SMOKE_TO; e += 7) {
			for (int life = SMOKE_LIFE_MIN; life <= SMOKE_LIFE_MAX; life += 50) {
				double t = (seconds * 20 - e) / life;
				sum += t <= 0 ? 1 : t >= 1 ? 0 : Math.pow(1 - t, 1.6);
				n++;
			}
		}
		return sum / n;
	}

	private final Vec3 c;
	private final RandomSource random = RandomSource.create();
	private final float density;
	/** Its bomb's scale: 1 in Minecraft Retakes, 2.5 in survival (see the class). */
	private final float g;
	private final boolean big;
	/** The surge's dust colour (ShockwaveFx.Air: the dimension's). */
	private final float[] dust;
	private final Vec3 wind;
	private int age;

	private C4Explosion(Vec3 centre, float density, float scale, float[] dust) {
		this.c = centre;
		this.density = density;
		this.g = scale;
		this.big = scale > 1f;
		this.dust = dust;
		double a = random.nextDouble() * Math.PI * 2;
		this.wind = new Vec3(Math.cos(a), 0, Math.sin(a)).scale(0.012 + random.nextDouble() * 0.01);
	}

	public static void start(Vec3 centre, float scale, float[] dust) {
		Minecraft mc = Minecraft.getInstance();
		ParticleStatus s = mc.options.particles().get();
		float density = s == ParticleStatus.MINIMAL ? 0.25f : s == ParticleStatus.DECREASED ? 0.55f : 1f;
		LIVE.add(new C4Explosion(centre, density, scale, dust));
	}

	/** Client tick: each explosion's next particles. */
	public static void tick(Minecraft mc) {
		if (mc.level == null || mc.isPaused()) {
			if (mc.level == null) {
				LIVE.clear();
			}
			return;
		}
		for (Iterator<C4Explosion> it = LIVE.iterator(); it.hasNext(); ) {
			if (it.next().step(mc.level)) {
				it.remove();
			}
		}
	}

	/** Minecraft's particle atlas (looked up each time: a resource reload replaces it). */
	private static TextureAtlas particleAtlas() {
		var atlases = Minecraft.getInstance().getAtlasManager();
		try {
			return atlases.getAtlasOrThrow(net.minecraft.data.AtlasIds.PARTICLES);
		} catch (RuntimeException e) {
			return atlases.getAtlasOrThrow(TextureAtlas.LOCATION_PARTICLES);
		}
	}

	private int n(int count) {
		return Math.max(1, Math.round(count * density));
	}

	private double r(double a, double b) {
		return a + random.nextDouble() * (b - a);
	}

	/** A random direction, flattened toward the ground by {@code flat} (0: a sphere). */
	private Vec3 dir(double flat) {
		double u = random.nextDouble() * 2 - 1;
		double a = random.nextDouble() * Math.PI * 2;
		double s = Math.sqrt(1 - u * u);
		return new Vec3(Math.cos(a) * s, Math.abs(u) * (1 - flat) + 0.05, Math.sin(a) * s);
	}

	/** One tick of it: true once it has nothing left to spawn. */
	private boolean step(ClientLevel level) {
		int t = age++;
		TextureAtlas sprites = particleAtlas();
		var engine = Minecraft.getInstance().particleEngine;
		// a survival bomb: g wider and higher, ~2x the particles, sizes up by g^0.7
		float more = big ? 2.2f : 1f;
		float grow = (float) Math.pow(g, 0.7);
		int fire = big ? 40 : 20;
		if (t == 0) {
			if (big) {
				// the flash: a burst of white-hot puffs filling the middle
				for (int i = 0; i < n(28); i++) {
					Vec3 d = dir(0.2);
					engine.add(new Puff(level, c.add(d.scale(r(0, 9))), d.scale(r(0.2, 0.6)), sprites, (float) r(16, 28), random.nextInt(3)));
				}
			}
			// the blast: white-hot puffs, bursting out
			for (int i = 0; i < n(Math.round(110 * more)); i++) {
				Vec3 d = dir(0.35);
				double dist = r(0, 6 * g);
				engine.add(new Puff(level, c.add(d.scale(dist)), d.scale(r(0.35, 0.8) * g), sprites, (float) r(5, 10) * grow, random.nextInt(4)));
			}
			// embers and the broken ground
			for (int i = 0; i < n(Math.round(90 * more)); i++) {
				Vec3 d = dir(0.2);
				double k = Math.sqrt(g);
				level.addAlwaysVisibleParticle(ParticleTypes.LAVA, true, c.x, c.y + 0.5, c.z, d.x * r(0.3, 0.9) * k, r(0.4, 1.0) * k, d.z * r(0.3, 0.9) * k);
			}
			BlockState ground = level.getBlockState(BlockPos.containing(c.x, c.y - 0.6, c.z));
			if (!ground.isAir()) {
				for (int i = 0; i < n(Math.round(160 * more)); i++) {
					Vec3 d = dir(0.4);
					level.addAlwaysVisibleParticle(new BlockParticleOption(ParticleTypes.BLOCK, ground), true, c.x + d.x, c.y + 0.3, c.z + d.z,
							d.x * r(0.4, 1.6) * grow, r(0.3, 1.2) * grow, d.z * r(0.4, 1.6) * grow);
				}
			}
		}
		if (t < (big ? 10 : 6)) {
			// more puffs as the blast grows out to 14 blocks (a survival bomb's, 35)
			for (int i = 0; i < n(Math.round(26 * more)); i++) {
				Vec3 d = dir(0.3);
				double dist = r(3, 4 + t * 2) * g * (big ? 0.6 : 1);
				engine.add(new Puff(level, c.add(d.scale(dist)), d.scale(r(0.15, 0.4) * g), sprites, (float) r(4, 8) * grow, random.nextInt(4)));
			}
		}
		if (t < fire) {
			// the fireball: flames rolling out low and wide, and up into a column that mushrooms at the top
			for (int i = 0; i < n(Math.round(40 * more)); i++) {
				Vec3 d = dir(0.55);
				engine.add(new Flame(level, c.add(d.scale(r(1, 6) * g)), d.scale(r(0.3, 0.85) * grow).add(0, r(0, 0.12) * g, 0),
						sprites, (float) r(1.8, 4) * grow, (int) (r(22, 44) * (big ? 1.3 : 1)), 0.9f));
			}
			for (int i = 0; i < n(Math.round(14 * more)); i++) {
				double a = random.nextDouble() * Math.PI * 2;
				double rr = r(0, 3.5) * g;
				engine.add(new Flame(level, c.add(Math.cos(a) * rr, r(0, 3) * g, Math.sin(a) * rr),
						new Vec3(Math.cos(a) * 0.04, r(0.75, 1.15) * grow, Math.sin(a) * 0.04), sprites, (float) r(2.4, 4.6) * grow,
						(int) (r(32, 50) * (big ? 1.4 : 1)), 0.95f));
			}
		}
		if (big && t < 12) {
			// the base surge: dust rolling out fast along the ground
			for (int i = 0; i < n(30); i++) {
				double a = random.nextDouble() * Math.PI * 2;
				Vec3 out = new Vec3(Math.cos(a), 0, Math.sin(a));
				engine.add(new Smoke(level, c.add(out.scale(r(4, 10))).add(0, r(0, 2), 0), out.scale(r(0.9, 1.6)).add(0, r(0, 0.05), 0), wind,
						sprites, random.nextInt(12), (float) r(4, 8), (int) r(200, 320), dust));
			}
		}
		if (big && t >= 20 && t < 220) {
			// the crater still burning: embers spitting and flames licking up across it
			double span = PlantedC4.CERTAIN_DEATH * g * 0.8;
			for (int i = 0; i < n(t < 120 ? 6 : 2); i++) {
				double a = random.nextDouble() * Math.PI * 2;
				double rr = Math.sqrt(random.nextDouble()) * span;
				Vec3 at = c.add(Math.cos(a) * rr, r(-6, 1), Math.sin(a) * rr);
				if (random.nextBoolean()) {
					level.addAlwaysVisibleParticle(ParticleTypes.LAVA, true, at.x, at.y, at.z, 0, 0, 0);
				} else {
					engine.add(new Flame(level, at, new Vec3(0, r(0.05, 0.2), 0), sprites, (float) r(0.8, 2.2), (int) r(20, 40), 0.92f));
				}
			}
		}
		if (t >= SMOKE_FROM && t < SMOKE_TO) {
			// the black smoke: low and wide at first, then the column and its cap
			int count = t < 25 ? n(Math.round(14 * more)) : n(Math.round(6 * more));
			double top = 30 * g;
			for (int i = 0; i < count; i++) {
				Vec3 at;
				Vec3 v;
				double kind = random.nextDouble();
				if (kind < 0.35 && t < 30) {
					Vec3 d = dir(0.8);
					at = c.add(d.scale(r(3, 15) * g));
					v = d.scale(r(0.02, 0.06)).add(0, r(0.02, 0.06), 0);
				} else if (kind < 0.7) {
					double a = random.nextDouble() * Math.PI * 2;
					double rr = r(0, 5.5) * grow;
					at = c.add(Math.cos(a) * rr, r(0, Math.min(top, (5 + t * 0.8) * g)), Math.sin(a) * rr);
					v = new Vec3(Math.cos(a) * 0.01, r(0.07, 0.16) * grow, Math.sin(a) * 0.01);
				} else {
					double a = random.nextDouble() * Math.PI * 2;
					double rr = r(0, Math.min(16, 4 + t * 0.35)) * g;
					at = c.add(Math.cos(a) * rr, Math.min(top, (8 + t * 0.8) * g) + r(-3, 4) * g, Math.sin(a) * rr);
					v = new Vec3(Math.cos(a) * 0.04, r(0.02, 0.07), Math.sin(a) * 0.04);
				}
				engine.add(new Smoke(level, at, v, wind, sprites, random.nextInt(12), (float) r(3, 6) * (big ? 1.6f : 1f),
						(int) r(SMOKE_LIFE_MIN, SMOKE_LIFE_MAX), null));
			}
		}
		return t >= (big ? 220 : SMOKE_TO);
	}

	/** Minecraft's explosion puff (its 16 frames), huge, yellow-hot cooling to orange, glowing. */
	private static final class Puff extends SingleQuadParticle {
		private final TextureAtlas atlas;

		Puff(ClientLevel level, Vec3 at, Vec3 v, TextureAtlas atlas, float size, int delay) {
			super(level, at.x, at.y, at.z, atlas.getSprite(Identifier.withDefaultNamespace("explosion_0")));
			this.atlas = atlas;
			this.xd = v.x;
			this.yd = v.y;
			this.zd = v.z;
			this.quadSize = size;
			this.lifetime = 14 + delay * 2;
			this.hasPhysics = false;
			this.friction = 0.82f;
			this.gravity = -0.01f;
			this.rCol = 1f;
			this.gCol = 0.92f;
			this.bCol = 0.5f;
		}

		@Override
		public void tick() {
			super.tick();
			float t = (float) age / lifetime;
			setSprite(atlas.getSprite(Identifier.withDefaultNamespace("explosion_" + Math.min(15, (int) (t * 16)))));
			// yellow-hot to orange
			gCol = 0.92f - 0.55f * t;
			bCol = 0.5f - 0.45f * t;
		}

		@Override
		public int getLightCoords(float partialTick) {
			return FULL_BRIGHT;
		}

		@Override
		protected Layer getLayer() {
			return Layer.OPAQUE;
		}
	}

	/** Minecraft's flame, blown up: rolling out and rising, cooling yellow, orange, red, then soot. */
	private static final class Flame extends SingleQuadParticle {
		private final float size;

		Flame(ClientLevel level, Vec3 at, Vec3 v, TextureAtlas atlas, float size, int life, float drag) {
			super(level, at.x, at.y, at.z, atlas.getSprite(Identifier.withDefaultNamespace("flame")));
			this.xd = v.x;
			this.yd = v.y;
			this.zd = v.z;
			this.size = size;
			this.quadSize = size;
			this.lifetime = life;
			this.hasPhysics = false;
			this.friction = drag;
			this.gravity = -0.012f;
			this.roll = this.oRoll = (float) (level.getRandom().nextFloat() * Math.PI * 2);
		}

		@Override
		public void tick() {
			super.tick();
			float t = (float) age / lifetime;
			// yellow-white, orange, deep red, then soot
			rCol = t < 0.7f ? 1f : 1f - (t - 0.7f) / 0.3f * 0.8f;
			gCol = t < 0.25f ? 1f - t * 1.2f : Math.max(0.15f, 0.7f - (t - 0.25f) * 1.3f);
			bCol = t < 0.15f ? 0.8f - t * 4f : 0.1f;
			quadSize = size * (1f + 0.6f * t) * (t > 0.85f ? (1 - t) / 0.15f : 1f);
		}

		@Override
		public int getLightCoords(float partialTick) {
			return FULL_BRIGHT;
		}

		@Override
		protected Layer getLayer() {
			return Layer.OPAQUE;
		}
	}

	/** Minecraft's campfire smoke, black (or the surge's dust): growing, rising and drifting, and thinning out until it's gone. */
	private static final class Smoke extends SingleQuadParticle {
		private final float start;
		private final Vec3 wind;

		Smoke(ClientLevel level, Vec3 at, Vec3 v, Vec3 wind, TextureAtlas atlas, int frame, float size, int life, float[] dust) {
			super(level, at.x, at.y, at.z, atlas.getSprite(Identifier.withDefaultNamespace("big_smoke_" + frame)));
			this.xd = v.x;
			this.yd = v.y;
			this.zd = v.z;
			this.wind = wind;
			this.start = size;
			this.quadSize = size;
			this.lifetime = life;
			this.hasPhysics = false;
			this.friction = 0.96f;
			this.gravity = 0f;
			// black smoke; the base surge's dust grey in the Overworld, the dimension's colour elsewhere
			float shade = dust != null ? 0.38f + level.getRandom().nextFloat() * 0.14f : 0.05f + level.getRandom().nextFloat() * 0.1f;
			float[] grey = ShockwaveFx.Air.OVERWORLD.dust();
			this.rCol = dust == null ? shade : Math.min(1f, shade * dust[0] / grey[0]);
			this.gCol = dust == null ? shade : Math.min(1f, shade * dust[1] / grey[1]);
			this.bCol = dust == null ? shade : Math.min(1f, shade * dust[2] / grey[2]);
			this.alpha = 0.95f;
			this.roll = this.oRoll = (float) (level.getRandom().nextFloat() * Math.PI * 2);
		}

		@Override
		public void tick() {
			super.tick();
			float t = (float) age / lifetime;
			xd += wind.x * 0.05;
			zd += wind.z * 0.05;
			yd = Math.max(yd, 0.012); // it keeps rising, slower and slower
			quadSize = start * (1f + 1.8f * t);
			alpha = 0.95f * (float) Math.pow(1 - t, 1.6);
			oRoll = roll;
			roll += 0.002f;
		}

		@Override
		protected Layer getLayer() {
			return Layer.TRANSLUCENT;
		}
	}
}
