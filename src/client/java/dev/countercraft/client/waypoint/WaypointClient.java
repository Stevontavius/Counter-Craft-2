package dev.countercraft.client.waypoint;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.NativeImage;
import dev.countercraft.CounterCraft;
import dev.countercraft.client.loadout.CsUi;
import dev.countercraft.client.radio.Pings;
import dev.countercraft.client.radio.RadioWheel;
import dev.countercraft.net.WaypointEditPayload;
import dev.countercraft.net.WaypointsPayload;
import dev.countercraft.waypoint.Waypoint;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;

/**
 * Client side of waypoints: the world's list from the server, what you've hidden (single
 * waypoints, or everything a player made: kept on this computer), the keys, and the markers.
 * <ul>
 * <li>Hold the ping key 3 s (a ping goes out as you press it): Quick Waypoint, where it pinged, named and iconned for what
 * it pinged (a chest, a mob's face, a weapon). A ring round the crosshair fills while you hold.</li>
 * <li>The waypoint key (O): every waypoint, to change, hide or delete ({@link WaypointScreen}).</li>
 * </ul>
 * The markers: each waypoint in your dimension as a disc in its colour with its icon, drawn through walls, its distance
 * under it, and its name when you look at it (or it's close); on the compass too.
 */
public final class WaypointClient {
	public static final KeyMapping MENU = KeyMappingHelper.registerKeyMapping(
			new KeyMapping("key.countercraft.waypoints", InputConstants.Type.KEYBOARD, InputConstants.KEY_Y, RadioWheel.CATEGORY));
	/** Hold the ping key this long for a quick waypoint (s); its ring shows after the first part of it. */
	private static final double HOLD = 3.0;
	private static final double HOLD_SHOWS = 0.35;
	/** Marker sizes (CS2 panorama px at 1080p): the disc, its icon, the name and distance. */
	private static final float BADGE = 28;
	private static final float ICON = 18;
	private static final float NAME = 15;
	private static final float SMALL = 12;
	/** A marker's name shows within this many degrees of where you look, or this close (blocks). */
	private static final double FOCUS_DEG = 7;
	private static final double FOCUS_NEAR = 12;

	private static List<Waypoint> all = List.of();
	private static boolean enabled;
	private static boolean op;
	private static final Set<UUID> HIDDEN = new HashSet<>();
	private static final Set<UUID> HIDDEN_OWNERS = new HashSet<>();
	private static boolean prefsLoaded;
	private static long holdStart;
	private static boolean holdDone;

	private WaypointClient() {
	}

	/** Load the class while the client starts: its key must be registered before the options load. */
	public static void init() {
	}

	public static void onSync(WaypointsPayload p) {
		all = p.waypoints();
		enabled = p.enabled();
		op = p.op();
		if (Minecraft.getInstance().gui.screen() instanceof WaypointScreen s) {
			s.refresh();
		}
	}

	public static void clear() {
		all = List.of();
		enabled = false;
		op = false;
	}

	public static List<Waypoint> all() {
		return all;
	}

	public static boolean enabled() {
		return enabled;
	}

	/** Yours, or anyone's if you're an operator. */
	public static boolean mayEdit(Waypoint w) {
		Minecraft mc = Minecraft.getInstance();
		return op || mc.player != null && w.owner().equals(mc.player.getUUID());
	}

	public static String dimension() {
		Minecraft mc = Minecraft.getInstance();
		return mc.level == null ? "" : mc.level.dimension().identifier().toString();
	}

	public static void save(Waypoint w) {
		if (ClientPlayNetworking.canSend(WaypointEditPayload.TYPE)) {
			ClientPlayNetworking.send(new WaypointEditPayload(false, w));
		}
	}

	public static void delete(Waypoint w) {
		if (ClientPlayNetworking.canSend(WaypointEditPayload.TYPE)) {
			ClientPlayNetworking.send(new WaypointEditPayload(true, w));
		}
	}

	// ---- hidden (this computer's) ----

	public static boolean hidden(Waypoint w) {
		prefs();
		return HIDDEN.contains(w.id());
	}

	public static boolean ownerHidden(UUID owner) {
		prefs();
		return HIDDEN_OWNERS.contains(owner);
	}

	public static boolean shown(Waypoint w) {
		return !hidden(w) && !ownerHidden(w.owner());
	}

