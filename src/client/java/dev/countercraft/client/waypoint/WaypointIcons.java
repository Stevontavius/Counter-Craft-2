package dev.countercraft.client.waypoint;

import dev.countercraft.CounterCraft;
import dev.countercraft.client.loadout.CsUi;
import dev.countercraft.client.mixin.EntityRenderDispatcherAccessor;
import dev.countercraft.client.mixin.ModelPartAccessor;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.item.ItemStack;

/**
 * Waypoint icons: what each kind is and how it's drawn. {@code wp:} Counter-Craft's own (white glyphs made with fal,
 * textures/gui/waypoints), {@code cs:} CS2's chat wheel icons and {@code kf:} its kill feed icons (from the CS2 asset
 * pack), {@code item:} any item or block, {@code mob:} a mob's face, cut from its own texture: the front of its model's
 * head (read from the models, so every mob with a head has one, modded ones too).
 */
public final class WaypointIcons {
	/** Counter-Craft's own icons, in the pickers' order. */
	public static final List<String> OWN = List.of("pin", "house", "barn", "farm", "village", "castle", "tower", "windmill", "lighthouse", "tent",
			"campfire", "mine", "cave", "mountain", "tree", "water", "boat", "bridge", "portal", "bed", "chest", "shop", "anvil", "well", "temple",
			"skull", "sword", "flag", "star", "heart", "crown", "gem", "key");
	/** CS2's chat wheel and map icons (textures/hud/chatwheel). */
	private static final List<String> CHAT_WHEEL = List.of("map_bombzone_a", "map_bombzone_b", "bomb_c4", "bomb_icon", "chatwheel_enemyspotted",
			"chatwheel_sniperspotted", "chatwheel_multipleenemieshere", "chatwheel_oneenemyhere", "chatwheel_needbackup", "chatwheel_holdposition",
			"chatwheel_inposition", "chatwheel_sectorclear", "chatwheel_followme", "chatwheel_followyou", "chatwheel_gogogo", "chatwheel_onmyway",
			"chatwheel_rotatetome", "chatwheel_fallback", "chatwheel_spreadout", "chatwheel_sticktogether", "chatwheel_covering", "chatwheel_heardnoise",
			"chatwheel_affirmative", "chatwheel_negative", "chatwheel_thanks", "chatwheel_compliment", "chatwheel_cheer", "chatwheel_peptalk",
			"chatwheel_sorry", "chatwheel_requestweapon", "chatwheel_requestspend", "chatwheel_requestecoround", "chatwheel_requestplan",
			"chatwheel_midplan", "chatwheel_grenade", "chatwheel_flashbang", "chatwheel_smoke", "chatwheel_fire", "chatwheel_decoy", "chatwheel_gethostage",
			"chatwheel_bombat", "chatwheel_bombcarrierspotted", "chatwheel_droppedbomb", "chatwheel_guardingbomb", "chatwheel_ihavethebomb",
			"chatwheel_ifixbomb", "chatwheel_youfixbomb");

	private WaypointIcons() {
	}

	public static List<String> own() {
		return OWN.stream().map(n -> "wp:" + n).toList();
	}

	/** CS2's icons: the chat wheel's, then the kill feed's (weapons, equipment). */
	public static List<String> cs2() {
		List<String> out = new ArrayList<>();
		CHAT_WHEEL.forEach(n -> out.add("cs:" + n));
		dev.countercraft.client.hud.KillFeed.iconNames().stream().sorted().forEach(n -> out.add("kf:" + n));
		return out;
	}

	/** Every mob with a face, by name; {@code query} filters them (empty: all). */
	public static List<String> mobs(String query) {
		String q = query.toLowerCase(Locale.ROOT).trim();
		return faces().keySet().stream().filter(id -> q.isEmpty() || id.contains(q) || mobName(id).toLowerCase(Locale.ROOT).contains(q))
				.sorted((a, b) -> mobName(a).compareToIgnoreCase(mobName(b))).map(id -> "mob:" + id).toList();
	}

