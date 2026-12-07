package dev.countercraft.client.loadout;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.countercraft.CounterCraft;
import dev.countercraft.gun.GrenadeItem;
import dev.countercraft.gun.GunItem;
import dev.countercraft.team.Loadouts;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;

/**
 * Shared bits of the CS2 menus. Layout numbers are CS2's panorama CSS (1080 px tall reference), scaled to the GUI;
 * text is Minecraft's font (never CS2's). Item names, buy menu icons (white CS2 equipment SVGs, tinted) and loadout
 * tiles (CS2 inventory renders) come from the mod's data and the CS2 asset pack.
 */
public final class CsUi {
	/** CS2's team colours (csgostyles t-color / ct-color). */
	public static final int T_COLOR = 0xFFEABE54;
	public static final int CT_COLOR = 0xFF6F9CE6;
	private static final Map<String, int[]> ICON_SIZES = new HashMap<>();
	private static boolean iconsLoaded;

	private CsUi() {
	}

	/** GUI pixels per CS2 panorama pixel (panorama lays out at 1080 px tall). */
	public static float k(int screenHeight) {
		return screenHeight / 1080f;
	}

	/** Text at a CS2 font size (px), scaled from Minecraft's 9 px line; align -1 left, 0 centre, 1 right. */
	public static void text(GuiGraphicsExtractor g, String s, float x, float y, float sizePx, int screenH, int color, int align) {
		text(g, s, x, y, sizePx, screenH, color, align, true);
	}

	/**
	 * As above; {@code shadow} false: no drop shadow (dark text on a light tag). Warning triangles (⚠) never get one:
	 * shadowed, they look smeared.
	 */
	public static void text(GuiGraphicsExtractor g, String s, float x, float y, float sizePx, int screenH, int color, int align, boolean shadow) {
		Font font = Minecraft.getInstance().font;
		float sc = sizePx * k(screenH) / 9f;
		float w = font.width(s) * sc;
		float x0 = align < 0 ? x : align == 0 ? x - w / 2 : x - w;
		var pose = g.pose();
		pose.pushMatrix();
		pose.translate(x0, y);
		pose.scale(sc, sc);
		if (!shadow || s.indexOf('⚠') < 0) {
			g.text(font, s, 0, 0, color, shadow);
		} else {
			// the text in runs: the triangles without the shadow
			int at = 0;
			for (String run : s.split("(?<=⚠)|(?=⚠)")) {
				g.text(font, run, at, 0, color, !run.equals("⚠"));
				at += font.width(run);
			}
		}
		pose.popMatrix();
	}

	/** The text cut to fit {@code maxW} at this size, with "..." when cut. */
	public static String fit(String s, float maxW, float sizePx, int screenH) {
		if (textWidth(s, sizePx, screenH) <= maxW) {
			return s;
		}
		String t = s;
		while (t.length() > 1 && textWidth(t + "...", sizePx, screenH) > maxW) {
			t = t.substring(0, t.length() - 1);
		}
		return t.trim() + "...";
	}

	/**
	 * CS2's icon / tile name of a knife item id: the mod uses CS2's display names where CS2's files use internal ones
	 * (Talon = widowmaker, Navaja = gypsy_jackknife, Bowie = survival_bowie, CT default = knife).
	 */
	public static String knifeAsset(String id) {
		return switch (id) {
			case "knife_ct" -> "knife";
			case "knife_navaja" -> "knife_gypsy_jackknife";
			case "knife_talon" -> "knife_widowmaker";
			case "knife_bowie" -> "knife_survival_bowie";
			default -> id;
		};
	}

	public static float textWidth(String s, float sizePx, int screenH) {
		return Minecraft.getInstance().font.width(s) * sizePx * k(screenH) / 9f;
	}

	/** The font size (at most {@code sizePx}) at which {@code s} fits {@code maxW}: titles shrink instead of overflowing. */
	public static float fitSize(String s, float maxW, float sizePx, int screenH) {
		float w = textWidth(s, sizePx, screenH);
		return w <= maxW || w <= 0 ? sizePx : sizePx * maxW / w;
	}

