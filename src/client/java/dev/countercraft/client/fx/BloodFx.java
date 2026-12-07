package dev.countercraft.client.fx;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.countercraft.CounterCraft;
import dev.countercraft.client.options.CcOptions;
import dev.countercraft.gun.Hitboxes;
import dev.countercraft.net.HitReactPayload;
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
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;

/**
 * CS2's blood when a player is hit by a player (CC2 Options > Video > Blood, on by default; mobs don't bleed). The CS2
 * pack's fx/blood.json holds each damage tier's parts, read from CS2's particles/blood_impact systems by the converter
 * (converter/blood.py): sprites and trails with CS2's counts, lifetimes, sizes and their growth, colours, fades,
 * offsets and speeds in the hit's own frame (x along the bullet, y left, z up), gravity and drag. Each part draws all of
 * CS2's renderers for it (layers: its blood sheet, a mist core, ...), on CS2's flipbooks with their colour gradients
 * baked in, timed by CS2's own frame curves and crossfaded frame to frame (cc_blood.fsh), eroded as CS2 erodes them
 * (more the further off the shooter). A trail is CS2's streak, from where its drop was born (sinking a little with age)
 * to where it is. Everything fades as it comes to fill the screen and sprites are clamped to their share of it, as CS2
 * does (so a drop that flies at the camera doesn't cover the view). Each drop of a trail leaves CS2's projected sprays
 * (its ground decal children: their own material, size, life and turn away from the shooter) where it dies, on the
 * ground under it, or where it reaches a block first; and the wall a little way behind the hit gets one of CS2's blood
 * decals (BulletHoles' decals: the game's own, for three minutes). With a shader pack the pack draws them: no crossfade or
 * distance erosion (the atlas' own, the nearest shooter's, stays). Counter-Craft's (set by eye, not CS2 data): which
 * tier a hit gets (headshot, else by its CS damage), the decals' sizes, how far behind a wall still takes blood, drag
 * per second.
 */
public final class BloodFx {
	private static final Identifier LIST = CounterCraft.id("fx/blood.json");
	private static final double UNITS = 39.37;
	/** The most particles alive at once (the oldest go first). */
	private static final int MAX = 768;
	/** A wall this close behind the hit (blocks) gets blood. */
	private static final double WALL_REACH = 3.0;
	/**
	 * CS2's exposure on its particles, in linear light (measured: in daylight its spray, at overbright 0.5, shows its
	 * gradient's own colour, the reference clip's thickest mist (160, 20, 18) against the gradient's (154, 13, 13)).
	 */
	private static final float EXPOSURE = 2f;
	private static final Random RANDOM = new Random();

	private record Sheet(Identifier texture, int cols, int rows, Map<Integer, int[]> sequences) {
	}

	/**
	 * One of CS2's renderers for a part: its atlas, size, CS2's overbright, whether the particle's colour tints it (a
	 * gradient-baked sheet carries its own), its flipbook rate, and its erosion: the atlas' own ({@code erosion}) and,
	 * by the shooter's distance, more ({@code byDistance}: from, to (CS units), erosion there, erosion here; or null);
	 * the share of the screen it fades out over as it fills it ({@code screenFade}, or null) and the most it may fill
	 * ({@code maxSize}, 0: any).
	 */
	private record Layer(Sheet sheet, float radiusScale, float erosion, float[] byDistance, float overbright, boolean tinted, float animRate,
			float[] screenFade, float maxSize) {
	}

	/**
	 * One of CS2's projected blood sprays (a trail's ground decal child): its texture (decals.json, under the CS2
	 * material's name), radius (CS units), life and fade-in (s), the share of its life it fades out over, its turn from
	 * the shooter and random spin either way (degrees), and how many each dying drop leaves.
	 */
	private record Spray(String material, float[] radius, float[] life, float[] fadeIn, float fadeOut, float turn, float[] spin, int count) {
	}

