package dev.countercraft.client.hud;

import dev.countercraft.client.loadout.CsUi;
import dev.countercraft.team.Teams;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.world.entity.player.Player;

/**
 * The player's compass, a heading strip at the top centre of the screen (the mod's own: CS2 has no heading compass, its
 * only one is Retakes' bombsite pips). Ticks every 5 degrees, the eight directions as letters, your bearing under the
 * centre mark, and the players Minecraft's locator bar would show, as their faces (framed in their locator colour, a
 * teammate's in their team colour; an arrow above or below while they're well above or below you), in its place: the
 * locator bar is gone while the compass is on ({@code ContextualBarMixin}). Teammates the locator doesn't know of (its
 * game rule off) within {@link #PIP_RANGE} blocks are a pip in their team colour. In a Minecraft Retakes match, the
 * round's objective as Retakes' pips: the bomb site "A" (the bomb once it's down), the hostages "H", the rescue zone "R"
 * while you carry one. Laid out in 1080p reference pixels
 * like the rest of the HUD; Minecraft's font. Vanilla's boss bars move down below it ({@link #height}). With the
 * compass off, the locator bar sits at the top of the screen instead ({@code LocatorBarMixin}).
 */
public final class CompassHud {
	/** Strip size (1080p px) and how much of the circle it shows. */
	private static final int W = 520;
	private static final int H = 24;
	/** The locator bar's top (GUI px; room above it for its dots' up arrows) and the space it takes with them. */
	public static final int LOCATOR_TOP = 8;
	private static final int LOCATOR_SPACE = LOCATOR_TOP + 5 + 7;
	/** The compass's top (GUI px: room for the faces' up arrows), in the locator bar's place. */
	private static final int TOP = 8;
	/** A player's face on the strip (1080p px). */
	private static final int FACE = 16;
	private static final float SPAN = 180f;
	private static final double PIP_RANGE = 256;
	private static final String[] LETTERS = {"N", "NE", "E", "SE", "S", "SW", "W", "NW"};

	private CompassHud() {
	}

	/** Space the locator bar, the compass and a planted bomb's icon take at the top (GUI units), for what sits below. */
	public static int height() {
		return baseHeight() + BombNotices.iconSpace();
	}

	/** Space the locator bar and the compass take at the top (GUI units): where the planted bomb's icon goes. */
	public static int baseHeight() {
		if (!dev.countercraft.client.options.CcOptions.compass()) {
			return LOCATOR_SPACE;
		}
		Minecraft mc = Minecraft.getInstance();
		return TOP + (int) Math.ceil((H + 26) * scale(mc));
	}

	private static float scale(Minecraft mc) {
		return (float) (mc.getWindow().getHeight() / 1080.0 / mc.getWindow().getGuiScale());
	}