	public static void setHidden(Waypoint w, boolean hide) {
		prefs();
		if (hide ? HIDDEN.add(w.id()) : HIDDEN.remove(w.id())) {
			savePrefs();
		}
	}

	public static void setOwnerHidden(UUID owner, boolean hide) {
		prefs();
		if (hide ? HIDDEN_OWNERS.add(owner) : HIDDEN_OWNERS.remove(owner)) {
			savePrefs();
		}
	}

	private static Path prefsFile() {
		return FabricLoader.getInstance().getConfigDir().resolve("countercraft_waypoints.json");
	}

	private static void prefs() {
		if (prefsLoaded) {
			return;
		}
		prefsLoaded = true;
		try {
			Path f = prefsFile();
			if (Files.exists(f)) {
				JsonObject j = JsonParser.parseString(Files.readString(f, StandardCharsets.UTF_8)).getAsJsonObject();
				j.getAsJsonArray("hidden").forEach(e -> HIDDEN.add(UUID.fromString(e.getAsString())));
				j.getAsJsonArray("hidden_owners").forEach(e -> HIDDEN_OWNERS.add(UUID.fromString(e.getAsString())));
			}
		} catch (Exception e) {
			CounterCraft.LOG.warn("[countercraft] waypoint settings not read: {}", e.toString());
		}
	}

	private static void savePrefs() {
		JsonObject j = new JsonObject();
		JsonArray h = new JsonArray();
		HIDDEN.forEach(u -> h.add(u.toString()));
		JsonArray o = new JsonArray();
		HIDDEN_OWNERS.forEach(u -> o.add(u.toString()));
		j.add("hidden", h);
		j.add("hidden_owners", o);
		try {
			Files.writeString(prefsFile(), j.toString(), StandardCharsets.UTF_8);
		} catch (Exception e) {
			CounterCraft.LOG.warn("[countercraft] waypoint settings not saved: {}", e.toString());
		}
	}

	// ---- keys ----

	public static void tick(Minecraft mc) {
		while (MENU.consumeClick()) {
			if (mc.player != null && mc.gui.screen() == null) {
				if (enabled) {
					mc.gui.setScreen(new WaypointScreen(null));
				} else {
					mc.player.sendOverlayMessage(Component.literal("Waypoints are off in this mode"));
				}
			}
		}
		boolean down = RadioWheel.PING.isDown() && mc.player != null && mc.gui.screen() == null && !RadioWheel.isOpen();
		if (!down) {
			holdStart = 0;
			holdDone = false;
			return;
		}
		long now = System.nanoTime();
		if (holdStart == 0) {
			holdStart = now;
		}
		if (!holdDone && (now - holdStart) / 1e9 >= HOLD) {
			holdDone = true;
			if (!enabled) {
				mc.player.sendOverlayMessage(Component.literal("Waypoints are off in this mode")); // as the menu key says
				return;
			}
			Pings.Spot spot = Pings.lastSpot();
			Vec3 at = spot != null ? spot.at() : mc.player.position();
			mc.gui.setScreen(new QuickWaypointScreen(at, dimension(), spot != null ? spot.name() : "Waypoint",
					spot != null ? spot.icon() : Waypoint.DEFAULT_ICON));
		}
	}

	// ---- markers ----

	/** The waypoints shown in this dimension, for the compass. */
	public static List<Waypoint> here() {
		String dim = dimension();
		List<Waypoint> out = new ArrayList<>();
		if (!enabled) {
			return out;
		}
		for (Waypoint w : all) {
			if (w.dim().equals(dim) && shown(w)) {
				out.add(w);
			}
		}
		return out;
	}

