package dev.countercraft.client.fx;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ColorParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/**
 * An HE grenade's blast the way CS2 draws it, in Minecraft's own sprites (HeBlastPayload): a white-hot flash, a quick
 * fireball, sparks flung out and embers falling, a puff of dark smoke that hangs, the floor's dust thrown up in a ring,
 * and a moment of light round it. Every particle is Always Visible, so the blast shows across the map (the payload
 * reaches 256 blocks, past the 32 Minecraft's own particles carry). In water: a burst of bubbles and a spout instead.
 * APPROXIMATION: CS2's explosion is its own particle system; counts and speeds are set by eye.
 */
public final class HeBlastFx {
	private HeBlastFx() {
	}

	public static void spawn(Vec3 at, boolean wet) {
		ClientLevel level = Minecraft.getInstance().level;
		if (level == null) {
			return;
		}
		RandomSource r = level.getRandom();
		MuzzleLight.flash(at);
		if (wet) {
			for (int i = 0; i < 90; i++) {
				Vec3 v = dir(r).scale(0.2 + r.nextDouble() * 0.4);
				level.addAlwaysVisibleParticle(ParticleTypes.BUBBLE, true, at.x, at.y, at.z, v.x, Math.abs(v.y) + 0.1, v.z);
			}
			for (int i = 0; i < 40; i++) {
				level.addAlwaysVisibleParticle(ParticleTypes.SPLASH, true, at.x + (r.nextDouble() - 0.5) * 2, at.y + 1, at.z + (r.nextDouble() - 0.5) * 2,
						0, 0.5 + r.nextDouble() * 0.5, 0);
			}
			return;
		}
		// the flash: white-hot, then the fireball over it
		level.addAlwaysVisibleParticle(ColorParticleOption.create(ParticleTypes.FLASH, 1f, 0.92f, 0.75f), true, at.x, at.y + 0.3, at.z, 0, 0, 0);
		// the fireball: a burst of flame thrown out (orange, as CS2's), its core of explosion puffs
		for (int i = 0; i < 90; i++) {
			Vec3 v = dir(r).scale(0.12 + r.nextDouble() * 0.22);
			level.addAlwaysVisibleParticle(ParticleTypes.FLAME, true, at.x, at.y + 0.5, at.z, v.x, Math.abs(v.y) * 0.7 + 0.02, v.z);
		}
		for (int i = 0; i < 4; i++) {
			Vec3 o = dir(r).scale(r.nextDouble() * 0.7);
			level.addAlwaysVisibleParticle(ParticleTypes.EXPLOSION, true, at.x + o.x, at.y + 0.5 + Math.abs(o.y), at.z + o.z, 0.4 + r.nextDouble() * 0.4, 0, 0);
		}
		// sparks flung out, embers arcing down
		for (int i = 0; i < 40; i++) {
			Vec3 v = dir(r).scale(0.35 + r.nextDouble() * 0.45);
			level.addAlwaysVisibleParticle(ParticleTypes.FIREWORK, true, at.x, at.y + 0.3, at.z, v.x, Math.abs(v.y) * 0.8, v.z);
		}
		for (int i = 0; i < 14; i++) {
			level.addAlwaysVisibleParticle(ParticleTypes.LAVA, true, at.x, at.y + 0.3, at.z, 0, 0, 0);
		}
		// dark smoke: a puff thrown out, and a cloud that hangs and rises
		for (int i = 0; i < 26; i++) {
			Vec3 v = dir(r).scale(0.06 + r.nextDouble() * 0.12);
			level.addAlwaysVisibleParticle(ParticleTypes.LARGE_SMOKE, true, at.x, at.y + 0.5, at.z, v.x, Math.abs(v.y) * 0.5 + 0.02, v.z);
		}
		for (int i = 0; i < 6; i++) {
			level.addAlwaysVisibleParticle(ParticleTypes.CAMPFIRE_COSY_SMOKE, true, at.x + (r.nextDouble() - 0.5) * 1.6, at.y + 0.6,
					at.z + (r.nextDouble() - 0.5) * 1.6, 0, 0.02 + r.nextDouble() * 0.02, 0);
		}
		// the floor's dust thrown up in a ring
		BlockState floor = level.getBlockState(BlockPos.containing(at.x, at.y - 0.3, at.z));
		if (!floor.isAir()) {
			BlockParticleOption dust = new BlockParticleOption(ParticleTypes.BLOCK, floor);
			for (int i = 0; i < 40; i++) {
				double a = r.nextDouble() * Math.PI * 2;
				double s = 0.25 + r.nextDouble() * 0.35;
				level.addAlwaysVisibleParticle(dust, true, at.x + Math.cos(a) * 0.4, at.y + 0.1, at.z + Math.sin(a) * 0.4, Math.cos(a) * s, 0.15 + r.nextDouble() * 0.25,
						Math.sin(a) * s);
			}
		}
	}

	/** A random direction. */
	private static Vec3 dir(RandomSource r) {
		double u = r.nextDouble() * 2 - 1;
		double a = r.nextDouble() * Math.PI * 2;
		double s = Math.sqrt(1 - u * u);
		return new Vec3(s * Math.cos(a), u, s * Math.sin(a));
	}
}