	public static void render(GuiGraphicsExtractor g) {
		Minecraft mc = Minecraft.getInstance();
		Player me = mc.player;
		if (me == null || !dev.countercraft.client.options.CcOptions.compass()) {
			return;
		}
		float k = scale(mc);
		int screenW = Math.round(g.guiWidth() / k);
		int top = Math.round(TOP / k); // 1080p px
		var pose = g.pose();
		pose.pushMatrix();
		pose.scale(k, k);
		Font font = mc.font;
		int x0 = (screenW - W) / 2;
		int cx = screenW / 2;
		float pxPerDeg = W / SPAN;
		// bearing: 0 north, 90 east (Minecraft yaw 0 faces south, 90 west)
		float bearing = wrap360(me.getYRot() + 180f);
		// the strip: dark, fading out at both ends
		// (13 px steps: every fill is a GUI element vanilla layers per frame; 4 px steps were 130 of them)
		for (int i = 0; i < W; i += 13) {
			float edge = Math.min(i + 6.5f, W - i - 6.5f) / (W * 0.18f);
			int a = (int) (0x70 * Math.min(1f, edge));
			g.fill(x0 + i, top, x0 + Math.min(W, i + 13), top + H, a << 24);
		}
		// ticks and letters
		int first = (int) Math.floor((bearing - SPAN / 2) / 5f) * 5;
		for (int d = first; d <= bearing + SPAN / 2; d += 5) {
			float x = cx + (d - bearing) * pxPerDeg;
			float edge = Math.min(x - x0, x0 + W - x) / (W * 0.18f);
			if (edge <= 0) {
				continue;
			}
			int alpha = (int) (255 * Math.min(1f, edge));
			int dd = Math.floorMod(d, 360);
			if (dd % 45 == 0) {
				String s = LETTERS[dd / 45];
				boolean cardinal = dd % 90 == 0;
				int col = (dd == 0 ? 0xE05050 : cardinal ? 0xFFFFFF : 0xBFBFBF) | alpha << 24;
				float ts = cardinal ? 1.6f : 1.25f;
				pose.pushMatrix();
				pose.translate(x, top + H / 2f - font.lineHeight * ts / 2f + 1);
				pose.scale(ts, ts);
				g.text(font, s, -font.width(s) / 2, 0, col, true);
				pose.popMatrix();
			} else {
				int len = dd % 15 == 0 ? 8 : 4;
				g.fill(Math.round(x), top + H - len - 2, Math.round(x) + 1, top + H - 2, (alpha * 3 / 4) << 24 | 0xFFFFFF);
			}
		}
		// the players the locator bar would show (the server sends them, at any distance), as their faces
		String team = Teams.of(me);
		java.util.Set<java.util.UUID> shown = faces(g, mc, me, team, top, cx, pxPerDeg);
		// teammates it doesn't (its game rule off)
		if (mc.level != null) {
			for (Player p : mc.level.players()) {
				if (p == me || shown.contains(p.getUUID()) || p.isSpectator() || p.isInvisible() || !team.equals(Teams.of(p))) {
					continue;
				}
				double dx = p.getX() - me.getX();
				double dz = p.getZ() - me.getZ();
				double dist = Math.hypot(dx, dz);
				if (dist > PIP_RANGE || dist < 0.5) {
					continue;
				}
				float to = (float) Math.toDegrees(Math.atan2(dx, -dz)); // bearing to them: 0 north (-Z), 90 east (+X)
				float off = wrap180(to - bearing);
				if (Math.abs(off) > SPAN / 2 - 6) {
					continue;
				}
				int px = Math.round(cx + off * pxPerDeg);
				int col = (Teams.CT.equals(team) ? CsUi.CT_COLOR : CsUi.T_COLOR) & 0xFFFFFF;
				int a = (int) (255 * Math.max(0.35, 1 - dist / PIP_RANGE));
				g.fill(px - 3, top + 2, px + 3, top + 8, 0xFF000000);
				g.fill(px - 2, top + 3, px + 2, top + 7, a << 24 | col);
			}
		}
		// waypoints in this dimension: a small diamond in the waypoint's colour (in front of you only: they'd crowd the ends)
		for (dev.countercraft.waypoint.Waypoint w : dev.countercraft.client.waypoint.WaypointClient.here()) {
			double dx = w.x() - me.getX();
			double dz = w.z() - me.getZ();
			if (Math.hypot(dx, dz) < 0.5) {
				continue;
			}
			float off = wrap180((float) Math.toDegrees(Math.atan2(dx, -dz)) - bearing);
			if (Math.abs(off) > SPAN / 2 - 8) {
				continue;
			}
			int px = Math.round(cx + off * pxPerDeg);
			int my = top + H - 9;
			for (int row = -4; row <= 4; row++) {
				int half = 4 - Math.abs(row);
				g.fill(px - half - 1, my + row, px + half + 2, my + row + 1, 0xC0000000);
			}
			for (int row = -3; row <= 3; row++) {
				int half = 3 - Math.abs(row);
				g.fill(px - half, my + row, px + half + 1, my + row + 1, 0xFF000000 | w.color());
			}
		}
		// pings, at any range: a pointer in the pinger's colour, pinned to the strip's end (dimmer) while behind you
		for (dev.countercraft.client.radio.Pings.Mark m : dev.countercraft.client.radio.Pings.marks()) {
			double dx = m.x() - me.getX();
			double dz = m.z() - me.getZ();
			if (Math.hypot(dx, dz) < 0.5) {
				continue;
			}
			float off = wrap180((float) Math.toDegrees(Math.atan2(dx, -dz)) - bearing);
			float lim = SPAN / 2 - 8;
			boolean behind = Math.abs(off) > lim;
			int px = Math.round(cx + Math.max(-lim, Math.min(lim, off)) * pxPerDeg);
			int a = behind ? 0x99 : 0xFF;
			// a downward pointer (as the ping's own arrow), white-edged
			for (int row = 0; row < 8; row++) {
				int half = 7 - row;
				int y = top + H - 14 + row;
				g.fill(px - half - 1, y - 1, px + half + 2, y + 1, a << 24 | 0xFFFFFF);
			}
			for (int row = 0; row < 7; row++) {
				int half = 6 - row;
				int y = top + H - 14 + row;
				g.fill(px - half, y, px + half + 1, y + 1, a << 24 | (m.color() & 0xFFFFFF));
			}
		}
		// Minecraft Retakes: the round's objective (the bomb site, the bomb, the hostages, their rescue zone) as CS2's
		// Retakes compass pips: a lettered tag, pinned to the strip's end (dimmer) while behind you
		for (dev.countercraft.client.retakes.RetakesClient.Mark m : dev.countercraft.client.retakes.RetakesClient.marks()) {
			double dx = m.x() - me.getX();
			double dz = m.z() - me.getZ();
			if (Math.hypot(dx, dz) < 0.5) {
				continue;
			}
			float off = wrap180((float) Math.toDegrees(Math.atan2(dx, -dz)) - bearing);
			float lim = SPAN / 2 - 10;
			boolean behind = Math.abs(off) > lim;
			int px = Math.round(cx + Math.max(-lim, Math.min(lim, off)) * pxPerDeg);
			int a = behind ? 0x99 : 0xFF;
			int tw = font.width(m.label());
			g.fill(px - tw / 2 - 3, top + 2, px + (tw + 1) / 2 + 3, top + 14, a << 24);
			g.fill(px - tw / 2 - 3, top + 13, px + (tw + 1) / 2 + 3, top + 14, a << 24 | (m.color() & 0xFFFFFF));
			g.text(font, m.label(), px - tw / 2, top + 4, a << 24 | (m.color() & 0xFFFFFF), false);
		}
		// centre mark and bearing
		g.fill(cx, top - 3, cx + 1, top + H + 3, 0xFFFFFFFF);
		String deg = Integer.toString(Math.round(bearing) % 360);
		int bw = font.width(deg) * 2 + 12;
		g.fill(cx - bw / 2, top + H + 4, cx + bw / 2, top + H + 22, 0x90000000);
		pose.pushMatrix();
		pose.translate(cx, top + H + 5);
		pose.scale(2f, 2f);
		g.text(font, deg, -font.width(deg) / 2, 0, 0xFFFFFFFF, true);
		pose.popMatrix();
		pose.popMatrix();
	}