	public static void hud(GuiGraphicsExtractor g) {
		Minecraft mc = Minecraft.getInstance();
		if (mc.player == null || !dev.countercraft.client.GunHud.drawHud || RadioWheel.isOpen()) {
			return;
		}
		int sw = g.guiWidth();
		int sh = g.guiHeight();
		float k = CsUi.k(sh);
		Vec3 eye = mc.gameRenderer.mainCamera().position();
		var fw = mc.gameRenderer.mainCamera().forwardVector();
		float gs = (float) mc.getWindow().getGuiScale();
		Identifier disc = disc(Math.round(BADGE * k * gs));
		for (Waypoint w : here()) {
			Vec3 at = new Vec3(w.x(), w.y(), w.z());
			float[] s = Pings.toScreen(at, sw, sh);
			if (s == null) {
				continue;
			}
			Vec3 rel = at.subtract(eye);
			double dist = rel.length();
			double cos = dist < 1e-6 ? 1 : (rel.x * fw.x() + rel.y * fw.y() + rel.z * fw.z()) / dist;
			boolean focus = dist < FOCUS_NEAR || cos > Math.cos(Math.toRadians(FOCUS_DEG));
			float b = BADGE * k;
			// a map pin: its point on the spot, the disc in the waypoint's colour above it (dark-edged, its icon on it),
			// the name (looked at, or close) and the distance above that
			int tip = Math.round(s[1]);
			int rows = Math.max(3, Math.round(6 * k));
			for (int r = 0; r < rows; r++) {
				int half = Math.round((r + 1) * b * 0.22f / rows);
				g.fill(Math.round(s[0]) - half, tip - r - 1, Math.round(s[0]) + half + 1, tip - r, 0xE6000000 | w.color());
			}
			float cy = tip - rows - b / 2 + k;
			CsUi.image(g, disc, s[0] - b / 2 - k * 1.5f, cy - b / 2 - k * 1.5f, b + k * 3, b + k * 3, 64, 64, 0xC0000000);
			CsUi.image(g, disc, s[0] - b / 2, cy - b / 2, b, b, 64, 64, 0xE6000000 | w.color());
			float is = ICON * k;
			WaypointIcons.draw(g, w.icon(), s[0] - is / 2, cy - is / 2, is, 0xFFFFFFFF);
			float ty = cy - b / 2 - 3 * k - SMALL * k;
			CsUi.text(g, Math.round(dist) + " m", s[0], ty, SMALL, sh, 0xFFBFC4CA, 0);
			if (focus) {
				CsUi.text(g, w.name(), s[0], ty - NAME * k * 1.1f, NAME, sh, 0xFFFFFFFF, 0);
			}
		}
		holdRing(g, sw, sh, k);
	}

	/** The ring round the crosshair while the ping key is held for a quick waypoint. */
	private static void holdRing(GuiGraphicsExtractor g, int sw, int sh, float k) {
		if (holdStart == 0 || holdDone || !enabled) {
			return;
		}
		double t = (System.nanoTime() - holdStart) / 1e9;
		if (t < HOLD_SHOWS) {
			return;
		}
		float p = (float) Math.min(1, (t - HOLD_SHOWS) / (HOLD - HOLD_SHOWS));
		float cx = sw / 2f;
		float cy = sh / 2f;
		float r = 22 * k;
		int n = 40;
		for (int i = 0; i < n; i++) {
			double a = i * Math.PI * 2 / n;
			int x = Math.round(cx + (float) Math.sin(a) * r);
			int y = Math.round(cy - (float) Math.cos(a) * r);
			int d = Math.max(1, Math.round(1.5f * k));
			g.fill(x - d, y - d, x + d, y + d, i < p * n ? 0xFFDCB45A : 0x60FFFFFF);
		}
		CsUi.text(g, "Hold for a waypoint", cx, cy + r + 6 * k, 12, sh, 0xFFE8E8E8, 0);
	}

	/** The marker's disc, anti-aliased, made at the screen's size (drawn twice: dark and a little bigger, then the colour). */
	private static int discPx;
	private static final Identifier DISC = CounterCraft.id("dynamic/waypoint_disc");

	private static Identifier disc(int px) {
		if (px != discPx) {
			discPx = px;
			int n = Math.max(8, px);
			NativeImage img = new NativeImage(n, n, true);
			double r = n / 2.0;
			for (int y = 0; y < n; y++) {
				for (int x = 0; x < n; x++) {
					double d = r - Math.hypot(x + 0.5 - r, y + 0.5 - r);
					img.setPixel(x, y, (int) Math.round(255 * Math.max(0, Math.min(1, d + 0.5))) << 24 | 0xFFFFFF);
				}
			}
			Minecraft.getInstance().getTextureManager().register(DISC, new DynamicTexture(() -> "countercraft waypoint disc", img));
		}
		return DISC;
	}
}
