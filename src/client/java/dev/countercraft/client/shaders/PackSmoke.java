package dev.countercraft.client.shaders;

import dev.countercraft.client.fx.SmokeVolumes;
import net.minecraft.client.Minecraft;
import org.joml.Vector4f;

/**
 * Smoke grenades' clouds for CC2 Shaders, which ray-marches them in its composite (lib/smoke.glsl): uniforms every pack
 * program gets (IrisUniformsMixin: cc_smokeParams, cc_smokeBox0..3, cc_smokeLook0..3; SmokeVolumes#frame, worked out
 * once per frame) and the clouds' texture on a unit of its own for the composite passes (IrisCompositeMixin).
 */
public final class PackSmoke {
	/** Clouds the pack draws at once (the nearest... the first tracked; more are rare). */
	public static final int MAX = 4;
	/** The texture unit for cc_smokeTex: past Iris's and the material maps' (40, 41), within GL 3.3's 48. */
	private static final int UNIT = 42;
	private static final Vector4f[] NOW = new Vector4f[1 + MAX * 4];
	private static final float[] BOX = new float[MAX * 4];
	private static final float[] LOOK = new float[MAX * 4];
	private static final float[] LO = new float[MAX * 4];
	private static final float[] HI = new float[MAX * 4];
	private static long at;

	static {
		for (int i = 0; i < NOW.length; i++) {
			NOW[i] = new Vector4f();
		}
	}

	private PackSmoke() {
	}

	/** Uniform {@code i}: 0 the parameters, 1..4 the clouds' boxes, 5..8 their looks, 9..12 / 13..16 their bounds. */
	public static Vector4f get(int i) {
		long now = System.nanoTime();
		if (now - at > 2_000_000L) {
			at = now;
			Minecraft mc = Minecraft.getInstance();
			int n = mc.level == null ? 0 : SmokeVolumes.frame(mc.gameRenderer.mainCamera().position(),
					mc.getDeltaTracker().getGameTimeDeltaPartialTick(false), BOX, LOOK, LO, HI, MAX);
			NOW[0].set(n, (float) (SmokeVolumes.clock() % 10000.0), 0f, 0f);
			for (int k = 0; k < MAX; k++) {
				NOW[1 + k].set(BOX[k * 4], BOX[k * 4 + 1], BOX[k * 4 + 2], BOX[k * 4 + 3]);
				NOW[1 + MAX + k].set(LOOK[k * 4], LOOK[k * 4 + 1], LOOK[k * 4 + 2], LOOK[k * 4 + 3]);
				NOW[1 + MAX * 2 + k].set(LO[k * 4], LO[k * 4 + 1], LO[k * 4 + 2], 0f);
				NOW[1 + MAX * 3 + k].set(HI[k * 4], HI[k * 4 + 1], HI[k * 4 + 2], 0f);
			}
		}
		return NOW[i];
	}

	/**
	 * A composite pass is about to draw with these GL programs: the clouds' texture on its unit, the samplers set (every
	 * time: remembering which programs were set by their GL ids broke in a new dimension, whose pipeline reuses the freed
	 * ids, so a Nether program read another texture and drew every cloud as a solid block).
	 */
	public static void bind(int[] programs) {
		int texture = SmokeVolumes.glId();
		if (texture == 0) {
			return;
		}
		for (int p : programs) {
			if (p > 0) {
				dev.countercraft.client.gpu.GpuAgents.samplerUnit(p, "cc_smokeTex", UNIT);
			}
		}
		dev.countercraft.client.gpu.GpuAgents.bindUnit(UNIT, texture);
		var sampler = com.mojang.blaze3d.systems.RenderSystem.getSamplerCache()
				.getClampToEdge(com.mojang.renderpearl.api.textures.FilterMode.LINEAR);
		if (sampler instanceof com.mojang.renderpearl.backend.opengl.GlSampler gs) {
			org.lwjgl.opengl.GL33C.glBindSampler(UNIT, gs.getId());
		}
	}
}
