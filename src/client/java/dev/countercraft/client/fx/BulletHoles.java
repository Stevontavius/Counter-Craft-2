package dev.countercraft.client.fx;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.countercraft.CounterCraft;
import dev.countercraft.client.options.CcOptions;
import dev.countercraft.movement.Surfaces;
import dev.countercraft.net.ShotFxPayload;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Random;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * CS2's bullet holes (CC2 Options > Video > Bullet Holes, off by default): where a bullet hits a block, and where it
 * comes out of one it went through (wood, leaves, iron bars), the decal CS2 puts on that surface. CS2 picks the decal
 * from the surface's impact decal group (scripts/decalgroups.vdata, weighted); the converter bakes each group's
 * decals from the user's own install (colour x ambient occlusion: Minecraft has no normal-mapped decals) and lists them
 * in decals.json. A Minecraft block's surface is the footstep one ({@link Surfaces}), refined by name (brick, tile).
 *
 * <p>Each hole lies flat on the face, at a random turn, cut to the face and the faces it continues onto (a hole at a
 * block's edge on a flat wall carries over; at an outside corner it's cut), lit by the light in front of it. It goes
 * when its block changes, and the oldest go past {@link #MAX}. Size and count are judged by eye: CS2's decal size is
 * in its game code, not the files.</p>
 */
public final class BulletHoles {
	private static final Identifier LIST = CounterCraft.id("decals.json");
	/** How many holes stay (the oldest go first). */
	private static final int MAX = 512;
	/** A hole's width in blocks (6 CS2 units across: the texture, its dust and cracks round the hole). */
	private static final double SIZE = 6 / 39.37;
	/** Drawn only this close (blocks). */
	private static final double DRAW_DISTANCE = 96;
	/** CS2's knife scuff across (blocks): a slash's and a stab's (set by eye; CS2's decal size is in its game code). */
	private static final double KNIFE_SLASH = 14 / 39.37;
	private static final double KNIFE_STAB = 8 / 39.37;
	/** How far a hole sits off its face (blocks; the decal pipeline's depth bias does the rest). */
	private static final double LIFT = 0.0015;
	private static final Random RANDOM = new Random();

	/** A decal to pick: its texture, how likely; a blood decal's CS2 world size and variance (units) and fade (start, length, s). */
	private record Option(Identifier texture, double weight, double size, double variance, float fadeStart, float fadeLength) {
	}

	/**
	 * A hole: its block (gone when that changes), its face's light position, and its polygon (x, y, z, u, v per corner,
	 * world); blood fades out as CS2's does ({@code fadeStart} s after {@code born}, over {@code fadeLength}; 0: never).
	 */
	private record Hole(BlockPos pos, BlockState state, BlockPos lightAt, Identifier texture, float[] poly, float nx, float ny, float nz, boolean blood,
			long born, float fadeStart, float fadeLength, float fadeIn) {
		/** How much of it is left (1 until it starts to fade; a spray fades in first). */
		float left(long now) {
			float age = (now - born) / 1e9f;
			float in = fadeIn > 0f ? Math.min(1f, age / fadeIn) : 1f;
			if (fadeStart <= 0f) {
				return in;
			}
			float t = age - fadeStart;
			return in * (t <= 0f ? 1f : fadeLength <= 0f ? 0f : Math.max(0f, 1f - t / fadeLength));
		}
	}

	private static volatile Map<String, List<Option>> groups = Map.of();
	private static final ArrayDeque<Hole> HOLES = new ArrayDeque<>();

	private BulletHoles() {
	}

	/** Resource reload: the decal groups the CS2 pack has (none: the option is unavailable). */
	public static void reload(ResourceManager rm) {
		Map<String, List<Option>> out = new HashMap<>();
		var res = rm.getResource(LIST);
		if (res.isPresent()) {
			try (var reader = res.get().openAsReader()) {
				JsonObject j = JsonParser.parseReader(reader).getAsJsonObject();
				for (var e : j.entrySet()) {
					List<Option> opts = new ArrayList<>();
					for (JsonElement o : e.getValue().getAsJsonArray()) {
						JsonObject oj = o.getAsJsonObject();
						var fade = oj.has("fade") ? oj.getAsJsonArray("fade") : null;
						Option opt = new Option(Identifier.parse(oj.get("texture").getAsString()), oj.get("weight").getAsDouble(),
								oj.has("size") ? oj.get("size").getAsDouble() : 0, oj.has("variance") ? oj.get("variance").getAsDouble() : 0,
								fade == null ? 0f : fade.get(0).getAsFloat(), fade == null ? 0f : fade.get(1).getAsFloat());
						opts.add(opt);
						// mipmapped (and blood smooth: its .mcmeta): Minecraft's own load has neither
						dev.countercraft.client.gpu.TextureStream.request(opt.texture());
					}
					if (!opts.isEmpty()) {
						out.put(e.getKey(), opts);
					}
				}
			} catch (Exception e) {
				CounterCraft.LOG.warn("[countercraft] unreadable {}: {}", LIST, e.toString());
			}
		}
		groups = out;
		clear();
	}

	/** The CS2 pack has bullet holes (converted by a recent enough installer). */
	public static boolean available() {
		return !groups.isEmpty();
	}

	public static void clear() {
		synchronized (HOLES) {
			HOLES.clear();
		}
	}

	/**
	 * A shot from the server: a splash where each bullet went into water, and (Bullet Holes on) a hole at each surface it
	 * crossed on its way to where it ended.
	 */
	public static void onShot(ShotFxPayload p) {
		Minecraft mc = Minecraft.getInstance();
		if (mc.level == null) {
			return;
		}
		Entity shooter = mc.level.getEntity(p.shooter());
		if (shooter == null) {
			return;
		}
		Vec3 eye = shooter.getEyePosition();
		boolean holes = CcOptions.bulletHoles() && !groups.isEmpty();
		for (Vec3 end : p.ends()) {
			splash(mc.level, shooter, eye, end);
			if (holes) {
				trace(mc.level, shooter, eye, end);
			}
		}
	}

	/** Where the line of sight from {@code from} to {@code end} first meets water before anything solid: a splash. */
	private static void splash(ClientLevel level, Entity shooter, Vec3 from, Vec3 end) {
		BlockHitResult w = level.clip(new ClipContext(from, end, ClipContext.Block.COLLIDER, ClipContext.Fluid.WATER, shooter));
		if (w.getType() == HitResult.Type.MISS || w.isInside() || !level.getFluidState(w.getBlockPos()).is(net.minecraft.tags.FluidTags.WATER)) {
			return;
		}
		Vec3 at = w.getLocation();
		for (int i = 0; i < 18; i++) {
			level.addParticle(net.minecraft.core.particles.ParticleTypes.SPLASH, at.x + (RANDOM.nextDouble() - 0.5) * 0.3, at.y + 0.05,
					at.z + (RANDOM.nextDouble() - 0.5) * 0.3, (RANDOM.nextDouble() - 0.5) * 0.2, 0.25 + RANDOM.nextDouble() * 0.2, (RANDOM.nextDouble() - 0.5) * 0.2);
		}
		for (int i = 0; i < 6; i++) {
			level.addParticle(net.minecraft.core.particles.ParticleTypes.BUBBLE, at.x + (RANDOM.nextDouble() - 0.5) * 0.2, at.y - 0.2 - RANDOM.nextDouble() * 0.4,
					at.z + (RANDOM.nextDouble() - 0.5) * 0.2, 0, 0.05, 0);
		}
		level.playLocalSound(at.x, at.y, at.z, net.minecraft.sounds.SoundEvents.GENERIC_SPLASH, net.minecraft.sounds.SoundSource.PLAYERS, 0.25f,
				1.4f + RANDOM.nextFloat() * 0.3f, false);
	}

	/**
	 * A knife swing hit a block (the server's): CS2's knife scuff where it hit, along the way the blade swept across the
	 * face (a stab: a short one at any angle).
	 */
	public static void onKnife(dev.countercraft.net.KnifeMarkPayload p) {
		Minecraft mc = Minecraft.getInstance();
		if (!CcOptions.bulletHoles() || mc.level == null || !groups.containsKey("knife")) {
			return;
		}
		BlockState st = mc.level.getBlockState(p.pos());
		Identifier tex = pick("knife");
		if (st.isAir() || tex == null) {
			return;
		}
		Direction face = Direction.from3DDataValue(p.face());
		double[] axes = faceAxes(face);
		Vec3 a = new Vec3(axes[0], axes[1], axes[2]);
		Vec3 b = new Vec3(axes[3], axes[4], axes[5]);
		double angle = p.stab() ? Double.NaN
				: Math.atan2(p.sweep().dot(b), p.sweep().dot(a)) + (RANDOM.nextDouble() - 0.5) * Math.toRadians(24);
		place(mc.level, p.pos(), st, face, p.at(), tex, p.stab() ? KNIFE_STAB : KNIFE_SLASH, angle);
	}

	private static void trace(ClientLevel level, Entity shooter, Vec3 from, Vec3 end) {
		double length = from.distanceTo(end);
		if (length < 1e-3) {
			return;
		}
		Vec3 dir = end.subtract(from).scale(1 / length);
		Vec3 to = end.add(dir.scale(0.05));
		Vec3 cur = from;
		for (int guard = 0; guard < 8; guard++) {
			BlockHitResult hit = level.clip(new ClipContext(cur, to, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, shooter));
			if (hit.getType() == HitResult.Type.MISS || hit.isInside()) {
				return;
			}
			BlockPos pos = hit.getBlockPos();
			BlockState st = level.getBlockState(pos);
			if (!st.is(BlockTags.LEAVES)) {
				add(level, pos, st, hit.getDirection(), hit.getLocation());
			}
			if (from.distanceTo(hit.getLocation()) >= length - 0.02) {
				return; // where the bullet stopped
			}
			// it went through: out the far side of this block (a hole there too), on to the next
			VoxelShape shape = st.getCollisionShape(level, pos);
			BlockHitResult out = shape.clip(hit.getLocation().add(dir.scale(2)), hit.getLocation(), pos);
			if (out == null) {
				return;
			}
			if (!st.is(BlockTags.LEAVES)) {
				add(level, pos, st, out.getDirection(), out.getLocation());
			}
			cur = out.getLocation().add(dir.scale(1e-3));
		}
	}

	/** CS2's impact decal group for this block (the decals.json key), or null: no hole on it. */
	private static String group(BlockState st) {
		if (st.is(Blocks.IRON_BARS) || st.is(BlockTags.LEAVES)) {
			return null;
		}
		String name = BuiltInRegistries.BLOCK.getKey(st.getBlock()).getPath();
		String s = Surfaces.name(Surfaces.of(st));
		return switch (s) {
			case "Dirt", "Gravel", "Mud" -> s.equals("Mud") ? "mud" : "dirt";
			case "Grass" -> "grass";
			case "Sand" -> "sand";
			case "Snow" -> "snow";
			case "Wood" -> "wood";
			case "SolidMetal", "MetalGrate" -> "metal";
			case "Glass" -> "glass";
			case "Carpet" -> "upholstery";
			case "Rubber" -> "rubber";
			case "Tile" -> "tile";
			default -> name.contains("brick") ? "brick"
					: name.contains("terracotta") || name.contains("quartz") || name.contains("prismarine") ? "tile"
					: name.contains("sandstone") ? "plaster"
					: name.contains("concrete") || name.contains("smooth") || name.contains("polished") || name.contains("cut_") ? "concrete"
					: "rock";
		};
	}

	private static Identifier pick(String group) {
		Option o = pickOption(group);
		return o == null ? null : o.texture();
	}

	private static Option pickOption(String group) {
		List<Option> opts = groups.get(group);
		if (opts == null) {
			opts = groups.get("concrete");
		}
		if (opts == null) {
			return null;
		}
		double total = 0;
		for (Option o : opts) {
			total += o.weight();
		}
		double r = RANDOM.nextDouble() * total;
		for (Option o : opts) {
			r -= o.weight();
			if (r <= 0) {
				return o;
			}
		}
		return opts.getLast();
	}

	private static void add(ClientLevel level, BlockPos pos, BlockState st, Direction face, Vec3 at) {
		String g = group(st);
		Identifier tex = g == null ? null : pick(g);
		if (tex != null) {
			place(level, pos, st, face, at, tex, SIZE, Double.NaN);
		}
	}

	/** A face's plane axes a, b (unit, a x b = its normal): {ax, ay, az, bx, by, bz}. */
	private static double[] faceAxes(Direction face) {
		Direction.Axis n = face.getAxis();
		Direction.Axis ax = n == Direction.Axis.X ? Direction.Axis.Y : Direction.Axis.X;
		Direction.Axis bx = n == Direction.Axis.Z ? Direction.Axis.Y : Direction.Axis.Z;
		Vec3 a = unit(ax);
		Vec3 b = unit(bx);
		if (a.cross(b).dot(new Vec3(face.getStepX(), face.getStepY(), face.getStepZ())) < 0) {
			Vec3 t = a;
			a = b;
			b = t;
		}
		return new double[] {a.x, a.y, a.z, b.x, b.y, b.z};
	}

	/**
	 * A decal {@code size} blocks across on the face at {@code at}, turned {@code angle} (radians from the face's a axis
	 * to the texture's width; NaN: at random), cut to the face and the faces it continues onto.
	 */
	/**
	 * Blood on a block (BloodFx): one of CS2's blood decals from {@code group} (decals.json: blood, bloodlvl2 ... 4),
	 * {@code size} blocks across, at a random turn. False if the pack has none.
	 */
	public static boolean blood(ClientLevel level, BlockHitResult hit, String group, double scale) {
		Option o = groups.containsKey(group) ? pickOption(group) : null;
		BlockState st = level.getBlockState(hit.getBlockPos());
		if (o == null || st.isAir()) {
			return false;
		}
		// CS2's own size for it (DecalWorldWidth, give or take DecalSizeVariance), in blocks
		double units = o.size() > 0 ? o.size() + (RANDOM.nextDouble() * 2 - 1) * o.variance() : 28.8;
		bloodFade = new float[] {o.fadeStart(), o.fadeLength(), 0f};
		place(level, hit.getBlockPos(), st, hit.getDirection(), hit.getLocation(), o.texture(), units * scale / 39.37, Double.NaN, true);
		bloodFade = null;
		return true;
	}

	/** The fade of the blood decal being placed (set round {@link #place}): start, length, fade-in (s). */
	private static float[] bloodFade;

	/**
	 * One of CS2's projected blood sprays (BloodFx: what a blood trail's drop leaves where it dies): {@code group}'s
	 * texture (decals.json, under the CS2 material's name), {@code size} blocks across, its top turned away from the
	 * way the shot went ({@code away}, along the face) by {@code turn} radians, there for {@code life} seconds: fading
	 * in over {@code fadeIn} and out over the last {@code fadeOut} share of its life (CS2's FadeIn, FadeOutSimple).
	 */
	public static void spray(ClientLevel level, BlockHitResult hit, String group, double size, Vec3 away, double turn, float life, float fadeIn, float fadeOut) {
		Option o = groups.containsKey(group) ? pickOption(group) : null;
		BlockState st = level.getBlockState(hit.getBlockPos());
		if (o == null || st.isAir()) {
			return;
		}
		double[] axes = faceAxes(hit.getDirection());
		double u = away.x * axes[0] + away.y * axes[1] + away.z * axes[2];
		double v = away.x * axes[3] + away.y * axes[4] + away.z * axes[5];
		double angle = u * u + v * v < 1e-6 ? RANDOM.nextDouble() * Math.PI * 2 : Math.atan2(v, u) + turn;
		bloodFade = new float[] {life * (1f - fadeOut), life * fadeOut, fadeIn};
		place(level, hit.getBlockPos(), st, hit.getDirection(), hit.getLocation(), o.texture(), size, angle, true);
		bloodFade = null;
	}

	private static void place(ClientLevel level, BlockPos pos, BlockState st, Direction face, Vec3 at, Identifier tex, double size, double angle) {
		place(level, pos, st, face, at, tex, size, angle, false);
	}

	private static void place(ClientLevel level, BlockPos pos, BlockState st, Direction face, Vec3 at, Identifier tex, double size, double angle, boolean blood) {
		double[] axes = faceAxes(face);
		Vec3 a = new Vec3(axes[0], axes[1], axes[2]);
		Vec3 b = new Vec3(axes[3], axes[4], axes[5]);
		Direction.Axis ax = Math.abs(a.x) > 0.5 ? Direction.Axis.X : Math.abs(a.y) > 0.5 ? Direction.Axis.Y : Direction.Axis.Z;
		Direction.Axis bx = Math.abs(b.x) > 0.5 ? Direction.Axis.X : Math.abs(b.y) > 0.5 ? Direction.Axis.Y : Direction.Axis.Z;
		Vec3 local = at.subtract(pos.getX(), pos.getY(), pos.getZ());
		double cu = local.dot(a);
		double cv = local.dot(b);
		double half = size / 2;
		// where it may lie: this block's face, and on across to each side where the wall goes on flat
		AABB box = st.getCollisionShape(level, pos).bounds();
		double[] lo = {coord(box, ax, false), coord(box, bx, false)};
		double[] hi = {coord(box, ax, true), coord(box, bx, true)};
		boolean full = st.isCollisionShapeFullBlock(level, pos);
		Direction[] sides = {Direction.fromAxisAndDirection(ax, Direction.AxisDirection.NEGATIVE), Direction.fromAxisAndDirection(ax, Direction.AxisDirection.POSITIVE),
				Direction.fromAxisAndDirection(bx, Direction.AxisDirection.NEGATIVE), Direction.fromAxisAndDirection(bx, Direction.AxisDirection.POSITIVE)};
		for (int i = 0; i < 4 && full; i++) {
			BlockPos next = pos.relative(sides[i]);
			if (level.getBlockState(next).isCollisionShapeFullBlock(level, next) && !level.getBlockState(next.relative(face)).isCollisionShapeFullBlock(level, next.relative(face))) {
				// a turned direction's coordinate along a / b: a is the first pair, b the second; negative sides lower the low bound
				int k = i / 2;
				if (i % 2 == 0) {
					lo[k] -= half;
				} else {
					hi[k] += half;
				}
			}
		}
		// the square, turned at random, cut to that rectangle (each corner's texture coordinates carried along)
		double ang = Double.isNaN(angle) ? RANDOM.nextDouble() * Math.PI * 2 : angle;
		double c = Math.cos(ang) * half;
		double s = Math.sin(ang) * half;
		double[][] poly = {{cu - c + s, cv - s - c, 0, 1}, {cu + c + s, cv + s - c, 1, 1}, {cu + c - s, cv + s + c, 1, 0}, {cu - c - s, cv - s + c, 0, 0}};
		List<double[]> p = new ArrayList<>(List.of(poly));
		p = clip(p, 0, lo[0], true);
		p = clip(p, 0, hi[0], false);
		p = clip(p, 1, lo[1], true);
		p = clip(p, 1, hi[1], false);
		if (p.size() < 3) {
			return;
		}
		Vec3 normal = new Vec3(face.getStepX(), face.getStepY(), face.getStepZ());
		double plane = local.dot(normal) + LIFT;
		float[] out = new float[p.size() * 5];
		for (int i = 0; i < p.size(); i++) {
			double[] q = p.get(i);
			Vec3 w = a.scale(q[0]).add(b.scale(q[1])).add(normal.scale(plane)).add(pos.getX(), pos.getY(), pos.getZ());
			out[i * 5] = (float) w.x;
			out[i * 5 + 1] = (float) w.y;
			out[i * 5 + 2] = (float) w.z;
			out[i * 5 + 3] = (float) q[2];
			out[i * 5 + 4] = (float) q[3];
		}
		synchronized (HOLES) {
			HOLES.addLast(new Hole(pos.immutable(), st, pos.relative(face), tex, out, face.getStepX(), face.getStepY(), face.getStepZ(), blood,
					System.nanoTime(), bloodFade == null ? 0f : bloodFade[0], bloodFade == null ? 0f : bloodFade[1], bloodFade == null ? 0f : bloodFade[2]));
			while (HOLES.size() > MAX) {
				HOLES.removeFirst();
			}
		}
	}

	private static Vec3 unit(Direction.Axis axis) {
		return new Vec3(axis == Direction.Axis.X ? 1 : 0, axis == Direction.Axis.Y ? 1 : 0, axis == Direction.Axis.Z ? 1 : 0);
	}

	private static double coord(AABB box, Direction.Axis axis, boolean max) {
		return max ? box.max(axis) : box.min(axis);
	}

	/** Sutherland-Hodgman: the polygon's part on the inner side of the line {@code coordinate k = limit}. */
	private static List<double[]> clip(List<double[]> in, int k, double limit, boolean keepAbove) {
		List<double[]> out = new ArrayList<>(in.size() + 2);
		for (int i = 0; i < in.size(); i++) {
			double[] p = in.get(i);
			double[] q = in.get((i + 1) % in.size());
			boolean pIn = keepAbove ? p[k] >= limit : p[k] <= limit;
			boolean qIn = keepAbove ? q[k] >= limit : q[k] <= limit;
			if (pIn) {
				out.add(p);
			}
			if (pIn != qIn) {
				double t = (limit - p[k]) / (q[k] - p[k]);
				double[] m = new double[p.length];
				for (int j = 0; j < p.length; j++) {
					m[j] = p[j] + (q[j] - p[j]) * t;
				}
				out.add(m);
			}
		}
		return out;
	}

	/** The holes near the camera, by texture, lit by the light in front of their face; gone blocks lose theirs. */
	public static void submit(LevelRenderContext ctx) {
		if (dev.countercraft.client.shaders.CcShaders.shadowPass()) {
			return; // (not into the shaders' shadow map: a decal shadowed the wall it lies on)
		}
		Minecraft mc = Minecraft.getInstance();
		boolean showHoles = CcOptions.bulletHoles();
		boolean showBlood = CcOptions.blood();
		if (!showHoles && !showBlood || mc.level == null) {
			return;
		}
		Vec3 eye = mc.gameRenderer.mainCamera().position();
		long now = System.nanoTime();
		Map<Identifier, List<Hole>> byTexture = new HashMap<>();
		synchronized (HOLES) {
			if (HOLES.isEmpty()) {
				return;
			}
			for (Iterator<Hole> it = HOLES.iterator(); it.hasNext(); ) {
				Hole h = it.next();
				if (mc.level.getBlockState(h.pos()) != h.state() || h.left(now) <= 0f) {
					it.remove();
					continue;
				}
				if ((h.blood() ? showBlood : showHoles) && h.pos().distToCenterSqr(eye) < DRAW_DISTANCE * DRAW_DISTANCE) {
					byTexture.computeIfAbsent(h.texture(), k -> new ArrayList<>()).add(h);
				}
			}
		}
		PoseStack ps = ctx.poseStack();
		for (var e : byTexture.entrySet()) {
			if (dev.countercraft.client.gpu.TextureStream.get(e.getKey()) == null) {
				continue; // its mipmapped texture is still loading: a moment
			}
			List<Hole> holes = e.getValue();
			ctx.submitNodeCollector().submitCustomGeometry(ps, dev.countercraft.client.gpu.MeshTypes.decal(e.getKey()), (pose, vc) -> {
				for (Hole h : holes) {
					int light = LightCoordsUtil.getLightCoords(mc.level, h.lightAt());
					float[] q = h.poly();
					int n = q.length / 5;
					// (alpha 254 at most: CC2 Shaders keeps the decals' soft edges, see entities.fsh)
					int color = Math.round(254 * h.left(now)) << 24 | 0xFFFFFF;
					// a fan, as quads (the last corner doubled)
					for (int i = 1; i + 1 < n; i++) {
						corner(pose, vc, q, 0, eye, light, h, color);
						corner(pose, vc, q, i, eye, light, h, color);
						corner(pose, vc, q, i + 1, eye, light, h, color);
						corner(pose, vc, q, i + 1, eye, light, h, color);
					}
				}
			});
		}
	}

	private static void corner(PoseStack.Pose pose, VertexConsumer vc, float[] q, int i, Vec3 eye, int light, Hole h, int color) {
		vc.addVertex(pose, (float) (q[i * 5] - eye.x), (float) (q[i * 5 + 1] - eye.y), (float) (q[i * 5 + 2] - eye.z)).setColor(color)
				.setUv(q[i * 5 + 3], q[i * 5 + 4]).setOverlay(OverlayTexture.NO_OVERLAY).setLight(light).setNormal(pose, h.nx(), h.ny(), h.nz());
	}
}
