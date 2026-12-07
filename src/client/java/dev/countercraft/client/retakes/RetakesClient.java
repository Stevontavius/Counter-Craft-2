package dev.countercraft.client.retakes;

import dev.countercraft.client.hud.BombHud;
import dev.countercraft.client.loadout.MusicKit;
import dev.countercraft.net.RetakesIntroPayload;
import dev.countercraft.net.RetakesLoadingPayload;
import dev.countercraft.net.RetakesPickupPayload;
import dev.countercraft.net.RetakesRoundEndPayload;
import dev.countercraft.net.RetakesRoundPayload;
import dev.countercraft.net.RetakesSetupPayload;
import dev.countercraft.retakes.Match;
import dev.countercraft.team.Teams;
import java.util.ArrayList;
import java.util.List;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.npc.villager.Villager;

/**
 * Minecraft Retakes on the client. The server's setup, loading and intro messages open their screens, each once
 * Minecraft's own loading screen (joining, changing dimension) has gone, so it finishes as it should. A match's round
 * ({@link RetakesRoundPayload}) drives the rest: the clock and score at the top ({@link RoundHud}), freeze time (no
 * moving: CsPlayerMovement; the world in black and white, its colour coming back as the freeze runs out), the buy
 * period, the equipped music kit's round music (round start, round action, the ten second warning, won / lost
 * round), CS2's round end banner and its announcer (only for a won round; after "The bomb has been defused" when that's
 * how), and E on a hostage to pick it up.
 */
public final class RetakesClient {
	private static RetakesSetupPayload setup;
	private static RetakesLoadingPayload loading;
	private static RetakesIntroPayload intro;

	/** The match's round as last told, when (nanos), and its end. */
	private static RetakesRoundPayload round;
	private static long roundAt;
	private static RetakesRoundEndPayload end;
	private static long endAt;
	private static int lastPhase = -1;
	/** The announcer's win line, waiting to be said (after the defuse line). */
	private static String pendingAnnounce;
	private static long pendingSince;
	/** The round's music take ("_02"), and whether its ten second warning has played. */
	private static String take = "";
	private static boolean tenSeconds;
	/** Freeze time's black and white: from when (nanos) to when it's in colour again. */
	private static long grayFrom = -1;
	private static long grayUntil;
	private static RetakesPickupPayload pickup;
	/** The hostage E is held on (entity id; -1 none). */
	private static int holding = -1;

	/** The black and white's steps (post effects retakes_freeze_1..N: N fully grey). */
	private static final int GRAY_STEPS = 10;

	private RetakesClient() {
	}

	public static void init() {
		ClientPlayNetworking.registerGlobalReceiver(RetakesSetupPayload.TYPE, (p, c) -> {
			setup = p;
			round = null; // (a new run: the last one's round is over)
			lastPhase = -1;
		});
		ClientPlayNetworking.registerGlobalReceiver(RetakesLoadingPayload.TYPE, (p, c) -> {
			loading = p;
			setup = null;
			round = null; // (on to the next dimension)
			lastPhase = -1;
		});
		ClientPlayNetworking.registerGlobalReceiver(RetakesIntroPayload.TYPE, (p, c) -> {
			intro = p;
			loading = null;
			setup = null;
		});
		ClientPlayNetworking.registerGlobalReceiver(RetakesRoundPayload.TYPE, (p, c) -> onRound(p));
		ClientPlayNetworking.registerGlobalReceiver(RetakesRoundEndPayload.TYPE, (p, c) -> onEnd(p));
		ClientPlayNetworking.registerGlobalReceiver(RetakesPickupPayload.TYPE, (p, c) -> {
			if (p.progress() >= 1f) {
				dev.countercraft.client.hud.DefuseBar.defused();
			}
			pickup = p.progress() < 0f || p.progress() >= 1f ? null : p;
		});
		ClientTickEvents.END_CLIENT_TICK.register(RetakesClient::tick);
		ClientPlayConnectionEvents.DISCONNECT.register((h, c) -> {
			setup = null;
			loading = null;
			intro = null;
			round = null;
			end = null;
			lastPhase = -1;
			pendingAnnounce = null;
			pickup = null;
			grayFrom = -1;
		});
	}