	/** A whole texture stretched into the rectangle, tinted. */
	public static void image(GuiGraphicsExtractor g, Identifier tex, float x, float y, float w, float h, int texW, int texH, int color) {
		var pose = g.pose();
		pose.pushMatrix();
		pose.translate(x, y);
		pose.scale(w / texW, h / texH);
		g.blit(RenderPipelines.GUI_TEXTURED, tex, 0, 0, 0f, 0f, texW, texH, texW, texH, texW, texH, color);
		pose.popMatrix();
	}

	/** Display name of a CS2 item ("weapon_ak47" -> "AK-47"). */
	public static String name(String item) {
		var mc = dev.countercraft.retakes.McItems.offer(item);
		if (mc != null) {
			return mc.name();
		}
		switch (item) {
			case "item_kevlar":
				return "Kevlar Vest";
			case "item_assaultsuit":
				return "Kevlar + Helmet";
			case "item_defuser":
				return "Defuse Kit";
			case dev.countercraft.team.Buying.NADE_KIT:
				return "Nade Kit";
			case dev.countercraft.team.ExtraAmmo.PRIMARY_ITEM:
				return "Primary Magazine";
			case dev.countercraft.team.ExtraAmmo.SECONDARY_ITEM:
				return "Secondary Magazine";
			default:
				break;
		}
		String id = Loadouts.modId(item);
		GunItem gun = CounterCraft.GUNS.get(id);
		if (gun != null) {
			return gun.spec().name();
		}
		GrenadeItem g = CounterCraft.GRENADES.get(id);
		if (g != null) {
			return g.def().name();
		}
		dev.countercraft.gun.Guns.MeleeDef knife = dev.countercraft.gun.Guns.MELEE.get(id);
		return knife != null ? knife.name() : id;
	}

	/** CS2 equipment icon name of an item. */
	public static String iconName(String item) {
		return switch (item) {
			case "item_kevlar" -> "armor";
			case "item_assaultsuit" -> "armor_helmet";
			case "item_defuser" -> "defuser";
			case dev.countercraft.team.ExtraAmmo.PRIMARY_ITEM -> "ammobox_threepack";
			case dev.countercraft.team.ExtraAmmo.SECONDARY_ITEM -> "ammobox";
			default -> Loadouts.modId(item);
		};
	}

	/** Buy menu icon texture and its size, or null. */
	public static Identifier icon(String item) {
		return CounterCraft.id("textures/gui/buy/" + iconName(item) + ".png");
	}

	public static int[] iconSize(String item) {
		if (!iconsLoaded) {
			iconsLoaded = true;
			try (InputStream in = Minecraft.getInstance().getResourceManager().open(CounterCraft.id("gui/buy_icons.json"))) {
				JsonObject icons = JsonParser.parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject().getAsJsonObject("icons");
				for (String k : icons.keySet()) {
					var a = icons.getAsJsonArray(k);
					ICON_SIZES.put(k, new int[] {a.get(0).getAsInt(), a.get(1).getAsInt()});
				}
			} catch (Exception e) {
				CounterCraft.LOG.warn("[countercraft] no buy menu icons (run converter --step ui): {}", e.toString());
			}
		}
		return ICON_SIZES.get(iconName(item));
	}

	/** Loadout tile (CS2 inventory render, 256 x 192) of an item. */
	public static Identifier tile(String item) {
		return CounterCraft.id("textures/gui/weapons/" + item + ".png");
	}

	/** Draw an item's white CS2 icon centred in the box, keeping its aspect, at most {@code hFrac} of the box height. */
	public static void iconIn(GuiGraphicsExtractor g, String item, float x, float y, float w, float h, float hFrac, int color) {
		int[] sz = iconSize(item);
		if (sz == null) {
			return;
		}
		float ih = h * hFrac;
		float iw = ih * sz[0] / sz[1];
		if (iw > w * 0.92f) {
			iw = w * 0.92f;
			ih = iw * sz[1] / sz[0];
		}
		image(g, icon(item), x + (w - iw) / 2, y + (h - ih) / 2, iw, ih, sz[0], sz[1], color);
	}