	private record Part(String name, String kind, int countMin, int countMax, float[] life, float[] radius, float[] alpha, float[] colorMin, float[] colorMax,
			float[] spread, float[] speed, float[] localMin, float[] localMax, float[] noiseMin, float[] noiseMax, float[] offsetMin, float[] offsetMax,
			float gravity, float drag, float spin, float[] fadeOut, boolean fadeProportional, float fadeIn, float[] grow, float[] growTime, float maxLength,
			float forwardShift, float tailDrop, int seqMin, int seqMax, float[] frames, List<Layer> layers, List<Spray> sprays) {
	}

	private static final class P {
		Part part;
		double x, y, z;
		/** Where it was born (a trail's tail). */
		double bx, by, bz;
		double vx, vy, vz;
		float age, life, radius, alpha, rot, spin, fade;
		float r, g, b;
		int seq;
		/** How far off the shooter was (CS units). */
		float dist;
		/** The way the shot went (a spray it leaves is turned away from the shooter). */
		Vec3 fwd;
	}

	/** The view's width, as an angle (radians): what CS2's shares of the screen are of. */
	private static float fov = 1.2f;

	/** A particle's layer to draw. */
	private record Draw(P q, Layer layer) {
	}

	private static volatile Map<String, List<Part>> tiers = Map.of();
	private static final List<P> LIVE = new ArrayList<>();
	private static long last;

	private BloodFx() {
	}

	/** The CS2 pack has blood (converted by a recent enough installer). */
	public static boolean available() {
		return !tiers.isEmpty();
	}

	public static void clear() {
		LIVE.clear();
	}

	public static void reload(ResourceManager rm) {
		Map<String, List<Part>> out = new HashMap<>();
		var res = rm.getResource(LIST);
		if (res.isPresent()) {
			try (var reader = res.get().openAsReader()) {
				JsonObject j = JsonParser.parseReader(reader).getAsJsonObject();
				for (var t : j.entrySet()) {
					List<Part> parts = new ArrayList<>();
					for (JsonElement e : t.getValue().getAsJsonArray()) {
						Part p = part(e.getAsJsonObject());
						if (p != null) {
							parts.add(p);
						}
					}
					// each projected child to the trail whose drops leave it
					for (JsonElement e : t.getValue().getAsJsonArray()) {
						JsonObject o = e.getAsJsonObject();
						if ("decal".equals(o.get("kind").getAsString()) && o.has("parent") && o.has("material")) {
							String parent = o.get("parent").getAsString();
							Spray s = new Spray(o.get("material").getAsString(), f2(o, "radius", 30f, 30f), f2(o, "life", 5f, 5f), f2(o, "fadeIn", 0f, 0f),
									f(o, "fadeOut", 0.1f), f(o, "turn", 0f), f2(o, "spin", 0f, 0f), o.getAsJsonArray("count").get(0).getAsInt());
							parts.stream().filter(p -> p.name().equals(parent)).forEach(p -> p.sprays().add(s));
						}
					}
					out.put(t.getKey(), parts);
				}
			} catch (Exception e) {
				CounterCraft.LOG.warn("[countercraft] unreadable {}: {}", LIST, e.toString());
			}
		}
		tiers = out;
		clear();
	}

	private static float[] f2(JsonObject o, String k, float a, float b) {
		if (!o.has(k) || !o.get(k).isJsonArray()) {
			return new float[] {a, b};
		}
		JsonArray x = o.getAsJsonArray(k);
		return new float[] {x.get(0).getAsFloat(), x.get(x.size() - 1).getAsFloat()};
	}

	private static float[] v3(JsonArray x) {
		return new float[] {x.get(0).getAsFloat(), x.get(1).getAsFloat(), x.get(2).getAsFloat()};
	}

	/** A [min, max] pair of vectors, or zeros. */
	private static float[] v3(JsonObject o, String k, int i) {
		return o.has(k) ? v3(o.getAsJsonArray(k).get(i).getAsJsonArray()) : new float[3];
	}

	private static float f(JsonObject o, String k, float d) {
		return o.has(k) && o.get(k).isJsonPrimitive() ? o.get(k).getAsFloat() : d;
	}

	private static float[] floats(JsonArray a) {
		float[] out = new float[a.size()];
		for (int i = 0; i < out.length; i++) {
			out[i] = a.get(i).getAsFloat();
		}
		return out;
	}

