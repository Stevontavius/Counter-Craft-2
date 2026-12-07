package dev.countercraft.client.fx;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.countercraft.CounterCraft;
import dev.countercraft.gun.GrenadeEntity;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3fc;

/**
 * Smoke grenades' clouds under another shader pack (which the volumes' ray march can't reach: SmokeVolumes draws them
 * without shaders and in CC2 Shaders): soft grey smoke filling a dome, building up in a moment, churning slowly and
 * thinning out at the end, made of CS2's own smoke puffs (the asset pack's textures/fx/smoke_0..7, its
 * smokeloop sequence: white smoke on black, its brightness the smoke's cover). They were Minecraft's campfire smoke,
 * 16-pixel art blown up to cloud size: blocky, brown and hard-edged. APPROXIMATION: CS2's smoke is a volume its own code
 * simulates; these are billboards in its shape and timing, set by eye.
 */
public final class SmokeClouds {
	/** The puffs, side by side in one texture (so one sorted draw), alpha their cover. */
	private static final Identifier ATLAS = CounterCraft.id("dynamic/smoke_puffs");
	private static final int FRAMES = 8;
	private static final int CELL = 128;
	/** Puffs per cloud; their size (blocks across, the smallest and how much bigger they get). */
	private static final int PUFFS = 72;
	private static final float PUFF_SIZE = 2.2f;
	private static final float PUFF_SIZE_MORE = 1.2f;
	/** How dense a puff's middle is, and how grey the smoke (by eye: CS2's light grey cloud). */
	private static final float PUFF_ALPHA = 0.8f;
	private static final float GREY = 0.8f;
	/** Seconds the cloud takes to spread out from the grenade, and to thin out at the end of its 18. */
	private static final double GROW_SECONDS = 1.5;
	private static final double FADE_SECONDS = 3.0;
	private static DynamicTexture texture;

	private SmokeClouds() {
	}

	/** Resource reload: the puffs' texture, from the asset pack's CS2 smoke (a soft round puff when it's missing). */
	public static void reload(ResourceManager rm) {
		NativeImage atlas = new NativeImage(FRAMES * CELL, CELL, true);
		Random noise = new Random(7);
		for (int f = 0; f < FRAMES; f++) {
			NativeImage src = null;
			try (InputStream in = rm.open(CounterCraft.id("textures/fx/smoke_" + f + ".png"))) {
				src = NativeImage.read(in);
			} catch (Exception e) {
				// no CS2 pack: the fallback puff below
			}
			float max = 1e-3f;
			float[] cover = new float[CELL * CELL];
			for (int y = 0; y < CELL; y++) {
				for (int x = 0; x < CELL; x++) {
					float c;
					if (src != null) {
						int p = src.getPixel(x * src.getWidth() / CELL, y * src.getHeight() / CELL);
						c = ((p >> 16 & 255) + (p >> 8 & 255) + (p & 255)) / 765f;
					} else {
						float dx = (x + 0.5f) / CELL * 2 - 1, dy = (y + 0.5f) / CELL * 2 - 1;
						c = Math.max(0f, 1f - (float) Math.sqrt(dx * dx + dy * dy)) * (0.8f + 0.2f * noise.nextFloat());
					}
					cover[y * CELL + x] = c;
					max = Math.max(max, c);
				}
			}
			for (int y = 0; y < CELL; y++) {
				for (int x = 0; x < CELL; x++) {
					// (the cell's border fades to nothing, so no puff ever shows a square edge)
					float ex = Math.min(x, CELL - 1 - x) / (CELL * 0.12f), ey = Math.min(y, CELL - 1 - y) / (CELL * 0.12f);
					float edge = Math.min(1f, Math.min(ex, ey));
					// (the faintest wisps cut to nothing: with a shader pack the cloud writes depth, and they'd hide the
					// clouds and water behind them)
					float a0 = Math.max(0f, (Math.min(1f, cover[y * CELL + x] / max) * edge - 0.08f) / 0.92f);
					int a = Math.round(a0 * 255);
					atlas.setPixel(f * CELL + x, y, a << 24 | 0xFFFFFF);
				}
			}
			if (src != null) {
				src.close();
			}
		}
		if (texture != null) {
			texture.close();
		}
		texture = new DynamicTexture(() -> "countercraft smoke puffs", atlas);
		Minecraft.getInstance().getTextureManager().register(ATLAS, texture);
	}