	// ---------------------------------------------------------------- the round

	private static void onRound(RetakesRoundPayload p) {
		boolean newRound = round == null || p.round() != round.round() || lastPhase == Match.OVER && p.phase() != Match.OVER;
		round = p;
		roundAt = System.nanoTime();
		if (p.phase() == lastPhase && !newRound) {
			return;
		}
		phaseAt = roundAt;
		switch (p.phase()) {
			case Match.FREEZE -> {
				if (lastPhase != Match.FREEZE) {
					end = null;
					tenSeconds = false;
					pickTake();
					MusicKit.play("startround" + take, "snd_roundstart_volume");
					grayFrom = -1;
					grayUntil = roundAt + p.left() * 50_000_000L;
				}
			}
			case Match.LIVE -> {
				if (lastPhase == Match.FREEZE) {
					MusicKit.play(MusicKit.has("startaction" + take) ? "startaction" + take : "startaction", "snd_roundaction_volume");
				}
			}
			default -> {
			}
		}
		lastPhase = p.phase();
	}

	/** One take a round, as CS2 picks one (startround_01..: each with its startaction). */
	private static void pickTake() {
		List<String> takes = new ArrayList<>();
		for (int i = 1; i <= 9; i++) {
			String t = String.format("_%02d", i);
			if (MusicKit.has("startround" + t)) {
				takes.add(t);
			}
		}
		take = takes.isEmpty() ? "" : takes.get(java.util.concurrent.ThreadLocalRandom.current().nextInt(takes.size()));
	}

	private static void onEnd(RetakesRoundEndPayload p) {
		end = p;
		endAt = System.nanoTime();
		pickup = null;
		MusicKit.play(p.won() ? "wonround" : "lostround", "snd_roundend_volume");
		if (p.won()) {
			// CS2's announcer: Counter-Terrorists Win / Terrorists Win (a lost round has none); a defuse's line first
			pendingAnnounce = Teams.CT.equals(p.winner()) ? "announcer.ctwin" : "announcer.terwin";
			pendingSince = System.nanoTime();
		}
	}

	/** In a Minecraft Retakes match (the server has told us its round). */
	public static boolean inMatch() {
		return round != null && Minecraft.getInstance().player != null;
	}

	public static RetakesRoundPayload round() {
		return round;
	}

	public static RetakesRoundEndPayload end() {
		return end;
	}

	/** Seconds since the round was decided (its banner's time), or -1. */
	public static double sinceEnd() {
		return end == null ? -1 : (System.nanoTime() - endAt) / 1e9;
	}

	/** Ticks left on what the round's clock shows, counted down since the server said. */
	public static double ticksLeft() {
		return round == null || round.left() < 0 ? -1 : Math.max(0, round.left() - (System.nanoTime() - roundAt) / 50_000_000.0);
	}

	/** Seconds since the round's phase changed (freeze, live, planted...). */
	public static double sincePhase() {
		return (System.nanoTime() - phaseAt) / 1e9;
	}

	private static long phaseAt;

	/** Buy time left (ticks). */
	public static double buyLeft() {
		return round == null || round.phase() == Match.OVER ? 0 : Math.max(0, round.buyLeft() - (System.nanoTime() - roundAt) / 50_000_000.0);
	}

	/** Freeze time: nobody moves. */
	public static boolean frozen() {
		return round != null && round.phase() == Match.FREEZE && ticksLeft() > 0;
	}

	/** The hostage being picked up, or null. */
	public static RetakesPickupPayload pickup() {
		return pickup;
	}