	private static Sheet sheet(JsonObject s) {
		Map<Integer, int[]> seqs = new HashMap<>();
		for (var e : s.getAsJsonObject("sequences").entrySet()) {
			JsonArray fr = e.getValue().getAsJsonArray();
			int[] frames = new int[fr.size()];
			for (int i = 0; i < frames.length; i++) {
				frames[i] = fr.get(i).getAsInt();
			}
			seqs.put(Integer.parseInt(e.getKey()), frames);
		}
		Sheet sheet = new Sheet(Identifier.parse(s.get("texture").getAsString()), s.get("cols").getAsInt(), s.get("rows").getAsInt(), seqs);
		dev.countercraft.client.gpu.TextureStream.request(sheet.texture()); // mipmapped and smooth (Minecraft's own load is neither)
		return sheet;
	}

	private static Part part(JsonObject o) {
		String kind = o.get("kind").getAsString();
		JsonArray count = o.getAsJsonArray("count");
		List<Layer> layers = new ArrayList<>();
		if (o.has("layers")) {
			for (JsonElement e : o.getAsJsonArray("layers")) {
				JsonObject l = e.getAsJsonObject();
				JsonElement er = l.get("erosion");
				float[] byDistance = er != null && er.isJsonArray() ? floats(er.getAsJsonArray()) : null;
				layers.add(new Layer(sheet(l.getAsJsonObject("sheet")), f(l, "radiusScale", 1f), byDistance != null ? byDistance[2] : f(l, "erosion", 0f),
						byDistance, f(l, "overbright", 1f), !l.has("tinted") || l.get("tinted").getAsBoolean(), f(l, "animRate", 1f),
						l.has("screenFade") && l.get("screenFade").isJsonArray() ? floats(l.getAsJsonArray("screenFade")) : null, f(l, "maxSize", 0f)));
			}
		}
		if (layers.isEmpty()) {
			return null; // (a decal is a trail's spray; an older pack's blood.json has no layers: the installer converts it anew)
		}
		JsonArray col = o.has("color") ? o.getAsJsonArray("color") : null;
		JsonArray seq = o.has("sequences") ? o.getAsJsonArray("sequences") : null;
		JsonArray grow = o.has("grow") ? o.getAsJsonArray("grow") : null;
		float[] frames = null;
		if (o.has("frames") && o.get("frames").isJsonArray()) {
			JsonArray fr = o.getAsJsonArray("frames");
			frames = new float[fr.size() * 2];
			for (int i = 0; i < fr.size(); i++) {
				frames[i * 2] = fr.get(i).getAsJsonArray().get(0).getAsFloat();
				frames[i * 2 + 1] = fr.get(i).getAsJsonArray().get(1).getAsFloat();
			}
		}
		return new Part(o.has("name") ? o.get("name").getAsString() : "", kind, count.get(0).getAsInt(), count.get(1).getAsInt(), f2(o, "life", 0.5f, 0.5f), f2(o, "radius", 5f, 5f), f2(o, "alpha", 1f, 1f),
				col == null ? new float[] {92, 0, 0} : v3(col.get(0).getAsJsonArray()), col == null ? new float[] {92, 0, 0} : v3(col.get(1).getAsJsonArray()),
				f2(o, "spread", 0f, 0f), f2(o, "speed", 0f, 0f), v3(o, "local", 0), v3(o, "local", 1), v3(o, "noise", 0), v3(o, "noise", 1),
				v3(o, "offset", 0), v3(o, "offset", 1), f(o, "gravity", 0f), f(o, "drag", 0f), f(o, "spin", 0f), f2(o, "fadeOut", 0.25f, 0.25f),
				!o.has("fadeProportional") || o.get("fadeProportional").getAsBoolean(), f(o, "fadeIn", 0f),
				grow == null ? new float[] {1f, 1f, 0.5f} : new float[] {grow.get(0).getAsFloat(), grow.get(1).getAsFloat(), grow.get(2).getAsFloat()},
				f2(o, "growTime", 0f, 1f), f(o, "maxLength", 500f), f(o, "forwardShift", 0f), f(o, "tailDrop", 0f),
				seq == null ? 0 : seq.get(0).getAsInt(), seq == null ? 0 : seq.get(1).getAsInt(),
				frames, layers, new ArrayList<>());
	}