	/** Every item and block, filtered by {@code query} (name or id). */
	public static List<String> items(String query) {
		String q = query.toLowerCase(Locale.ROOT).trim();
		List<String> out = new ArrayList<>();
		for (var item : BuiltInRegistries.ITEM) {
			if (item == net.minecraft.world.item.Items.AIR) {
				continue;
			}
			String id = BuiltInRegistries.ITEM.getKey(item).toString();
			if (q.isEmpty() || id.contains(q) || item.getName(new ItemStack(item)).getString().toLowerCase(Locale.ROOT).contains(q)) {
				out.add("item:" + id);
			}
		}
		return out;
	}

	/** A readable name for an icon (the pickers' tooltip). */
	public static String name(String icon) {
		int c = icon.indexOf(':');
		String rest = c < 0 ? icon : icon.substring(c + 1);
		return switch (c < 0 ? "" : icon.substring(0, c)) {
			case "item" -> {
				Identifier id = Identifier.tryParse(rest);
				yield id != null && BuiltInRegistries.ITEM.containsKey(id) ? new ItemStack(BuiltInRegistries.ITEM.getValue(id)).getHoverName().getString() : rest;
			}
			case "mob" -> mobName(rest);
			default -> {
				String n = rest.replace("chatwheel_", "").replace("map_", "").replace('_', ' ');
				yield n.isEmpty() ? icon : Character.toUpperCase(n.charAt(0)) + n.substring(1);
			}
		};
	}

	private static String mobName(String id) {
		Identifier i = Identifier.tryParse(id);
		return i != null && BuiltInRegistries.ENTITY_TYPE.containsKey(i) ? BuiltInRegistries.ENTITY_TYPE.getValue(i).getDescription().getString() : id;
	}

	/**
	 * Draw an icon in a square. Glyphs (Counter-Craft's, CS2's) take {@code tint}; items and faces are drawn as they are
	 * (alpha below 1: not drawn, they can't fade).
	 */
	public static void draw(GuiGraphicsExtractor g, String icon, float x, float y, float size, int tint) {
		int c = icon.indexOf(':');
		if (c < 0) {
			return;
		}
		String rest = icon.substring(c + 1);
		switch (icon.substring(0, c)) {
			case "wp" -> CsUi.image(g, CounterCraft.id("textures/gui/waypoints/" + rest + ".png"), x, y, size, size, 64, 64, tint);
			case "cs" -> CsUi.image(g, CounterCraft.id("textures/hud/chatwheel/" + rest + ".png"), x, y, size, size, 64, 64, tint);
			case "kf" -> {
				int[] s = dev.countercraft.client.hud.KillFeed.iconSize(rest);
				if (s != null) {
					float w = size;
					float h = size * s[1] / s[0];
					if (h > size) {
						h = size;
						w = size * s[0] / s[1];
					}
					CsUi.image(g, CounterCraft.id("textures/hud/killfeed/" + rest + ".png"), x + (size - w) / 2, y + (size - h) / 2, w, h, s[0], s[1], tint);
				}
			}
			case "item" -> {
				Identifier id = Identifier.tryParse(rest);
				if (id != null && BuiltInRegistries.ITEM.containsKey(id) && (tint >>> 24) > 0x80) {
					dev.countercraft.client.hud.VitalsHud.item(g, new ItemStack(BuiltInRegistries.ITEM.getValue(id)), x, y, size, 1f);
				}
			}
			case "mob" -> {
				Face f = faces().get(rest);
				if (f != null) {
					float w = size;
					float h = size * f.aspect;
					if (h > size) {
						h = size;
						w = size / f.aspect;
					}
					var pose = g.pose();
					pose.pushMatrix();
					pose.translate(x + (size - w) / 2, y + (size - h) / 2);
					pose.scale(w / 64f, h / 64f);
					int a = (tint >>> 24) << 24 | 0xFFFFFF;
					g.blit(RenderPipelines.GUI_TEXTURED, f.texture, 0, 0, f.u0 * V, f.v0 * V, 64, 64, Math.round((f.u1 - f.u0) * V),
							Math.round((f.v1 - f.v0) * V), V, V, a);
					pose.popMatrix();
				}
			}
			default -> {
			}
		}
	}

