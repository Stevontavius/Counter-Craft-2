package dev.countercraft.client.radio;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.NativeImage;
import dev.countercraft.CounterCraft;
import dev.countercraft.client.loadout.CsUi;
import dev.countercraft.net.RadioPayload;
import java.util.ArrayList;
import java.util.List;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;

/**
 * CS2's radial radio (chat wheel). Hold C ({@code +radialradio}) or V ({@code +radialradio2}) to open it, move the mouse
 * toward a command, let go to say it; the mouse wheel switches between the three tabs. A quick tap with nothing chosen
 * pings instead (cl_radial_radio_tap_to_ping). Segment 1 is at the top, then clockwise, as CS2's.
 * <p>
 * The options are survival's ({@link #TABS}): CS2's default tabs are about bombsites, hostages and the economy. The
 * labels, icons and voice lines are CS2's own chat wheel ones (radio/chatwheel.json). The look is Counter-Craft's, in
 * CS2's style: eight dark segments round a centre disc, the one you point at lit with a bright rim, its icon and words
 * brightening, the centre saying what you'll say (or that a tap pings), the tab's name and dots. The segments are drawn
 * from textures made at the screen's own resolution (anti-aliased, regenerated on a resize).
 */
public final class RadioWheel {
	public static final KeyMapping.Category CATEGORY = new KeyMapping.Category(CounterCraft.id("radio"));
	public static final KeyMapping RADIO = KeyMappingHelper.registerKeyMapping(
			new KeyMapping("key.countercraft.radio", InputConstants.Type.KEYBOARD, InputConstants.KEY_C, CATEGORY));
	public static final KeyMapping RADIO2 = KeyMappingHelper.registerKeyMapping(
			new KeyMapping("key.countercraft.radio2", InputConstants.Type.KEYBOARD, InputConstants.KEY_V, CATEGORY));
	public static final KeyMapping PING = KeyMappingHelper.registerKeyMapping(
			new KeyMapping("key.countercraft.ping", InputConstants.Type.MOUSE, InputConstants.MOUSE_BUTTON_MIDDLE, CATEGORY));

	/** A tab: its name and eight chat wheel options (CS2's keys), segment 1 at the top, then clockwise. */
	record Tab(String name, String[] options) {
	}

	/**
	 * Survival's wheel: getting the group about (C), fighting (V), and answering. Other modes (Minecraft Retakes) will
	 * bring CS2's own tabs.
	 */
	static final Tab[] TABS = {
			new Tab("Team", new String[] {"Chatwheel_followme", "Chatwheel_gogogo", "Chatwheel_onmyway", "Chatwheel_rotatetome",
					"Chatwheel_holdposition", "Chatwheel_sticktogether", "Chatwheel_spreadout", "Chatwheel_fallback"}),
			new Tab("Combat", new String[] {"Chatwheel_enemyspotted", "Chatwheel_needbackup", "Chatwheel_multipleenemieshere",
					"Chatwheel_coveringyou", "Chatwheel_heardnoise", "Chatwheel_sniperspotted", "Chatwheel_sectorclear", "Chatwheel_inposition"}),
			new Tab("Reply", new String[] {"Chatwheel_affirmative", "Chatwheel_thanks", "Chatwheel_compliment", "Chatwheel_cheer",
					"Chatwheel_negative", "Chatwheel_sorry", "Chatwheel_peptalk", "Chatwheel_followingyou"})};
	/** Seconds: releasing sooner than this with nothing selected pings instead. */
	private static final double TAP = 0.25;
	/** Mouse travel (look degrees) needed to pick a segment, and its cap. */
	private static final double DEAD = 4.0;
	private static final double REACH = 12.0;

	/** Sizes (CS2 panorama px at 1080p): the ring, the gap between segments, the lit rim, the centre disc. */
	private static final float R_OUT = 275;
	private static final float R_IN = 108;
	private static final float GAP = 5;
	private static final float RIM = 5;
	private static final float DISC = 96;
	private static final float ICON = 50;
	private static final float LABEL = 18;
	private static final float OPEN_SECONDS = 0.12f;
	private static final int SEGMENT = 0xB5121417;
	private static final int SEGMENT_HOT = 0xEA4A515C;

	private static boolean open;
	private static KeyMapping heldKey;
	private static int tab;
	private static double mx;
	private static double my;
	private static long openedAt;

	private RadioWheel() {
	}

	public static void init() {
	}

