package dev.countercraft.client.agent;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.world.entity.player.PlayerModelType;
import net.minecraft.world.entity.player.PlayerSkin;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/**
 * A Minecraft player, from its skin, standing exactly as an agent does: Minecraft's blocky parts (head, torso, arms and
 * legs, and their outer layer) at Minecraft's size, each arm, leg and the torso split in two (at the elbow, the knee and
 * the waist) and turned along the agent's own bones in its pose, so it bends where the agent bends. Its feet stand where
 * the agent's do, its head and chest are turned as the agent's, and its arms reach to where the agent's hands are, so
 * AgentPip draws what the agent holds moved by {@link #offset}: in the figure's hands, held as the agent holds it. For the HUD paperdoll's "Minecraft Skin, Agent Pose".
 */
final class MinecraftFigure {
	/** A skin pixel (metres): Minecraft's 32-pixel-tall player as tall as an agent (1.8 m). */
	static final float PX = 1.8f / 32f;
	/** Its outer layer stands this far off the inner one (pixels, as Minecraft's: the hat's is 0.5). */
	private static final float LAYER = 0.25f;
	private static final float HAT = 0.5f;

	/**
	 * How far what the agent holds (its weapon or items, and its hands with them) moves to be in the figure's hands
	 * (agent model space, metres), after the last {@link #submit}.
	 */
	final float[] offset = new float[3];
	/**
	 * A Minecraft arm ends this far past the agent's wrist (metres): just past its fist, so what it holds comes out of the
	 * blocky hand's end, as Minecraft's own held items do (out to the fingers, a knife along the forearm was lost in it).
	 */
	private static final float FINGERS = 0.09f;
	/** What the figure holds is this much further out in front than the agent holds it (metres; its head is 0.45 deep). */
	private static final float HOLD_FORWARD = 0.12f;
	/** The figure's neck (agent model space) and its head's frame (left, up, forward) after the last submit. */
	final Matrix4f head = new Matrix4f();

	private MinecraftFigure() {
	}

	static MinecraftFigure create() {
		return new MinecraftFigure();
	}