	private static void tick(Minecraft mc) {
		Screen s = mc.gui.screen();
		if (mc.player == null) {
			return;
		}
		// never over the death screen (you'd never respawn: the loading screen stayed up for good) nor Minecraft's own
		// loading: they wait for you to be back. An intro for the dead is dropped (it'd play late, over the round)
		boolean dead = !mc.player.isAlive() || s instanceof net.minecraft.client.gui.screens.DeathScreen || s instanceof dev.countercraft.client.death.CsDeathScreen;
		if (dead) {
			intro = null;
		} else if (s instanceof LevelLoadingScreen) {
			// (nothing opens now)
		} else if (intro != null) {
			mc.gui.setScreen(new TeamIntroScreen(intro));
			intro = null;
		} else if (loading != null) {
			if (s instanceof RetakesLoadingScreen l) {
				l.update(loading);
			} else {
				mc.gui.setScreen(new RetakesLoadingScreen(loading));
			}
			loading = null;
		} else if (setup != null) {
			if (s instanceof RetakesSetupScreen r) {
				r.update(setup);
			} else {
				mc.gui.setScreen(new RetakesSetupScreen(setup));
			}
			setup = null;
		} else if (s instanceof RetakesLoadingScreen && round != null && round.phase() != Match.LOADING) {
			mc.gui.setScreen(null); // the match is under way (picked up without an intro): no more loading
		}
		if (round == null) {
			return;
		}
		if (pendingAnnounce != null && !BombHud.announcing() && System.nanoTime() - pendingSince > 400_000_000L) {
			BombHud.announce(pendingAnnounce);
			pendingAnnounce = null;
		}
		outline(mc);
		// CS2's ten second warning, when the clock (not a bomb) is running out
		if (round.phase() == Match.LIVE && !tenSeconds && ticksLeft() <= 200 && ticksLeft() > 0) {
			tenSeconds = true;
			MusicKit.play("roundtenseccount", "snd_tensecondwarning_volume");
		}
	}

	/** E held this tick (BombHud): on a hostage in reach, picking it up (true; E does nothing else). */
	public static boolean holdHostage(Minecraft mc) {
		if (round == null || round.objective() != Match.HOSTAGE || round.phase() != Match.LIVE || mc.player == null || mc.player.isSpectator()) {
			holding = -1;
			return false;
		}
		Villager v = null;
		if (holding != -1 && mc.level.getEntity(holding) instanceof Villager h && h.getVehicle() == null
				&& mc.player.distanceTo(h) <= dev.countercraft.retakes.Hostages.REACH + 0.5) {
			v = h; // locked in, as a defuse is
		} else if (mc.hitResult instanceof net.minecraft.world.phys.EntityHitResult hit && hit.getEntity() instanceof Villager h
				&& h.getVehicle() == null && mc.player.distanceTo(h) <= dev.countercraft.retakes.Hostages.REACH) {
			v = h;
		}
		holding = v == null ? -1 : v.getId();
		if (v != null) {
			ClientPlayNetworking.send(new dev.countercraft.net.C4ActionPayload(dev.countercraft.net.C4ActionPayload.HOSTAGE, v.getId()));
		}
		return v != null;
	}

	/** E let go. */
	public static void letGo() {
		holding = -1;
	}

	/** A mark for the round's objective: on the compass (its letter) and over it in the world (with its name). */
	public record Mark(double x, double y, double z, String label, String name, int color) {
	}

	private static final int SITE = 0xFFFFD34D;
	private static final int BOMB = 0xFFE05050;
	private static final int HOSTAGE = 0xFFE5DA25;
	private static final int RESCUE = 0xFF7ED37E;