	/** {@code /cs_radio <option>} (a chat wheel option, e.g. Chatwheel_enemyspotted) and {@code /cs_ping}. */
	public static void register(com.mojang.brigadier.CommandDispatcher<net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource> d) {
		var options = java.util.Arrays.stream(TABS).flatMap(t -> java.util.Arrays.stream(t.options())).distinct().toList();
		d.register(net.fabricmc.fabric.api.client.command.v2.ClientCommands.literal("cs_radio")
				.then(net.fabricmc.fabric.api.client.command.v2.ClientCommands.argument("option", com.mojang.brigadier.arguments.StringArgumentType.word())
						.suggests((c, b) -> net.minecraft.commands.SharedSuggestionProvider.suggest(options, b))
						.executes(c -> {
							String key = com.mojang.brigadier.arguments.StringArgumentType.getString(c, "option");
							RadioClient.Option o = RadioClient.option(key);
							if (o == null) {
								c.getSource().sendError(net.minecraft.network.chat.Component.literal("Unknown chat wheel option " + key));
								return 0;
							}
							ClientPlayNetworking.send(new RadioPayload(o.concept(), key));
							return 1;
						})));
		d.register(net.fabricmc.fabric.api.client.command.v2.ClientCommands.literal("cs_ping").executes(c -> {
			Pings.pingHere(Minecraft.getInstance(), false);
			return 1;
		}));
	}

	public static boolean isOpen() {
		return open;
	}

	/** Client tick: open / close with the keys. */
	public static void tick(Minecraft mc) {
		while (RADIO.consumeClick() || RADIO2.consumeClick()) {
			// drained; held state drives the wheel
		}
		if (mc.player == null || mc.gui.screen() != null) {
			open = false;
			return;
		}
		if (!open) {
			KeyMapping k = RADIO.isDown() ? RADIO : RADIO2.isDown() ? RADIO2 : null;
			if (k != null) {
				open = true;
				heldKey = k;
				tab = k == RADIO ? 0 : 1;
				mx = my = 0;
				openedAt = System.nanoTime();
			}
			return;
		}
		if (!heldKey.isDown()) {
			open = false;
			int seg = selected();
			if (seg >= 0) {
				String key = TABS[tab].options()[seg];
				RadioClient.Option o = RadioClient.option(key);
				if (o != null && ClientPlayNetworking.canSend(RadioPayload.TYPE)) {
					ClientPlayNetworking.send(new RadioPayload(o.concept(), key));
				}
			} else if ((System.nanoTime() - openedAt) / 1e9 < TAP) {
				Pings.pingHere(mc, false);
			}
		}
	}

	/** Mouse look while open moves the selector instead of the view. */
	public static void mouse(double dYaw, double dPitch) {
		mx += dYaw * 0.15;
		my += dPitch * 0.15;
		double len = Math.hypot(mx, my);
		if (len > REACH) {
			mx *= REACH / len;
			my *= REACH / len;
		}
	}

	public static void scroll(double dy) {
		tab = Math.floorMod(tab + (dy < 0 ? 1 : -1), TABS.length);
	}

	/** Segment under the selector (0 = top, clockwise), or -1 in the middle. */
	private static int selected() {
		if (Math.hypot(mx, my) < DEAD) {
			return -1;
		}
		double ang = Math.toDegrees(Math.atan2(mx, -my)); // 0 = up, clockwise
		return Math.floorMod((int) Math.round(ang / 45.0), 8);
	}