	/** Draws the figure in the agent's pose ({@code anim}); false (nothing drawn) when a bone it needs is missing. */
	boolean submit(AgentData data, AgentModel model, AgentAnimator anim, PlayerSkin skin, PoseStack ps, SubmitNodeCollector collector, int light) {
		AgentSkeleton sk = data.skeleton();
		float[] m = anim.model;
		String[] names = {"pelvis", "spine_3", "head_0", "arm_upper_R", "arm_lower_R", "hand_R", "arm_upper_L", "arm_lower_L", "hand_L",
				"leg_upper_R", "leg_lower_R", "ankle_R", "leg_upper_L", "leg_lower_L", "ankle_L"};
		Vector3f[] b = new Vector3f[names.length];
		for (int i = 0; i < names.length; i++) {
			int k = sk.index(names[i]);
			if (k < 0) {
				return false;
			}
			b[i] = new Vector3f(m[k * 12 + 3], m[k * 12 + 7], m[k * 12 + 11]);
		}
		// the pelvis, the chest and the head turned exactly as the agent's are: each bone's turn from the agent's rest pose
		// (standing straight: +X its left, +Y up, +Z forward), as a frame {left, up, forward}
		Vector3f[] hipFrame = frame(sk, model, m, "pelvis"), chest = frame(sk, model, m, "spine_3"), headFrame = frame(sk, model, m, "head_0");
		if (hipFrame == null || chest == null || headFrame == null) {
			return false;
		}
		Vector3f worldUp = new Vector3f(0f, 1f, 0f);
		Vector3f hipLeft = across(new Vector3f(b[12]).sub(b[9]), worldUp);
		// the legs (Minecraft's: 4 x 4, 6 pixels to the knee and 6 to the foot) along the agent's, the hips as high as
		// the further-reaching foot needs to stand on the agent's ground
		Vector3f thighR = dir(b[9], b[10]), shinR = dir(b[10], b[11]), thighL = dir(b[12], b[13]), shinL = dir(b[13], b[14]);
		float reach = Math.max(-(thighR.y + shinR.y), -(thighL.y + shinL.y)) * 6f * PX;
		Vector3f hips = new Vector3f(b[0].x, reach, b[0].z);
		boolean slim = skin.model() == PlayerModelType.SLIM;
		float arm = slim ? 3f : 4f;
		var tex = skin.body().texturePath();
		Vector3f waist = hipFrame[1], up = chest[1], left = chest[0];
		Vector3f mid = new Vector3f(hips).fma(6f * PX, waist);
		Vector3f top = new Vector3f(mid).fma(6f * PX, up);
		Vector3f down = new Vector3f(up).negate(), waistDown = new Vector3f(waist).negate();
		// what the agent holds, and its hands with it, moved from its shoulders to the figure's: the arms reach to the
		// hands there (two-bone, the elbow bent the agent's way), so the figure's hands close on the grip and the
		// handguard where the agent's do
		Vector3f agentShoulders = new Vector3f(b[3]).add(b[6]).mul(0.5f);
		// (and out in front by the blocky head's extra depth: a knife raised before the chest was lost inside it)
		new Vector3f(top).sub(agentShoulders).fma(HOLD_FORWARD, chest[2]).get(offset);
		Vector3f shoulderR = new Vector3f(top).fma(-(4f + arm / 2f) * PX, left);
		Vector3f shoulderL = new Vector3f(top).fma((4f + arm / 2f) * PX, left);
		Vector3f[] armR = reach(shoulderR, b[3], b[4], b[5]);
		Vector3f[] armL = reach(shoulderL, b[6], b[7], b[8]);
		Vector3f hipR = new Vector3f(hips).fma(-2f * PX, hipLeft), hipL = new Vector3f(hips).fma(2f * PX, hipLeft);
		Vector3f kneeR = new Vector3f(hipR).fma(6f * PX, thighR), kneeL = new Vector3f(hipL).fma(6f * PX, thighL);
		Vector3f headUp = headFrame[1], headLeft = headFrame[0], headFwd = headFrame[2];
		head.set(headLeft.x, headLeft.y, headLeft.z, 0f, headUp.x, headUp.y, headUp.z, 0f, headFwd.x, headFwd.y, headFwd.z, 0f, top.x, top.y, top.z, 1f);
		collector.submitCustomGeometry(ps, RenderTypes.entityTranslucent(tex), (pose, vc) -> {
			for (int layer = 0; layer < 2; layer++) {
				float e = layer == 0 ? 0f : LAYER;
				// head and hat; the torso's two halves (pelvis to waist, waist to neck)
				rise(vc, pose, top, headUp, headLeft, 8f, 8f, 8f, layer == 0 ? 0 : 32, 0, layer == 0 ? 0f : HAT, light);
				box(vc, pose, top, down, left, 8f, 4f, 6f, 16, layer == 0 ? 16 : 32, 0, true, false, e, light);
				box(vc, pose, mid, waistDown, hipFrame[0], 8f, 4f, 6f, 16, layer == 0 ? 16 : 32, 6, false, true, e, light);
				// arms: the right's skin at (40, 16) (its sleeve under it), the left's at (32, 48) (its sleeve at 48, 48)
				box(vc, pose, shoulderR, armR[0], left, arm, 4f, 6f, 40, layer == 0 ? 16 : 32, 0, true, false, e, light);
				box(vc, pose, armR[1], armR[2], left, arm, 4f, 6f, 40, layer == 0 ? 16 : 32, 6, false, true, e, light);
				box(vc, pose, shoulderL, armL[0], left, arm, 4f, 6f, layer == 0 ? 32 : 48, 48, 0, true, false, e, light);
				box(vc, pose, armL[1], armL[2], left, arm, 4f, 6f, layer == 0 ? 32 : 48, 48, 6, false, true, e, light);
				// legs: the right's at (0, 16) (pants at 0, 32), the left's at (16, 48) (pants at 0, 48)
				box(vc, pose, hipR, thighR, hipLeft, 4f, 4f, 6f, 0, layer == 0 ? 16 : 32, 0, true, false, e, light);
				box(vc, pose, kneeR, shinR, hipLeft, 4f, 4f, 6f, 0, layer == 0 ? 16 : 32, 6, false, true, e, light);
				box(vc, pose, hipL, thighL, hipLeft, 4f, 4f, 6f, layer == 0 ? 16 : 0, 48, 0, true, false, e, light);
				box(vc, pose, kneeL, shinL, hipLeft, 4f, 4f, 6f, layer == 0 ? 16 : 0, 48, 6, false, true, e, light);
			}
		});
		return true;
	}