	/** An eased hover: its value (0..1) and when it was last advanced. */
	private static final class Hover {
		float value;
		long at;
	}

	private static final java.util.Map<Object, Hover> HOVER = new java.util.HashMap<>();

	/**
	 * A hover that eases in and out (about 0.08 s in, 0.15 s out) instead of snapping: 0..1 for {@code key} (anything
	 * stable: an item id, a slot name), advanced by real time.
	 */
	public static float hover(Object key, boolean on) {
		long now = System.nanoTime();
		Hover h = HOVER.computeIfAbsent(key, k -> new Hover());
		float dt = h.at == 0 ? 0f : Math.min(0.1f, (now - h.at) / 1e9f);
		h.at = now;
		h.value = on ? Math.min(1f, h.value + dt * 12f) : Math.max(0f, h.value - dt * 7f);
		if (HOVER.size() > 512) {
			HOVER.values().removeIf(v -> v.value <= 0f);
		}
		return h.value * h.value * (3f - 2f * h.value);
	}

	/**
	 * A CS2-style card: a soft top-lit fill that brightens with {@code hover} (0..1), a 1 px light top edge and dark bottom
	 * edge, a {@code accent}-coloured bar down the left that grows in on hover, and a white frame when selected.
	 */
	public static void card(GuiGraphicsExtractor g, float x, float y, float w, float h, float hover, int accent, boolean selected) {
		int x0 = (int) x, y0 = (int) y, x1 = (int) (x + w), y1 = (int) (y + h);
		int top = Math.round(0x22 + 0x22 * hover);
		int bottom = Math.round(0x0A + 0x10 * hover);
		g.fillGradient(x0, y0, x1, y1, top << 24 | 0xFFFFFF, bottom << 24 | 0xFFFFFF);
		if (hover > 0f) {
			g.fill(x0, y0, x1, y1, Math.round(0x26 * hover) << 24 | accent & 0xFFFFFF);
		}
		g.fill(x0, y0, x1, y0 + 1, 0x24FFFFFF);
		g.fill(x0, y1 - 1, x1, y1, 0x50000000);
		float bar = selected ? 1f : hover;
		if (bar > 0f) {
			float k = k(Minecraft.getInstance().getWindow().getGuiScaledHeight());
			int bw = Math.max(1, Math.round(3 * k));
			int bh = Math.round((y1 - y0) * (0.35f + 0.65f * bar));
			int by = y0 + (y1 - y0 - bh) / 2;
			g.fill(x0, by, x0 + bw, by + bh, Math.round(255 * bar) << 24 | accent & 0xFFFFFF);
		}
		if (selected) {
			g.outline(x0, y0, x1 - x0, y1 - y0, 0xFFFFFFFF);
		}
	}

	/** A dark panel: a top-to-bottom gradient with a faint frame. */
	public static void panel(GuiGraphicsExtractor g, float x, float y, float w, float h) {
		g.fillGradient((int) x, (int) y, (int) (x + w), (int) (y + h), 0xD0141619, 0xD0080909);
		g.outline((int) x, (int) y, (int) w, (int) h, 0x1EFFFFFF);
	}

	/** The menus' backdrop over the world (team select, buy menu, loadout): dark, a little lighter at the top. */
	public static void backdrop(GuiGraphicsExtractor g, int w, int h) {
		g.fillGradient(0, 0, w, h, 0xF0131619, 0xF8060708);
	}

	/** The menus' header, 64 px: the title at the top left and a faint rule under it (its buttons: {@link #headerButtons}). */
	public static void header(GuiGraphicsExtractor g, String title, int screenW, float k, int uiH) {
		text(g, title, 40 * k, 20 * k, 32, uiH, 0xFFFFFFFF, -1);
		int y = Math.round(64 * k);
		g.fill(0, y - 1, screenW, y, 0x1AFFFFFF);
	}

	/** The header's buttons from the right (0: the rightmost), each as wide as its icon and label: x, y, w, h. */
	public static float[][] headerButtons(String[] labels, Identifier[] icons, int screenW, float k, int uiH) {
		float[][] out = new float[labels.length][];
		float x = screenW - 32 * k;
		for (int i = 0; i < labels.length; i++) {
			float w = Math.max(120 * k, 32 * k + (icons[i] != null ? 32 * k : 0) + textWidth(labels[i], 18, uiH));
			x -= w;
			out[i] = new float[] {x, 12 * k, w, 40 * k};
			x -= 10 * k;
		}
		return out;
	}