	public static void render(GuiGraphicsExtractor g) {
		if (!open) {
			return;
		}
		Minecraft mc = Minecraft.getInstance();
		int sh = g.guiHeight();
		float k = CsUi.k(sh);
		float gs = (float) mc.getWindow().getGuiScale();
		Art art = art(Math.round(R_OUT * k * gs) / R_OUT);
		float cx = g.guiWidth() / 2f;
		float cy = sh / 2f;
		float t = Math.min(1f, (System.nanoTime() - openedAt) / 1e9f / OPEN_SECONDS);
		float ease = 1f - (1f - t) * (1f - t);
		float alpha = ease;
		var pose = g.pose();
		pose.pushMatrix();
		float sc = 0.94f + 0.06f * ease;
		pose.translate(cx, cy);
		pose.scale(sc, sc);
		pose.translate(-cx, -cy);
		int sel = selected();
		Tab current = TABS[tab];
		for (int i = 0; i < 8; i++) {
			float hot = CsUi.hover("radial" + i, i == sel);
			Art.Piece seg = art.segments[i];
			CsUi.image(g, seg.id, cx + seg.x / gs, cy + seg.y / gs, seg.w / gs, seg.h / gs, seg.w, seg.h, scale(mix(SEGMENT, SEGMENT_HOT, hot), alpha));
			if (hot > 0.01f) {
				Art.Piece rim = art.rims[i];
				CsUi.image(g, rim.id, cx + rim.x / gs, cy + rim.y / gs, rim.w / gs, rim.h / gs, rim.w, rim.h, scale(0xF0FFFFFF, alpha * hot));
			}
			RadioClient.Option o = RadioClient.option(current.options()[i]);
			double a = Math.toRadians(i * 45.0);
			float r = (R_IN + R_OUT) / 2f * k;
			float ix = cx + (float) Math.sin(a) * r;
			float iy = cy - (float) Math.cos(a) * r;
			int ink = scale(mix(0xFFAEB4BD, 0xFFFFFFFF, hot), alpha);
			float is = ICON * k * (1f + 0.08f * hot);
			if (o != null && o.icon() != null) {
				CsUi.image(g, CounterCraft.id("textures/hud/chatwheel/" + o.icon() + ".png"), ix - is / 2, iy - is * 0.85f, is, is, 64, 64, ink);
			}
			List<String> lines = wrap(o != null ? o.text() : current.options()[i], 132 * k, LABEL, sh);
			float ly = iy + is * 0.25f;
			for (String line : lines) {
				CsUi.text(g, line, ix, ly, LABEL, sh, ink, 0);
				ly += LABEL * k * 1.15f;
			}
		}
		// the centre: the tab, what you'll say (or that a tap pings), the tabs as dots
		CsUi.image(g, art.disc.id, cx + art.disc.x / gs, cy + art.disc.y / gs, art.disc.w / gs, art.disc.h / gs, art.disc.w, art.disc.h,
				scale(0xDC0B0C0E, alpha));
		CsUi.text(g, current.name().toUpperCase(java.util.Locale.ROOT), cx, cy - 64 * k, 17, sh, scale(CsUi.T_COLOR, alpha), 0);
		if (sel >= 0) {
			RadioClient.Option o = RadioClient.option(current.options()[sel]);
			List<String> lines = wrap(o != null ? o.text() : "", 160 * k, 22, sh);
			float ly = cy - lines.size() * 22 * k * 0.58f;
			for (String line : lines) {
				CsUi.text(g, line, cx, ly, 22, sh, scale(0xFFFFFFFF, alpha), 0);
				ly += 22 * k * 1.15f;
			}
		} else {
			CsUi.text(g, "Ping", cx, cy - 16 * k, 22, sh, scale(0xFFFFFFFF, alpha), 0);
			CsUi.text(g, "tap to ping", cx, cy + 10 * k, 14, sh, scale(0xFF9AA0A8, alpha), 0);
		}
		for (int i = 0; i < TABS.length; i++) {
			float dx = cx + (i - (TABS.length - 1) / 2f) * 16 * k;
			float d = (i == tab ? 4.5f : 3.5f) * k;
			g.fill(Math.round(dx - d), Math.round(cy + 46 * k - d), Math.round(dx + d), Math.round(cy + 46 * k + d),
					scale(i == tab ? 0xFFFFFFFF : 0x80FFFFFF, alpha));
		}
		CsUi.text(g, "scroll: tabs", cx, cy + 58 * k, 13, sh, scale(0xFF7D838C, alpha), 0);
		// a notch on the disc toward the mouse
		double len = Math.hypot(mx, my);
		if (len > DEAD * 0.4) {
			pose.pushMatrix();
			pose.translate(cx, cy);
			pose.rotate((float) Math.atan2(mx, -my));
			int na = Math.round(255 * alpha * (float) Math.min(1.0, len / DEAD));
			g.fill(Math.round(-5 * k), Math.round(-(DISC + 7) * k), Math.round(5 * k), Math.round(-(DISC + 2) * k), na << 24 | 0xFFFFFF);
			pose.popMatrix();
		}
		pose.popMatrix();
	}

	/** Words wrapped to {@code maxW}, two lines at most (the second cut with "..."). */
	private static List<String> wrap(String s, float maxW, float size, int sh) {
		List<String> out = new ArrayList<>(2);
		String line = "";
		for (String w : s.split(" ")) {
			String next = line.isEmpty() ? w : line + " " + w;
			if (!line.isEmpty() && CsUi.textWidth(next, size, sh) > maxW) {
				out.add(line);
				line = w;
			} else {
				line = next;
			}
		}
		out.add(line);
		if (out.size() > 2) {
			out.set(1, CsUi.fit(String.join(" ", out.subList(1, out.size())), maxW, size, sh));
			out = new ArrayList<>(out.subList(0, 2));
		}
		return out;
	}

	private static int mix(int a, int b, float t) {
		int out = 0;
		for (int s = 0; s < 32; s += 8) {
			int ca = a >>> s & 255;
			int cb = b >>> s & 255;
			out |= Math.round(ca + (cb - ca) * t) << s;
		}
		return out;
	}

