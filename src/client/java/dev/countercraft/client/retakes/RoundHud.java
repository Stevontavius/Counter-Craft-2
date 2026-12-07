package dev.countercraft.client.retakes;

import dev.countercraft.client.hud.CompassHud;
import dev.countercraft.client.hud.WinPanel;
import dev.countercraft.client.loadout.CsUi;
import dev.countercraft.net.RetakesRoundEndPayload;
import dev.countercraft.net.RetakesRoundPayload;
import dev.countercraft.retakes.Match;
import dev.countercraft.team.Teams;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;

/**
 * A Minecraft Retakes match at the top of the screen, under the compass, as CS2's top bar: the round's clock (freeze
 * time's countdown, then the round's; the bomb once it's down) between the two sides' round wins, yours in your team's
 * colour, the mobs' in the other's, and under it the round and how many wins take the dimension, then the round's
 * objective ("Retake Site A!") and "BOMBSITE A" while you're in it; the objective over it in the world. When a round is
 * decided, CS2's round end banner ({@link WinPanel}): "COUNTER-TERRORISTS WIN" or "TERRORISTS WIN" in the winners'
 * colours, the way it was won (CS2's winpanel_end lines) along its bottom. Sizes in 1080p px; Minecraft's font.
 */
public final class RoundHud {
	/** The banner stays this long (s; the round restarts at Match.RESTART_TICKS), fading out over the last half second. */
	private static final double BANNER_SECONDS = 6.5;

	private RoundHud() {
	}

	public static void draw(GuiGraphicsExtractor g) {
		Minecraft mc = Minecraft.getInstance();
		RetakesRoundPayload r = RetakesClient.round();
		if (r == null || mc.player == null || TeamIntroScreen.active()) {
			return;
		}
		int w = g.guiWidth();
		int h = g.guiHeight();
		float k = CsUi.k(h);
		float top = CompassHud.height() + 6 * k;
		float cx = w / 2f;
		boolean ct = Teams.CT.equals(r.team());
		int mine = ct ? CsUi.CT_COLOR : CsUi.T_COLOR;
		int theirs = ct ? CsUi.T_COLOR : CsUi.CT_COLOR;
		float clockW = 96 * k;
		float scoreW = 44 * k;
		float bh = 36 * k;
		// the clock
		g.fill((int) (cx - clockW / 2), (int) top, (int) (cx + clockW / 2), (int) (top + bh), 0xB0000000);
		double left = RetakesClient.ticksLeft();
		if (r.phase() == Match.PLANTED) {
			float is = 26 * k;
			if (CsUi.iconSize("weapon_c4") != null) {
				CsUi.iconIn(g, "weapon_c4", cx - is / 2, top + (bh - is) / 2, is, is, 1f, 0xFFE05050);
			} else {
				CsUi.text(g, "C4", cx, top + 7 * k, 22, h, 0xFFE05050, 0);
			}
		} else if (left >= 0 && r.phase() != Match.OVER) {
			int s = (int) Math.ceil(left / 20.0);
			int color = r.phase() == Match.FREEZE ? 0xFFBFBFBF : s <= 10 ? 0xFFE05050 : 0xFFFFFFFF;
			CsUi.text(g, String.format("%d:%02d", s / 60, s % 60), cx, top + 6 * k, 24, h, color, 0);
		}
		// the two sides' wins
		score(g, cx - clockW / 2 - scoreW, top, scoreW, bh, r.wins(), mine, h, k);
		score(g, cx + clockW / 2, top, scoreW, bh, r.losses(), theirs, h, k);
		String under = "ROUND " + Math.max(1, r.round()) + "  ·  FIRST TO " + r.toWin();
		if (RetakesClient.buyLeft() > 0 && r.phase() != Match.OVER) {
			int b = (int) Math.ceil(RetakesClient.buyLeft() / 20.0);
			under += String.format("  ·  BUY TIME %d:%02d", b / 60, b % 60);
		}
		CsUi.text(g, under, cx, top + bh + 4 * k, 12, h, 0xFFBFBFBF, 0);
		// what to do (the round's start, CS2's Retakes "Retake Site A!"), and where you are when it's the site
		float y = top + bh + 22 * k;
		for (String[] line : lines(mc, r)) {
			CsUi.text(g, line[0], cx, y, 18, h, (int) Long.parseLong(line[1], 16), 0);
			y += 24 * k;
		}
		markers(g, mc, w, h, k);
		banner(g, w, h);
	}

	/**
	 * The lines under the round's bar (text, ARGB in hex): its objective through freeze time and the first seconds of the
	 * round (and while you carry a hostage, CS2's hint), "BOMBSITE A" while you're in it.
	 */
	private static java.util.List<String[]> lines(Minecraft mc, RetakesRoundPayload r) {
		java.util.List<String[]> out = new java.util.ArrayList<>();
		if (r.phase() == Match.OVER) {
			return out;
		}
		boolean carrying = mc.player.getPassengers().stream().anyMatch(e -> e instanceof net.minecraft.world.entity.npc.villager.Villager);
		if (carrying) {
			out.add(new String[] {"Carry the hostage to the rescue point", "FF7ED37E"}); // CS2's hint
		} else if (r.phase() == Match.FREEZE || RetakesClient.sincePhase() < OBJECTIVE_SECONDS
				&& (r.phase() == Match.LIVE || r.objective() == Match.RETAKE && r.phase() == Match.PLANTED)) {
			String what = switch (r.objective()) {
				case Match.RETAKE -> "Retake Site A!"; // CS2's GameUI_Retake_RetakeA
				case Match.HOSTAGE -> "Rescue a hostage";
				default -> "Plant the bomb at Bombsite A";
			};
			out.add(new String[] {what, "FFFFD34D"});
		}
		if (RetakesClient.inSite(mc)) {
			out.add(new String[] {"BOMBSITE A", "FFFFD34D"}); // CS2's place name (BombsiteA)
		}
		return out;
	}