	/**
	 * A Minecraft arm from {@code shoulder} reaching to the agent's hand (its wrist {@code wrist} moved by {@link #offset},
	 * the arm's end {@link #FINGERS} on past it: the grip then sits in the blocky hand as in the agent's), its elbow bent
	 * toward the side the agent's ({@code elbow}, from {@code agentShoulder}) is: {the upper arm's direction, the elbow,
	 * the forearm's direction}.
	 */
	private Vector3f[] reach(Vector3f shoulder, Vector3f agentShoulder, Vector3f elbow, Vector3f wrist) {
		Vector3f fore = dir(elbow, wrist);
		Vector3f target = new Vector3f(wrist).add(offset[0], offset[1], offset[2]).fma(FINGERS, fore);
		float a = 6f * PX, c = 6f * PX;
		Vector3f d = new Vector3f(target).sub(shoulder);
		float len = Math.max(1e-3f, Math.min(d.length(), a + c - 1e-4f));
		d.normalize();
		// the elbow on the circle the two lengths allow, on the agent's elbow's side of the line
		Vector3f bend = new Vector3f(elbow).sub(new Vector3f(agentShoulder).add(wrist).mul(0.5f));
		Vector3f side = new Vector3f(bend).fma(-bend.dot(d), d);
		if (side.lengthSquared() < 1e-10f) {
			side.set(0f, 0f, -1f).fma(d.z, d); // (straight: the elbow back)
		}
		side.normalize();
		float x = len / 2f; // (equal lengths)
		float r = (float) Math.sqrt(Math.max(0f, a * a - x * x));
		Vector3f e = new Vector3f(shoulder).fma(x, d).fma(r, side);
		Vector3f end = new Vector3f(shoulder).fma(len, d);
		return new Vector3f[] {dir(shoulder, e), e, dir(e, end)};
	}

	/**
	 * A bone's frame {left, up, forward} (agent model space): its turn from the agent model's rest pose (the agent standing
	 * straight, facing +Z) applied to that pose's frame (+X, +Y, +Z); null without the bone.
	 */
	private static Vector3f[] frame(AgentSkeleton sk, AgentModel model, float[] m, String name) {
		int a = sk.index(name);
		int r = model == null ? -1 : model.index(name);
		if (a < 0 || r < 0) {
			return null;
		}
		float[] rest = model.rest;
		Vector3f[] f = new Vector3f[3];
		for (int j = 0; j < 3; j++) {
			// column j of now x rest^T (row i of now with row j of rest)
			float[] c = new float[3];
			for (int i = 0; i < 3; i++) {
				c[i] = m[a * 12 + i * 4] * rest[r * 12 + j * 4] + m[a * 12 + i * 4 + 1] * rest[r * 12 + j * 4 + 1] + m[a * 12 + i * 4 + 2] * rest[r * 12 + j * 4 + 2];
			}
			f[j] = new Vector3f(c[0], c[1], c[2]).normalize();
		}
		return f;
	}

	/** The unit direction from {@code a} to {@code b}. */
	private static Vector3f dir(Vector3f a, Vector3f b) {
		Vector3f d = new Vector3f(b).sub(a);
		return d.lengthSquared() < 1e-10f ? new Vector3f(0f, -1f, 0f) : d.normalize();
	}

	/** {@code v} made square to {@code axis} (unit): a side axis; +X when it's along {@code axis}. */
	private static Vector3f across(Vector3f v, Vector3f axis) {
		Vector3f s = new Vector3f(v).fma(-v.dot(axis), axis);
		if (s.lengthSquared() < 1e-10f) {
			s.set(1f, 0f, 0f).fma(-axis.x, axis);
		}
		return s.normalize();
	}

	/** A part that rises from {@code base} along {@code up} (the head): as {@link #box}, its top at the far end. */
	private static void rise(VertexConsumer vc, PoseStack.Pose pose, Vector3f base, Vector3f up, Vector3f left, float w, float d, float h, int u0,
			int v0, float e, int light) {
		Vector3f tip = new Vector3f(base).fma(h * PX, up);
		box(vc, pose, tip, new Vector3f(up).negate(), left, w, d, h, u0, v0, 0, true, true, e, light);
	}