	private static int scale(int argb, float alpha) {
		return Math.round((argb >>> 24) * Math.max(0f, Math.min(1f, alpha))) << 24 | (argb & 0xFFFFFF);
	}

	// ---- the wheel's textures, at the screen's resolution ----

	/** The segments, their lit rims and the centre disc, for one size (physical px per panorama px). */
	private static final class Art {
		/** A texture and where it goes (physical px from the centre). */
		record Piece(Identifier id, int x, int y, int w, int h) {
		}

		final float px;
		final Piece[] segments = new Piece[8];
		final Piece[] rims = new Piece[8];
		Piece disc;

		Art(float px) {
			this.px = px;
		}
	}

	private static Art art;

	private static Art art(float px) {
		if (art != null && art.px == px) {
			return art;
		}
		Art a = new Art(px);
		float rOut = R_OUT * px;
		float rIn = R_IN * px;
		for (int i = 0; i < 8; i++) {
			a.segments[i] = wedge("radial_segment_" + i, i, rIn, rOut, GAP * px);
			a.rims[i] = wedge("radial_rim_" + i, i, rOut - RIM * px, rOut, GAP * px);
		}
		float rd = DISC * px;
		int n = (int) Math.ceil(rd) + 1;
		NativeImage img = new NativeImage(2 * n, 2 * n, true);
		for (int y = 0; y < 2 * n; y++) {
			for (int x = 0; x < 2 * n; x++) {
				double r = Math.hypot(x + 0.5 - n, y + 0.5 - n);
				img.setPixel(x, y, coverage(rd - r) << 24 | 0xFFFFFF);
			}
		}
		a.disc = new Art.Piece(register("radial_disc", img), -n, -n, 2 * n, 2 * n);
		art = a;
		return a;
	}

	/**
	 * Segment {@code i} (45 degrees, centred on {@code i * 45} clockwise from the top) between two radii, a straight gap
	 * of {@code gap} px from its neighbours, its edges anti-aliased; cut to its own box.
	 */
	private static Art.Piece wedge(String name, int i, float rIn, float rOut, float gap) {
		double c = Math.toRadians(i * 45.0);
		double h = Math.toRadians(22.5);
		double ux = Math.sin(c);
		double uy = -Math.cos(c);
		// the inward normals of its two straight sides (lines through the centre at c - h and c + h)
		double n1x = Math.cos(c - h);
		double n1y = Math.sin(c - h);
		double n2x = -Math.cos(c + h);
		double n2y = -Math.sin(c + h);
		// its box: the outer arc and the inner corners
		double x0 = Double.MAX_VALUE;
		double y0 = Double.MAX_VALUE;
		double x1 = -Double.MAX_VALUE;
		double y1 = -Double.MAX_VALUE;
		for (int s = 0; s <= 16; s++) {
			double a = c - h + 2 * h * s / 16;
			for (float r : new float[] {rIn, rOut}) {
				double px = Math.sin(a) * r;
				double py = -Math.cos(a) * r;
				x0 = Math.min(x0, px);
				y0 = Math.min(y0, py);
				x1 = Math.max(x1, px);
				y1 = Math.max(y1, py);
			}
		}
		int bx = (int) Math.floor(x0) - 1;
		int by = (int) Math.floor(y0) - 1;
		int bw = (int) Math.ceil(x1) + 1 - bx;
		int bh = (int) Math.ceil(y1) + 1 - by;
		NativeImage img = new NativeImage(bw, bh, true);
		for (int y = 0; y < bh; y++) {
			for (int x = 0; x < bw; x++) {
				double px = bx + x + 0.5;
				double py = by + y + 0.5;
				double r = Math.hypot(px, py);
				int cov = 0;
				if (r > rIn - 1 && r < rOut + 1 && px * ux + py * uy > 0) {
					double side = Math.min(px * n1x + py * n1y, px * n2x + py * n2y) - gap / 2;
					cov = Math.min(coverage(side), Math.min(coverage(r - rIn), coverage(rOut - r)));
				}
				img.setPixel(x, y, cov << 24 | 0xFFFFFF);
			}
		}
		return new Art.Piece(register(name, img), bx, by, bw, bh);
	}

	/** Alpha (0..255) of a pixel whose centre is {@code d} px inside an edge. */
	private static int coverage(double d) {
		return (int) Math.round(255 * Math.max(0.0, Math.min(1.0, d + 0.5)));
	}

	private static Identifier register(String name, NativeImage img) {
		Identifier id = CounterCraft.id("dynamic/" + name);
		Minecraft.getInstance().getTextureManager().register(id, new DynamicTexture(() -> "countercraft " + name, img));
		return id;
	}
}