	private static float rnd(float a, float b) {
		return a + (b - a) * RANDOM.nextFloat();
	}

	/** Which of CS2's blood systems a hit gets: a headshot's, else by how hard it hit (CS damage; Counter-Craft's split). */
	private static String tier(HitReactPayload p) {
		if (p.group() == Hitboxes.HEAD) {
			return "headshot";
		}
		return p.damage() >= 50 ? "high" : p.damage() >= 25 ? "med" : "low";
	}

	/** CS2's blood decal group for a tier (scripts/decalgroups.vdata: Blood, Bloodlvl2 ... 4). */
	private static String decals(String tier) {
		return switch (tier) {
			case "low" -> "blood";
			case "med" -> "bloodlvl2";
			case "high" -> "bloodlvl3";
			default -> "bloodlvl4";
		};
	}

	public static void onHit(HitReactPayload p) {
		Minecraft mc = Minecraft.getInstance();
		if (!CcOptions.blood() || tiers.isEmpty() || mc.level == null) {
			return;
		}
		String tier = tier(p);
		List<Part> parts = new ArrayList<>(tiers.getOrDefault(tier, tiers.getOrDefault("med", List.of())));
		if ("headshot".equals(tier)) {
			// CS2's headshot system is its bits and sprays; CS2 bursts the hard hit's blood with it (measured: its mist,
			// its spray and the big sprays its drops leave behind the head; the game code's pick, so Counter-Craft's)
			parts.addAll(tiers.getOrDefault("high", List.of()));
		}
		// the hit's frame: x along the bullet, y left, z up (Source's axes)
		Vec3 fwd = p.dir().lengthSqr() < 1e-8 ? new Vec3(1, 0, 0) : p.dir().normalize();
		Vec3 left = new Vec3(0, 1, 0).cross(fwd);
		left = left.lengthSqr() < 1e-6 ? new Vec3(1, 0, 0) : left.normalize();
		Vec3 up = fwd.cross(left);
		String group = decals(tier);
		float dist = (float) (p.dir().length() * UNITS);
		// your own blood, seen from your own eyes: CS2 draws none of these for the player who's hit (its local player
		// gets its own screen sprays), and here they burst at the camera, smeared across the view
		boolean own = mc.player != null && p.victim() == mc.player.getId() && mc.options.getCameraType().isFirstPerson();
		for (Part part : parts) {
			if (part.layers().isEmpty() || own) {
				continue;
			}
			int n = part.countMin() + (part.countMax() > part.countMin() ? RANDOM.nextInt(part.countMax() - part.countMin() + 1) : 0);
			for (int i = 0; i < n; i++) {
				P q = new P();
				q.part = part;
				// a point in a shell of the part's spread (CS units) round the hit, then CS2's offset in the hit's frame
				Vec3 dirOut = new Vec3(RANDOM.nextGaussian(), RANDOM.nextGaussian(), RANDOM.nextGaussian());
				dirOut = dirOut.lengthSqr() < 1e-9 ? fwd : dirOut.normalize();
				Vec3 off = dirOut.scale(rnd(part.spread()[0], part.spread()[1]) / UNITS)
						.add(local(fwd, left, up, part.offsetMin(), part.offsetMax(), null, null).scale(1 / UNITS));
				q.x = p.at().x + off.x;
				q.y = p.at().y + off.y;
				q.z = p.at().z + off.z;
				Vec3 v = local(fwd, left, up, part.localMin(), part.localMax(), part.noiseMin(), part.noiseMax())
						.add(dirOut.scale(rnd(part.speed()[0], part.speed()[1])));
				q.vx = v.x;
				q.vy = v.y;
				q.vz = v.z;
				q.bx = q.x;
				q.by = q.y;
				q.bz = q.z;
				q.life = Math.max(0.05f, rnd(part.life()[0], part.life()[1]));
				q.radius = rnd(part.radius()[0], part.radius()[1]);
				q.alpha = rnd(part.alpha()[0], part.alpha()[1]);
				float k = RANDOM.nextFloat();
				q.r = (part.colorMin()[0] + (part.colorMax()[0] - part.colorMin()[0]) * k) / 255f;
				q.g = (part.colorMin()[1] + (part.colorMax()[1] - part.colorMin()[1]) * k) / 255f;
				q.b = (part.colorMin()[2] + (part.colorMax()[2] - part.colorMin()[2]) * k) / 255f;
				q.rot = RANDOM.nextFloat() * 360f;
				q.spin = part.spin() * (RANDOM.nextBoolean() ? 1 : -1);
				q.fade = rnd(part.fadeOut()[0], part.fadeOut()[1]);
				q.seq = part.seqMin() + (part.seqMax() > part.seqMin() ? RANDOM.nextInt(part.seqMax() - part.seqMin() + 1) : 0);
				q.dist = dist;
				q.fwd = fwd;
				LIVE.add(q);
			}
		}
		while (LIVE.size() > MAX) {
			LIVE.remove(0);
		}
		// the wall behind them, if it's close: blood on it
		Vec3 from = p.at().add(fwd.scale(0.25));
		BlockHitResult wall = mc.level.clip(new ClipContext(from, p.at().add(fwd.scale(WALL_REACH)), ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE,
				mc.level.getEntity(p.victim()) != null ? mc.level.getEntity(p.victim()) : mc.player));
		if (wall.getType() == HitResult.Type.BLOCK && !wall.isInside()) {
			double near = 1.0 - wall.getLocation().distanceTo(p.at()) / WALL_REACH;
			BulletHoles.blood(mc.level, wall, group, 0.7 + 0.3 * near);
		}
	}