	/** The smoke grenades' clouds this frame. */
	public static void submit(LevelRenderContext ctx) {
		Minecraft mc = Minecraft.getInstance();
		if (mc.level == null || texture == null || !dev.countercraft.client.shaders.CcShaders.packInUse()
				|| dev.countercraft.client.shaders.CcShaders.enabled() || dev.countercraft.client.shaders.CcShaders.shadowPass()) {
			return; // (only another pack's; in its shadow pass the puffs shadowed each other: a dark cloud)
		}
		float partial = mc.getDeltaTracker().getGameTimeDeltaPartialTick(false);
		Camera cam = mc.gameRenderer.mainCamera();
		Vec3 eye = cam.position();
		List<float[]> puffs = new ArrayList<>();
		for (Entity e : mc.level.entitiesForRendering()) {
			if (e instanceof GrenadeEntity g && g.state() == GrenadeEntity.SMOKING) {
				cloud(g, partial, eye, puffs);
			}
		}
		if (puffs.isEmpty()) {
			return;
		}
		Vector3fc l = cam.leftVector(), u = cam.upVector();
		float rx = -l.x(), ry = -l.y(), rz = -l.z();
		float ux = u.x(), uy = u.y(), uz = u.z();
		PoseStack ps = ctx.poseStack();
		// Minecraft's translucent entities, which write depth: the pack's later passes (its clouds, water and haze) took a
		// depthless cloud for open sky and drew the sky's clouds through it
		ctx.submitNodeCollector().submitCustomGeometry(ps, net.minecraft.client.renderer.rendertype.RenderTypes.entityTranslucent(ATLAS, false), (pose, vc) -> {
			for (float[] p : puffs) {
				// a camera-facing square, turned by the puff's spin, its frame's cell of the texture
				float h = p[3] * 0.5f, c = (float) Math.cos(p[4]) * h, s = (float) Math.sin(p[4]) * h;
				float ax = rx * c + ux * s, ay = ry * c + uy * s, az = rz * c + uz * s;
				float bx = ux * c - rx * s, by = uy * c - ry * s, bz = uz * c - rz * s;
				float u0 = p[5] / FRAMES, u1 = (p[5] + 1) / FRAMES;
				int col = Math.round(Math.min(1f, p[7]) * 255) << 24 | grey(p[6]);
				int light = (int) p[8];
				vertex(pose, vc, p[0] - ax - bx, p[1] - ay - by, p[2] - az - bz, u0, 1f, col, light);
				vertex(pose, vc, p[0] + ax - bx, p[1] + ay - by, p[2] + az - bz, u1, 1f, col, light);
				vertex(pose, vc, p[0] + ax + bx, p[1] + ay + by, p[2] + az + bz, u1, 0f, col, light);
				vertex(pose, vc, p[0] - ax + bx, p[1] - ay + by, p[2] - az + bz, u0, 0f, col, light);
			}
		});
	}

	/**
	 * One cloud's puffs, camera-relative: {x, y, z, size, spin, frame, grey, alpha, light}. The same puffs every frame
	 * (seeded by the grenade), spread through the dome the server's smoke fills (GrenadeEntity.SMOKE_RADIUS round a
	 * centre SMOKE_CENTER up, flattened to 3/4 high, above the ground).
	 */
	private static void cloud(GrenadeEntity g, float partial, Vec3 eye, List<float[]> out) {
		double age = (g.stateAge() + partial) / 20.0;
		double total = g.effectSeconds();
		double grow = Math.min(1.0, 0.3 + 0.7 * age / GROW_SECONDS);
		double left = Math.max(0.0, Math.min(1.0, (total - age) / FADE_SECONDS));
		Vec3 at = g.getPosition(partial);
		Random r = new Random(g.getUUID().getLeastSignificantBits());
		for (int i = 0; i < PUFFS; i++) {
			double rr = GrenadeEntity.SMOKE_RADIUS * Math.cbrt(r.nextDouble());
			double a = r.nextDouble() * Math.PI * 2;
			double up = r.nextDouble() * 2 - 1;
			double flat = Math.sqrt(1 - up * up);
			double y = Math.max(0.4, GrenadeEntity.SMOKE_CENTER + up * rr * 0.75);
			float size = PUFF_SIZE + PUFF_SIZE_MORE * r.nextFloat();
			float spin0 = r.nextFloat() * 6.2831853f, spin = (r.nextFloat() - 0.5f) * 0.16f;
			float grey = GREY + 0.12f * (r.nextFloat() - 0.5f);
			double p1 = r.nextDouble() * 6.28, p2 = r.nextDouble() * 6.28, p3 = r.nextDouble() * 6.28;
			// spreading out from the grenade, then churning a little (blocks)
			double x = Math.cos(a) * rr * flat * grow + 0.3 * Math.sin(age * 0.4 + p1);
			double z = Math.sin(a) * rr * flat * grow + 0.3 * Math.cos(age * 0.35 + p3);
			double py = (y - 0.4) * grow + 0.4 + 0.15 * Math.sin(age * 0.3 + p2);
			Vec3 c = at.add(x, py, z);
			Vec3 rel = c.subtract(eye);
			// (right at the camera a puff would fill the view in one flat sheet: it fades out there)
			float near = (float) Math.max(0.0, Math.min(1.0, (rel.length() - 0.5) / 1.5));
			float alpha = (float) (PUFF_ALPHA * left * near);
			if (alpha <= 0.003f) {
				continue;
			}
			int light = LightCoordsUtil.getLightCoords(g.level(), BlockPos.containing(c));
			out.add(new float[] {(float) rel.x, (float) rel.y, (float) rel.z, size * (float) (0.5 + 0.5 * grow) * (float) (1 + 0.3 * (1 - left)),
					spin0 + spin * (float) age, i % FRAMES, grey, alpha, light});
		}
	}

	private static int grey(float g) {
		int v = Math.round(Math.max(0f, Math.min(1f, g)) * 255);
		return v << 16 | v << 8 | v;
	}

	private static void vertex(PoseStack.Pose pose, VertexConsumer vc, float x, float y, float z, float u, float v, int col, int light) {
		vc.addVertex(pose, x, y, z).setColor(col).setUv(u, v).setOverlay(OverlayTexture.NO_OVERLAY).setLight(light).setNormal(pose, 0f, 1f, 0f);
	}
}