	/**
	 * One block of the skin: {@code w} x {@code d} pixels across, {@code len} long from {@code top} along {@code down},
	 * its side faces from rows {@code r0} to {@code r0 + len} of the Minecraft part whose skin starts at ({@code u0},
	 * {@code v0}) (Minecraft's unwrap: the top and bottom along the first row, the right side, front, left side and back
	 * under them); {@code e}: the outer layer's inflation (pixels).
	 */
	private static void box(VertexConsumer vc, PoseStack.Pose pose, Vector3f top, Vector3f down, Vector3f left, float w, float d, float len, int u0,
			int v0, int r0, boolean topFace, boolean bottomFace, float e, int light) {
		Vector3f up = new Vector3f(down).negate();
		Vector3f x = across(left, up);
		Vector3f z = new Vector3f(x).cross(up); // forward
		Vector3f o = new Vector3f(top).fma(e * PX, up);
		float hw = (w / 2f + e) * PX, hd = (d / 2f + e) * PX, l = (len + 2f * e) * PX;
		// rows of the side faces, and the top / bottom
		float sv0 = v0 + d + r0, sv1 = sv0 + len;
		// front (+z): u from its right (-x) to its left
		quad(vc, pose, o, x, up, z, -hw, 0f, hd, hw, -l, hd, u0 + d, sv0, u0 + d + w, sv1, z, light);
		// back (-z): u from its left (+x) to its right
		quad(vc, pose, o, x, up, z, hw, 0f, -hd, -hw, -l, -hd, u0 + 2 * d + w, sv0, u0 + 2 * d + 2 * w, sv1, new Vector3f(z).negate(), light);
		// right side (-x): u from the back to the front
		quadSide(vc, pose, o, x, up, z, -hw, -hd, hd, 0f, -l, u0, sv0, u0 + d, sv1, new Vector3f(x).negate(), light);
		// left side (+x): u from the front to the back
		quadSide(vc, pose, o, x, up, z, hw, hd, -hd, 0f, -l, u0 + d + w, sv0, u0 + 2 * d + w, sv1, x, light);
		if (topFace) {
			// u to the left (+x), v to the front
			cap(vc, pose, o, x, up, z, 0f, hw, hd, u0 + d, v0, u0 + d + w, v0 + d, up, light);
		}
		if (bottomFace) {
			cap(vc, pose, o, x, up, z, -l, hw, hd, u0 + d + w, v0, u0 + d + 2 * w, v0 + d, new Vector3f(up).negate(), light);
		}
	}

	/** A face square to z ({@code (x0, y0, z0)} its top left as its texture's, {@code (x1, y1)} its bottom right). */
	private static void quad(VertexConsumer vc, PoseStack.Pose pose, Vector3f o, Vector3f x, Vector3f y, Vector3f z, float x0, float y0, float z0, float x1,
			float y1, float z1, float u0, float v0, float u1, float v1, Vector3f n, int light) {
		vertex(vc, pose, o, x, y, z, x0, y0, z0, u0, v0, n, light);
		vertex(vc, pose, o, x, y, z, x0, y1, z0, u0, v1, n, light);
		vertex(vc, pose, o, x, y, z, x1, y1, z1, u1, v1, n, light);
		vertex(vc, pose, o, x, y, z, x1, y0, z1, u1, v0, n, light);
	}

	/** A face square to x at {@code xs}: its texture's left edge at {@code za}, right at {@code zb}. */
	private static void quadSide(VertexConsumer vc, PoseStack.Pose pose, Vector3f o, Vector3f x, Vector3f y, Vector3f z, float xs, float za, float zb, float y0,
			float y1, float u0, float v0, float u1, float v1, Vector3f n, int light) {
		vertex(vc, pose, o, x, y, z, xs, y0, za, u0, v0, n, light);
		vertex(vc, pose, o, x, y, z, xs, y1, za, u0, v1, n, light);
		vertex(vc, pose, o, x, y, z, xs, y1, zb, u1, v1, n, light);
		vertex(vc, pose, o, x, y, z, xs, y0, zb, u1, v0, n, light);
	}

	/** A face square to y at {@code ys}: u along x, v from the back (-z) to the front. */
	private static void cap(VertexConsumer vc, PoseStack.Pose pose, Vector3f o, Vector3f x, Vector3f y, Vector3f z, float ys, float hw, float hd, float u0,
			float v0, float u1, float v1, Vector3f n, int light) {
		vertex(vc, pose, o, x, y, z, -hw, ys, -hd, u0, v0, n, light);
		vertex(vc, pose, o, x, y, z, -hw, ys, hd, u0, v1, n, light);
		vertex(vc, pose, o, x, y, z, hw, ys, hd, u1, v1, n, light);
		vertex(vc, pose, o, x, y, z, hw, ys, -hd, u1, v0, n, light);
	}

	private static void vertex(VertexConsumer vc, PoseStack.Pose pose, Vector3f o, Vector3f x, Vector3f y, Vector3f z, float a, float b, float c, float u,
			float v, Vector3f n, int light) {
		vc.addVertex(pose, o.x + x.x * a + y.x * b + z.x * c, o.y + x.y * a + y.y * b + z.y * c, o.z + x.z * a + y.z * b + z.z * c)
				.setColor(-1).setUv(u / 64f, v / 64f).setOverlay(OverlayTexture.NO_OVERLAY).setLight(light).setNormal(pose, n.x, n.y, n.z);
	}
}