	/** Glyphs take a tint; items and faces don't. */
	public static boolean tintable(String icon) {
		return icon.startsWith("wp:") || icon.startsWith("cs:") || icon.startsWith("kf:");
	}

	// ---- mob faces ----

	/** A virtual texture size for blitting by UV fractions. */
	private static final int V = 4096;

	/** A face: its texture, the front of the head's UV rectangle (fractions), and its height over its width. */
	private record Face(Identifier texture, float u0, float v0, float u1, float v1, float aspect) {
	}

	private static Map<String, Face> faces;

	/** Read again after a resource reload (models and textures may have changed). */
	public static void reload() {
		faces = null;
	}

	private static Map<String, Face> faces() {
		if (faces != null) {
			return faces;
		}
		Map<String, Face> out = new HashMap<>();
		Minecraft mc = Minecraft.getInstance();
		Map<EntityType<?>, EntityRenderer<?, ?>> renderers = ((EntityRenderDispatcherAccessor) mc.getEntityRenderDispatcher()).countercraft$renderers();
		if (renderers == null) {
			return out; // (not ready yet: try again next time)
		}
		for (Map.Entry<EntityType<?>, EntityRenderer<?, ?>> e : renderers.entrySet()) {
			if (!(e.getValue() instanceof LivingEntityRenderer<?, ?, ?> lr) || lr.getModel() == null
					|| BuiltInRegistries.ENTITY_TYPE.getKey(e.getKey()).getPath().equals("armor_stand")) {
				continue;
			}
			try {
				ModelPart head = find(lr.getModel().root());
				if (head == null) {
					continue;
				}
				Face f = front(head, texture(lr));
				// (a head whose front is a sliver isn't a face to know a mob by)
				if (f != null && f.aspect >= 0.5f && f.aspect <= 2f) {
					out.put(BuiltInRegistries.ENTITY_TYPE.getKey(e.getKey()).toString(), f);
				}
			} catch (RuntimeException ex) {
				// a renderer that needs a filled-in state for its texture: no face
			}
		}
		faces = out;
		return out;
	}

	@SuppressWarnings({"unchecked", "rawtypes"})
	private static Identifier texture(LivingEntityRenderer<?, ?, ?> lr) {
		LivingEntityRenderer raw = lr;
		return raw.getTextureLocation((net.minecraft.client.renderer.entity.state.LivingEntityRenderState) raw.createRenderState());
	}

	/** The model's head: a part named "head", else the first whose name has "head" in it. */
	private static ModelPart find(ModelPart part) {
		Map<String, ModelPart> kids = ((ModelPartAccessor) (Object) part).countercraft$children();
		if (kids.containsKey("head")) {
			return kids.get("head");
		}
		for (Map.Entry<String, ModelPart> k : kids.entrySet()) {
			if (k.getKey().contains("head")) {
				return k.getValue();
			}
		}
		for (ModelPart k : kids.values()) {
			ModelPart h = find(k);
			if (h != null) {
				return h;
			}
		}
		return null;
	}

	/** The biggest face looking forward (-Z, a model's front) of the head's cubes. */
	private static Face front(ModelPart head, Identifier tex) {
		ModelPart.Polygon best = null;
		float bestArea = 0;
		float bestAspect = 1;
		for (ModelPart.Cube c : ((ModelPartAccessor) (Object) head).countercraft$cubes()) {
			for (ModelPart.Polygon p : c.polygons) {
				if (p.normal().z() > -0.9f) {
					continue;
				}
				float w = c.maxX - c.minX;
				float h = c.maxY - c.minY;
				if (w * h > bestArea) {
					bestArea = w * h;
					bestAspect = w > 0 ? h / w : 1;
					best = p;
				}
			}
		}
		if (best == null) {
			return null;
		}
		float u0 = 1, v0 = 1, u1 = 0, v1 = 0;
		for (ModelPart.Vertex v : best.vertices()) {
			u0 = Math.min(u0, v.u());
			v0 = Math.min(v0, v.v());
			u1 = Math.max(u1, v.u());
			v1 = Math.max(v1, v.v());
		}
		return u1 > u0 && v1 > v0 ? new Face(tex, u0, v0, u1, v1, bestAspect) : null;
	}
}