	/** A random vector between {@code min} and {@code max} in the hit's frame (plus noise between its own), in world axes. */
	private static Vec3 local(Vec3 fwd, Vec3 left, Vec3 up, float[] min, float[] max, float[] noiseMin, float[] noiseMax) {
		float lx = rnd(min[0], max[0]), ly = rnd(min[1], max[1]), lz = rnd(min[2], max[2]);
		if (noiseMin != null) {
			lx += rnd(noiseMin[0], noiseMax[0]);
			ly += rnd(noiseMin[1], noiseMax[1]);
			lz += rnd(noiseMin[2], noiseMax[2]);
		}
		return fwd.scale(lx).add(left.scale(ly)).add(up.scale(lz));
	}

	/** CS2's bias curve (InterpolateRadius' m_flBias): x^(log b / log 0.5). */
	private static float bias(float x, float b) {
		if (b <= 0f || b >= 1f || Math.abs(b - 0.5f) < 1e-4f) {
			return x;
		}
		return (float) Math.pow(x, Math.log(b) / Math.log(0.5));
	}

	/** A part's frame curve (x, y pairs) at {@code t}: CS2's spline, between its points in straight lines (APPROXIMATION). */
	private static float curve(float[] c, float t) {
		if (t <= c[0]) {
			return c[1];
		}
		for (int i = 2; i < c.length; i += 2) {
			if (t <= c[i]) {
				float w = (t - c[i - 2]) / Math.max(1e-6f, c[i] - c[i - 2]);
				return c[i - 1] + (c[i + 1] - c[i - 1]) * w;
			}
		}
		return c[c.length - 1];
	}

