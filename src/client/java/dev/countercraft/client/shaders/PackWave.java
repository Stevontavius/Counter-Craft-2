package dev.countercraft.client.shaders;

import net.minecraft.client.Minecraft;
import org.joml.Vector4f;

/**
 * A C4's shockwave and dust for CC2 Shaders, as uniforms every pack program gets (IrisUniformsMixin): cc_waveCentre,
 * cc_waveParams, cc_waveFog, cc_waveDust and cc_waveBurn ({@link dev.countercraft.client.gpu.ShockwavePass#packWave};
 * all zero when there's none). Worked out once per frame.
 */
public final class PackWave {
	public static final int COUNT = 5;
	private static final Vector4f[] NOW = {new Vector4f(), new Vector4f(), new Vector4f(), new Vector4f(), new Vector4f()};
	private static long at;

	private PackWave() {
	}

	/** Uniform {@code i}: 0 the centre, 1 the parameters, 2 the dust's spread, 3 its colour, 4 the burning sky's. */
	public static Vector4f get(int i) {
		long now = System.nanoTime();
		if (now - at > 2_000_000L) {
			at = now;
			Minecraft mc = Minecraft.getInstance();
			float[] w = mc.level == null ? null : dev.countercraft.client.gpu.ShockwavePass.packWave(mc.gameRenderer.mainCamera().position());
			for (int k = 0; k < COUNT; k++) {
				if (w == null) {
					NOW[k].zero();
				} else {
					NOW[k].set(w[k * 4], w[k * 4 + 1], w[k * 4 + 2], w[k * 4 + 3]);
				}
			}
		}
		return NOW[i];
	}
}