	/**
	 * The locator bar's players as faces on the strip, where it would put them (their bearing from the camera): framed in
	 * their locator colour (a teammate's in their team colour), fainter further off, with Minecraft's up / down arrow
	 * while they're well above or below the view. Their ids, so the teammate pips skip them.
	 */
	private static java.util.Set<java.util.UUID> faces(GuiGraphicsExtractor g, Minecraft mc, Player me, String team, int top, int cx, float pxPerDeg) {
		java.util.Set<java.util.UUID> shown = new java.util.HashSet<>();
		var camera = mc.getCameraEntity();
		if (mc.level == null || camera == null || mc.getConnection() == null) {
			return shown;
		}
		var level = mc.level;
		var ticks = level.tickRateManager();
		net.minecraft.world.waypoints.PartialTickSupplier partial = e -> mc.getDeltaTracker().getGameTimeDeltaPartialTick(!ticks.isEntityFrozen(e));
		mc.getConnection().getWaypointManager().forEachWaypoint(camera, w -> {
			java.util.UUID id = w.id().left().orElse(null);
			if (id == null || id.equals(camera.getUUID())) {
				return;
			}
			float off = (float) w.yawAngleToCamera(level, mc.gameRenderer.mainCamera(), partial);
			if (Math.abs(off) > SPAN / 2 - 8) {
				return;
			}
			var info = mc.getConnection().getPlayerInfo(id);
			Player p = level.getPlayerByUUID(id);
			int frame = p != null && team.equals(Teams.of(p)) ? (Teams.CT.equals(team) ? CsUi.CT_COLOR : CsUi.T_COLOR) & 0xFFFFFF
					: w.icon().color.orElse(0xFFFFFF) & 0xFFFFFF;
			double dist = Math.sqrt(w.distanceSquared(camera));
			int a = (int) (255 * Math.max(0.45, 1 - dist / 1000));
			int px = Math.round(cx + off * pxPerDeg);
			int fy = top + (H - FACE) / 2;
			g.fill(px - FACE / 2 - 1, fy - 1, px + FACE / 2 + 1, fy + FACE + 1, a << 24 | frame);
			if (info != null) {
				net.minecraft.client.gui.components.PlayerFaceExtractor.extractRenderState(g, info.getSkin(), px - FACE / 2, fy, FACE);
			} else {
				g.fill(px - FACE / 2, fy, px + FACE / 2, fy + FACE, 0xFF000000);
			}
			if (a < 255) {
				g.fill(px - FACE / 2, fy, px + FACE / 2, fy + FACE, (255 - a) * 3 / 4 << 24); // (fainter further off)
			}
			var pitch = w.pitchDirectionToCamera(level, mc.gameRenderer, partial);
			if (pitch != net.minecraft.world.waypoints.TrackedWaypoint.PitchDirection.NONE) {
				boolean up = pitch == net.minecraft.world.waypoints.TrackedWaypoint.PitchDirection.UP;
				// a small arrow over the face pointing up, or under it pointing down (as the locator bar's)
				for (int row = 0; row < 4; row++) {
					int half = up ? row : 3 - row;
					int y = up ? fy - 6 + row : fy + FACE + 2 + row;
					g.fill(px - half, y, px + half + 1, y + 1, a << 24 | 0xFFFFFF);
				}
			}
			shown.add(id);
		});
		return shown;
	}

	private static float wrap360(float a) {
		a %= 360f;
		return a < 0 ? a + 360f : a;
	}

	private static float wrap180(float a) {
		a = wrap360(a);
		return a > 180f ? a - 360f : a;
	}
}