	private static void step(ClientLevel level, float dt) {
		for (Iterator<P> it = LIVE.iterator(); it.hasNext(); ) {
			P q = it.next();
			q.age += dt;
			Part part = q.part;
			q.vy += part.gravity() * dt;
			double keep = Math.pow(Math.max(0.0, 1.0 - part.drag()), dt * 20.0);
			q.vx *= keep;
			q.vy *= keep;
			q.vz *= keep;
			Vec3 a = new Vec3(q.x, q.y, q.z);
			Vec3 b = a.add(q.vx * dt / UNITS, q.vy * dt / UNITS, q.vz * dt / UNITS);
			if (!part.sprays().isEmpty()) {
				// a drop that reaches a block leaves its sprays there, and it's gone (APPROXIMATION: CS2's drops fly on
				// through walls and leave theirs on the ground under where they die)
				BlockHitResult hit = level.clip(new ClipContext(a, b, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, net.minecraft.world.phys.shapes.CollisionContext.empty()));
				if (hit.getType() == HitResult.Type.BLOCK && !hit.isInside()) {
					sprays(level, hit, q);
					it.remove();
					continue;
				}
			}
			q.x = b.x;
			q.y = b.y;
			q.z = b.z;
			if (q.age >= q.life) {
				if (!part.sprays().isEmpty()) {
					// it died in the air: its sprays on the ground under it (CS2's PositionPlaceOnGround, 256 units down)
					BlockHitResult ground = level.clip(new ClipContext(b, b.add(0, -256 / UNITS, 0), ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE,
							net.minecraft.world.phys.shapes.CollisionContext.empty()));
					if (ground.getType() == HitResult.Type.BLOCK && !ground.isInside()) {
						sprays(level, ground, q);
					}
				}
				it.remove();
			}
		}
	}

	/** A dying drop's sprays on the block face it reached (CS2's ground decal children of its trail). */
	private static void sprays(ClientLevel level, BlockHitResult hit, P q) {
		for (Spray s : q.part.sprays()) {
			for (int i = 0; i < s.count(); i++) {
				double turn = Math.toRadians(s.turn() + rnd(s.spin()[0], s.spin()[1]));
				// (as wide as its radius: measured, CS2's chest spray on a wall is 38 units across, its radius 30 to 40)
				BulletHoles.spray(level, hit, s.material(), rnd(s.radius()[0], s.radius()[1]) / UNITS, q.fwd, turn, rnd(s.life()[0], s.life()[1]),
						rnd(s.fadeIn()[0], s.fadeIn()[1]), s.fadeOut());
			}
		}
	}

	public static void submit(LevelRenderContext ctx) {
		if (dev.countercraft.client.shaders.CcShaders.shadowPass()) {
			return; // (not into the shaders' shadow map: the mist shadowed itself and the ground, dark)
		}
		Minecraft mc = Minecraft.getInstance();
		long now = System.nanoTime();
		float dt = last == 0 ? 0f : Math.min(0.1f, (now - last) / 1e9f);
		last = now;
		if (LIVE.isEmpty() || mc.level == null) {
			return;
		}
		if (!mc.isPaused()) {
			step(mc.level, dt);
		}
		Vec3 eye = mc.gameRenderer.mainCamera().position();
		Vector3f camLeft = new Vector3f(mc.gameRenderer.mainCamera().leftVector());
		Vector3f camUp = new Vector3f(mc.gameRenderer.mainCamera().upVector());
		// a shader pack draws them with its own entity program: none of cc_blood's data
		boolean pack = dev.countercraft.client.shaders.CcShaders.packInUse();
		// (CS2's fade and max sizes: a particle's radius as a share of the view's width)
		double tanHalf = Math.tan(Math.toRadians(mc.options.fov().get()) / 2) * mc.getWindow().getWidth() / Math.max(1, mc.getWindow().getHeight());
		fov = (float) (2 * Math.atan(tanHalf));
		Map<Identifier, List<Draw>> bySheet = new HashMap<>();
		for (P q : LIVE) {
			for (Layer l : q.part.layers()) {
				bySheet.computeIfAbsent(l.sheet().texture(), k -> new ArrayList<>()).add(new Draw(q, l));
			}
		}
		PoseStack ps = ctx.poseStack();
		for (var e : bySheet.entrySet()) {
			if (dev.countercraft.client.gpu.TextureStream.get(e.getKey()) == null) {
				continue; // still loading
			}
			List<Draw> list = e.getValue();
			ctx.submitNodeCollector().submitCustomGeometry(ps, dev.countercraft.client.gpu.MeshTypes.blood(e.getKey()), (pose, vc) -> {
				for (Draw d : list) {
					quad(pose, vc, d.q(), d.layer(), eye, camLeft, camUp, pack);
				}
			});
		}
	}