	/** How long the objective stays up once the round's live (s). */
	private static final double OBJECTIVE_SECONDS = 5;

	/**
	 * The objective over it in the world (through walls): a tag with its letter in its colour, its name when you look its
	 * way or are near, and how far. Not the site's while you're in it.
	 */
	private static void markers(GuiGraphicsExtractor g, Minecraft mc, int w, int h, float k) {
		var eye = mc.gameRenderer.mainCamera().position();
		var fw = mc.gameRenderer.mainCamera().forwardVector();
		boolean inSite = RetakesClient.inSite(mc);
		for (RetakesClient.Mark m : RetakesClient.marks()) {
			if (inSite && m.label().equals("A")) {
				continue;
			}
			var at = new net.minecraft.world.phys.Vec3(m.x(), m.y(), m.z());
			float[] s = dev.countercraft.client.radio.Pings.toScreen(at, w, h);
			if (s == null) {
				continue;
			}
			var rel = at.subtract(eye);
			double dist = rel.length();
			double cos = dist < 1e-6 ? 1 : (rel.x * fw.x() + rel.y * fw.y() + rel.z * fw.z()) / dist;
			float b = 44 * k;
			float x0 = s[0] - b / 2;
			float y0 = s[1] - b / 2;
			int col = m.color();
			g.fill((int) x0 - 1, (int) y0 - 1, (int) (x0 + b) + 1, (int) (y0 + b) + 1, 0xC0000000);
			g.fill((int) x0, (int) y0, (int) (x0 + b), (int) (y0 + b), 0x90000000);
			g.fill((int) x0, (int) (y0 + b - 3 * k), (int) (x0 + b), (int) (y0 + b), col);
			CsUi.text(g, m.label(), s[0], y0 + 5 * k, m.label().length() > 1 ? 22 : 34, h, col, 0);
			float ty = y0 + b + 3 * k;
			if (dist < 24 || cos > Math.cos(Math.toRadians(12))) {
				CsUi.text(g, m.name(), s[0], ty, 18, h, col, 0);
				ty += 21 * k;
			}
			CsUi.text(g, Math.round(dist) + " m", s[0], ty, 14, h, 0xFFBFC4CA, 0);
		}
	}

	/** Where the round's bar ends (GUI units, its line under the clock included; 0 when it isn't shown): what sits below. */
	public static float bottom(int h) {
		if (RetakesClient.round() == null || TeamIntroScreen.active()) {
			return 0;
		}
		float k = CsUi.k(h);
		Minecraft mc = Minecraft.getInstance();
		int lines = mc.player == null ? 0 : lines(mc, RetakesClient.round()).size();
		return CompassHud.height() + (6 + 36 + 4 + 16 + 24 * lines) * k;
	}

	private static void score(GuiGraphicsExtractor g, float x, float y, float bw, float bh, int n, int color, int h, float k) {
		g.fill((int) x, (int) y, (int) (x + bw), (int) (y + bh), 0xB0000000);
		g.fill((int) x, (int) (y + bh - 3 * k), (int) (x + bw), (int) (y + bh), color);
		CsUi.text(g, Integer.toString(n), x + bw / 2, y + 6 * k, 24, h, color, 0);
	}

	/** CS2's round end banner, for the round just decided. */
	private static void banner(GuiGraphicsExtractor g, int w, int h) {
		RetakesRoundEndPayload e = RetakesClient.end();
		double t = RetakesClient.sinceEnd();
		if (e == null || t < 0 || t > BANNER_SECONDS) {
			return;
		}
		boolean ct = Teams.CT.equals(e.winner());
		String title = ct ? "COUNTER-TERRORISTS WIN" : "TERRORISTS WIN"; // winpanel_ct_win / winpanel_t_win
		float alpha = (float) Math.min(1, (BANNER_SECONDS - t) / 0.5);
		WinPanel.draw(g, w, h, t, title, how(e), ct ? CsUi.CT_COLOR : CsUi.T_COLOR, WinPanel.fill(e.winner()), alpha);
	}

	/** CS2's winpanel_end line for how it was won. */
	private static String how(RetakesRoundEndPayload e) {
		return switch (e.reason()) {
			case Match.BOMBED -> "Bomb detonated";
			case Match.DEFUSED -> "Bomb defused";
			case Match.RESCUED -> "Hostage extracted";
			case Match.ELIMINATED -> Teams.CT.equals(e.winner()) ? "Terrorists eliminated" : "CTs eliminated";
			default -> Teams.CT.equals(e.winner()) ? "Bombing failed" : "Hostage Rescue failed";
		};
	}
}