	/**
	 * The round's objective: the bomb site ("A", CS2's Retakes compass pip), the bomb once it's down; in a hostage round
	 * the hostages ("H", each one we can see, else where they're held) or, while you carry one, the rescue zone ("R").
	 */
	public static List<Mark> marks() {
		Minecraft mc = Minecraft.getInstance();
		if (round == null || mc.player == null || mc.level == null || round.phase() == Match.OVER) {
			return List.of();
		}
		var site = round.site();
		List<Mark> out = new ArrayList<>();
		if (round.objective() != Match.HOSTAGE) {
			dev.countercraft.gun.PlantedC4 bomb = bomb(mc);
			if (bomb != null) {
				out.add(new Mark(bomb.getX(), bomb.getY() + 0.6, bomb.getZ(), "C4", "THE BOMB", BOMB));
			} else {
				out.add(new Mark(site.getX() + 0.5, site.getY() + 1.6, site.getZ() + 0.5, "A", "BOMBSITE A", SITE));
			}
			return out;
		}
		if (mc.player.getPassengers().stream().anyMatch(e -> e instanceof Villager)) {
			var rescue = round.rescue();
			out.add(new Mark(rescue.getX() + 0.5, rescue.getY() + 1.6, rescue.getZ() + 0.5, "R", "RESCUE ZONE", RESCUE));
			return out;
		}
		for (var e : mc.level.entitiesForRendering()) {
			if (e instanceof Villager v && v.getVehicle() == null && v.distanceToSqr(site.getX(), site.getY(), site.getZ()) < 96 * 96) {
				out.add(new Mark(v.getX(), v.getY() + v.getBbHeight() + 0.4, v.getZ(), "H", "HOSTAGE", HOSTAGE));
			}
		}
		if (out.isEmpty()) {
			out.add(new Mark(site.getX() + 0.5, site.getY() + 1.6, site.getZ() + 0.5, "H", "HOSTAGES", HOSTAGE));
		}
		return out;
	}

	/** The round's bomb, planted (the nearest one this client knows of), or null. */
	private static dev.countercraft.gun.PlantedC4 bomb(Minecraft mc) {
		if (round.phase() != Match.PLANTED) {
			return null;
		}
		dev.countercraft.gun.PlantedC4 best = null;
		for (var e : mc.level.entitiesForRendering()) {
			if (e instanceof dev.countercraft.gun.PlantedC4 b && (best == null || b.distanceToSqr(mc.player) < best.distanceToSqr(mc.player))) {
				best = b;
			}
		}
		return best;
	}

	/** The player is in the bomb site (CS2 names the place: "Bombsite A"). */
	public static boolean inSite(Minecraft mc) {
		return round != null && round.objective() != Match.HOSTAGE && mc.player != null
				&& Match.siteBox(round.site()).contains(mc.player.position());
	}

	/** The bomb site's edge, dotted along its floor in the site's colour every half second (we're near enough to see it). */
	private static void outline(Minecraft mc) {
		if (round.objective() == Match.HOSTAGE || round.phase() == Match.OVER || mc.level.getGameTime() % 10 != 0) {
			return;
		}
		var site = round.site();
		if (mc.player.distanceToSqr(site.getX(), site.getY(), site.getZ()) > 64 * 64) {
			return;
		}
		var box = Match.siteBox(site);
		double y = site.getY() + 0.1;
		var dust = new net.minecraft.core.particles.DustParticleOptions(SITE & 0xFFFFFF, 1.0f);
		for (double x = box.minX + 0.5; x < box.maxX; x += 1) {
			mc.level.addParticle(dust, x, y, box.minZ, 0, 0, 0);
			mc.level.addParticle(dust, x, y, box.maxZ, 0, 0, 0);
		}
		for (double z = box.minZ + 0.5; z < box.maxZ; z += 1) {
			mc.level.addParticle(dust, box.minX, y, z, 0, 0, 0);
			mc.level.addParticle(dust, box.maxX, y, z, 0, 0, 0);
		}
	}

	// ---------------------------------------------------------------- freeze time's black and white

	/** The post effect for this frame (LocalPlayerPostMixin), or null. */
	public static Identifier grayEffect() {
		if (!frozen() || TeamIntroScreen.active()) {
			grayFrom = -1;
			return null;
		}
		long now = System.nanoTime();
		if (grayFrom < 0) {
			grayFrom = now; // (after the team intro: the colour comes back over what's left)
		}
		double span = Math.max(1, grayUntil - grayFrom);
		double gray = Math.max(0, Math.min(1, (grayUntil - now) / span));
		int step = (int) Math.ceil(gray * GRAY_STEPS);
		return step <= 0 ? null : dev.countercraft.CounterCraft.id("retakes_freeze_" + step);
	}
}