	private static void quad(PoseStack.Pose pose, VertexConsumer vc, P q, Layer layer, Vec3 eye, Vector3f camLeft, Vector3f camUp, boolean pack) {
		Part part = q.part;
		float t = Math.min(1f, q.age / q.life);
		// CS2's InterpolateRadius: from its start scale to its end over a share of the life
		float[] gt = part.growTime();
		float tg = gt[1] > gt[0] ? Math.max(0f, Math.min(1f, (t - gt[0]) / (gt[1] - gt[0]))) : 1f;
		float grow = part.grow()[0] + (part.grow()[1] - part.grow()[0]) * bias(tg, part.grow()[2]);
		float size = (float) (q.radius * layer.radiusScale() * grow / UNITS);
		float alpha = q.alpha;
		if (q.fade > 0f) {
			// CS2's FadeOut: the last part of its life (a share of it, or seconds)
			alpha *= Math.min(1f, part.fadeProportional() ? (1f - t) / q.fade : (q.life - q.age) / q.fade);
		}
		if (part.fadeIn() > 0f) {
			alpha *= Math.min(1f, t / part.fadeIn());
		}
		if (alpha <= 0.004f || size <= 0f) {
			return;
		}
		Sheet sh = layer.sheet();
		int[] frames = sh.sequences().get(q.seq);
		if (frames == null) {
			frames = sh.sequences().values().iterator().next();
		}
		// where in its sequence: CS2's frame curve over its life, else the sequence at the layer's rate, holding the last
		// frame (APPROXIMATION: CS2's rate is read as sequences per lifetime)
		float at = (part.frames() != null ? curve(part.frames(), t) : Math.min(1f, t * layer.animRate())) * (frames.length - 1);
		int i0 = Math.max(0, Math.min(frames.length - 1, (int) at));
		int i1 = Math.min(frames.length - 1, i0 + 1);
		float blend = Math.max(0f, Math.min(1f, at - i0));
		if (pack && blend >= 0.5f) {
			i0 = i1;
		}
		float u0 = (frames[i0] % sh.cols()) / (float) sh.cols();
		float v0 = (frames[i0] / sh.cols()) / (float) sh.rows();
		float u1 = u0 + 1f / sh.cols();
		float v1 = v0 + 1f / sh.rows();
		// the next frame, from this one (cc_blood.vsh: UV units x 16384)
		int du = Math.round(((frames[i1] % sh.cols()) / (float) sh.cols() - u0) * 16384f);
		int dv = Math.round(((frames[i1] / sh.cols()) / (float) sh.rows() - v0) * 16384f);
		// CS2's erosion by the shooter's distance (control point 4), on top of the atlas' own
		float erode = 0f;
		float[] d = layer.byDistance();
		if (d != null && d[1] > d[0]) {
			float k = Math.max(0f, Math.min(1f, (q.dist - d[0]) / (d[1] - d[0])));
			float total = d[2] + (d[3] - d[2]) * k;
			erode = (total - layer.erosion()) / Math.max(1e-3f, 1f - layer.erosion());
		}
		float cx, cy, cz;
		float screen; // its share of the screen's height
		Vector3f ax, ay;
		if ("trails".equals(part.kind())) {
			// CS2's streak: from its tail (where it was born, sunk by its age) to where it is, at most CS2's max length,
			// shifted along itself by the renderer's forward shift
			Vector3f head = new Vector3f((float) (q.x - eye.x), (float) (q.y - eye.y), (float) (q.z - eye.z));
			Vector3f tail = new Vector3f((float) (q.bx - eye.x), (float) (q.by - eye.y + part.tailDrop() * t / UNITS), (float) (q.bz - eye.z));
			Vector3f along = head.sub(tail, new Vector3f());
			float len = along.length();
			if (len < 1e-4f) {
				return;
			}
			along.div(len);
			len = Math.min(len, (float) (part.maxLength() / UNITS));
			tail = head.sub(along.mul(len, new Vector3f()), new Vector3f());
			Vector3f mid = head.add(tail, new Vector3f()).mul(0.5f).add(along.mul(part.forwardShift() * len, new Vector3f()));
			cx = mid.x;
			cy = mid.y;
			cz = mid.z;
			Vector3f side = along.cross(mid, new Vector3f());
			if (side.lengthSquared() < 1e-10f) {
				return;
			}
			side.normalize(size);
			ay = along.mul(len * 0.5f, new Vector3f());
			ax = side;
			// (by its radius, as CS2 measures a particle's size: by its length a streak seen side on faded out, and by
			// its full width every streak a few blocks off did)
			screen = (float) Math.atan(size / Math.max(1e-3f, mid.length())) / fov;
		} else {
			cx = (float) (q.x - eye.x);
			cy = (float) (q.y - eye.y);
			cz = (float) (q.z - eye.z);
			float away = Math.max(1e-3f, (float) Math.sqrt(cx * cx + cy * cy + cz * cz));
			screen = (float) Math.atan(size / away) / fov;
			if (layer.maxSize() > 0f && screen > layer.maxSize()) {
				// CS2 keeps a sprite to its largest share of the screen
				size *= layer.maxSize() / screen;
				screen = layer.maxSize();
			}
			float rot = (float) Math.toRadians(q.rot + q.spin * q.age);
			float c = (float) Math.cos(rot), s = (float) Math.sin(rot);
			ax = new Vector3f(camLeft).mul(c * size).add(new Vector3f(camUp).mul(s * size));
			ay = new Vector3f(camUp).mul(c * size).sub(new Vector3f(camLeft).mul(s * size));
		}
		float[] sf = layer.screenFade();
		if (sf != null) {
			// CS2's fade as it fills the screen (from its start fade size to its end)
			float k = sf[1] > sf[0] ? Math.max(0f, Math.min(1f, (screen - sf[0]) / (sf[1] - sf[0]))) : screen >= sf[0] ? 1f : 0f;
			alpha *= 1f - k * k * (3f - 2f * k);
			if (alpha <= 0.004f) {
				return;
			}
		}
		int light = net.minecraft.util.LightCoordsUtil.getLightCoords(Minecraft.getInstance().level, BlockPos.containing(q.x, q.y, q.z));
		// the particle's colour (or the sheet's own, its gradient baked in) times CS2's overbright and exposure (linear,
		// so to the power 1 / 2.2 on these sRGB colours)
		float ob = (float) Math.pow(EXPOSURE * layer.overbright(), 1 / 2.2);
		float r = (layer.tinted() ? q.r : 1f) * ob, g = (layer.tinted() ? q.g : 1f) * ob, b = (layer.tinted() ? q.b : 1f) * ob;
		// (with a pack, under 0.99: CC2 Shaders lights what's drawn faint as haze, a billboard's face as a card)
		int col = Math.round(Math.min(pack ? 0.98f : 1f, alpha) * 255) << 24 |Math.round(Math.min(1f, r) * 255) << 16 | Math.round(Math.min(1f, g) * 255) << 8
				| Math.round(Math.min(1f, b) * 255);
		vertex(pose, vc, cx - ax.x - ay.x, cy - ax.y - ay.y, cz - ax.z - ay.z, u0, v1, col, light, du, dv, blend, erode, pack);
		vertex(pose, vc, cx + ax.x - ay.x, cy + ax.y - ay.y, cz + ax.z - ay.z, u1, v1, col, light, du, dv, blend, erode, pack);
		vertex(pose, vc, cx + ax.x + ay.x, cy + ax.y + ay.y, cz + ax.z + ay.z, u1, v0, col, light, du, dv, blend, erode, pack);
		vertex(pose, vc, cx - ax.x + ay.x, cy - ax.y + ay.y, cz - ax.z + ay.z, u0, v0, col, light, du, dv, blend, erode, pack);
	}

	private static void vertex(PoseStack.Pose pose, VertexConsumer vc, float x, float y, float z, float u, float v, int col, int light, int du, int dv,
			float blend, float erode, boolean pack) {
		vc.addVertex(pose, x, y, z).setColor(col).setUv(u, v).setLight(light);
		if (pack) {
			vc.setOverlay(OverlayTexture.NO_OVERLAY).setNormal(pose, 0f, 1f, 0f);
		} else {
			// cc_blood.vsh: the next frame's offset, the crossfade and the erosion in place of an overlay and a normal
			vc.setUv1(du, dv).setNormal(blend, erode, 0f);
		}
	}
}