	/**
	 * The menus' button (CS2's PopupButton): a translucent box that brightens with {@code hover} (0..1), an {@code accent}
	 * line along the bottom that grows out from the middle, and the icon (optional) and label centred. {@code primary}:
	 * filled with the accent, dark label (the confirming choice). Disabled: faded, no hover.
	 */
	public static void button(GuiGraphicsExtractor g, float[] b, Identifier icon, String label, float hover, int accent, boolean primary, boolean enabled,
			float k, int uiH) {
		int x0 = Math.round(b[0]), y0 = Math.round(b[1]), x1 = Math.round(b[0] + b[2]), y1 = Math.round(b[1] + b[3]);
		int rgb = accent & 0xFFFFFF;
		float hv = enabled ? hover : 0f;
		g.fill(x0, y0, x1, y1, primary ? Math.round(0xC0 + 0x3F * hv) << 24 | rgb : Math.round((enabled ? 0x1E : 0x12) + 0x1C * hv) << 24 | 0xFFFFFF);
		g.fill(x0, y0, x1, y0 + 1, 0x1AFFFFFF);
		if (!primary && hv > 0f) {
			int half = Math.round((x1 - x0) * hv / 2f);
			int mid = (x0 + x1) / 2;
			g.fill(mid - half, y1 - Math.max(1, Math.round(2 * k)), mid + half, y1, 0xFF000000 | rgb);
		}
		int color = primary ? 0xFF000000 : enabled ? 0xFFFFFFFF : 0x59FFFFFF;
		float ic = icon != null ? 24 * k : 0f;
		float content = (icon != null ? ic + 8 * k : 0f) + textWidth(label, 18, uiH);
		float x = b[0] + (b[2] - content) / 2;
		if (icon != null) {
			image(g, icon, x, b[1] + (b[3] - ic) / 2, ic, ic, 56, 56, color);
			x += ic + 8 * k;
		}
		text(g, label, x, b[1] + (b[3] - 14 * k) / 2, 18, uiH, color, -1, !primary);
	}

	/** An input box (a dropdown, the search): like {@link #button}'s box, with the accent line full while it's open or focused. */
	public static void field(GuiGraphicsExtractor g, float[] b, float hover, boolean active, int accent, float k) {
		int x0 = Math.round(b[0]), y0 = Math.round(b[1]), x1 = Math.round(b[0] + b[2]), y1 = Math.round(b[1] + b[3]);
		g.fill(x0, y0, x1, y1, Math.round(0x1E + 0x1C * Math.max(hover, active ? 1f : 0f)) << 24 | 0xFFFFFF);
		g.fill(x0, y0, x1, y0 + 1, 0x1AFFFFFF);
		g.fill(x0, y1 - Math.max(1, Math.round(2 * k)), x1, y1, active ? 0xFF000000 | accent & 0xFFFFFF : 0x30FFFFFF);
	}

	/** A tooltip by the cursor: the text on a dark box, kept on screen. */
	public static void tooltip(GuiGraphicsExtractor g, String s, int mouseX, int mouseY, float k, int uiH, int screenW) {
		float pad = 8 * k;
		float w = textWidth(s, 14, uiH) + 2 * pad;
		float h = 14 * k + 2 * pad;
		float x = Math.min(mouseX + 12, screenW - w - 4);
		float y = mouseY - h - 4;
		g.fill(Math.round(x), Math.round(y), Math.round(x + w), Math.round(y + h), 0xF0101214);
		g.outline(Math.round(x), Math.round(y), Math.round(w), Math.round(h), 0x30FFFFFF);
		text(g, s, x + pad, y + pad + 1, 14, uiH, 0xFFFFFFFF, -1);
	}

	public static boolean inside(double mx, double my, float x, float y, float w, float h) {
		return mx >= x && mx < x + w && my >= y && my < y + h;
	}
}
