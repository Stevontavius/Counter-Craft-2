package dev.countercraft.client.loadout;

import dev.countercraft.CounterCraft;
import dev.countercraft.net.TeamSelectPayload;
import dev.countercraft.team.TeamLock;
import dev.countercraft.team.Teams;
import java.util.ArrayList;
import java.util.List;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.player.Player;

/**
 * CS2's team select screen (panorama teamselectmenu): Terrorists on the left and Counter-Terrorists on the right, each a
 * card in its team's colour (logo, title, player count; hovering lights it up), under the menus' header with Cancel and
 * Auto-select (CsUi.header, as the buy menu and loadout have it). The music kit's choose-team track plays while it is
 * open ({@link MusicKit}).
 *
 * <p>Counter-Craft (hardcore co-op): a team is locked for {@link TeamLock#LOCK_DAYS} days once joined, so every pick
 * asks "are you sure?" first (in the team's colour), and a locked team can't be changed here. On the first spawn
 * ({@link #firstPick}) the player isn't in the world until they pick: Cancel leaves for the main menu.</p>
 */
public final class TeamSelectScreen extends Screen {
	private static final Identifier T_LOGO = CounterCraft.id("textures/gui/team/t_logo.png");
	private static final Identifier CT_LOGO = CounterCraft.id("textures/gui/team/ct_logo.png");
	private static final Identifier CANCEL = CounterCraft.id("textures/gui/icons/cancel.png");
	private static final Identifier AUTO = CounterCraft.id("textures/gui/icons/refresh.png");
	private static final String[] BUTTONS = {"CANCEL", "AUTO-SELECT"};
	private static final Identifier[] BUTTON_ICONS = {CANCEL, AUTO};
	/** CS2's team tints (the loadout's section colours): T gold, CT blue. */
	private static final int T_TINT = 0x8A6E12;
	private static final int CT_TINT = 0x1D5687;

	/** The first pick in a Counter-Craft world (the server holds the player until then). */
	private final boolean firstPick;
	/** The team waiting for "are you sure?", or null. */
	private String confirm;

	public TeamSelectScreen() {
		this(false);
	}

	public TeamSelectScreen(boolean firstPick) {
		super(Component.literal("Select Team"));
		this.firstPick = firstPick;
	}

	private boolean hardcore() {
		return minecraft != null && minecraft.level != null && minecraft.level.getLevelData().isHardcore();
	}

	/** Days until this player may change team (Counter-Craft; 0 = free to). */
	private int daysLeft() {
		if (firstPick || !hardcore() || minecraft.player == null || !minecraft.player.hasAttached(Teams.TEAM)) {
			return 0;
		}
		Long since = minecraft.player.getAttached(TeamLock.TEAM_DAY);
		long today = minecraft.level.getOverworldClockTime() / 24000L;
		return since == null ? 0 : (int) Math.max(0, since + TeamLock.LOCK_DAYS - today);
	}

	/** The team you're on now (null on the first pick, or without one). */
	private String current() {
		return firstPick || minecraft.player == null || !minecraft.player.hasAttached(Teams.TEAM) ? null : Teams.of(minecraft.player);
	}

	@Override
	public boolean shouldCloseOnEsc() {
		return !firstPick && confirm == null;
	}

	@Override
	public boolean keyPressed(net.minecraft.client.input.KeyEvent e) {
		if (confirm != null && e.isEscape()) {
			confirm = null; // back out of "are you sure?"
			return true;
		}
		if (confirm != null && e.isConfirmation()) {
			String team = confirm;
			confirm = null;
			send(team);
			return true;
		}
		return super.keyPressed(e);
	}

	@Override
	public boolean isPauseScreen() {
		return true; // singleplayer: the world waits while you pick (or cancel)
	}

	@Override
	public void extractBackground(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
		// the backdrop is drawn below
	}

	/** UI scale: CS2's 1080 px layout by height, or by width on narrow screens so both cards fit. */
	private float k() {
		return Math.min(CsUi.k(height), width / 1500f);
	}

	private int uiH() {
		return Math.round(k() * 1080f);
	}

	private float[][] buttons() {
		return CsUi.headerButtons(BUTTONS, BUTTON_ICONS, width, k(), uiH());
	}

	/** Team card (0 T, 1 CT): x, y, w, h. */
	private float[] card(int side) {
		float k = k();
		float w = 620 * k;
		float gap = 40 * k;
		float x = width / 2f + (side == 0 ? -gap / 2 - w : gap / 2);
		float top = Math.max(150 * k, (height - 700 * k) / 2 + 40 * k);
		return new float[] {x, top, w, Math.min(700 * k, height - top - 40 * k)};
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
		float k = k();
		int uiH = uiH();
		CsUi.backdrop(g, width, height);
		CsUi.header(g, "SELECT TEAM", width, k, uiH);
		List<List<String>> names = List.of(new ArrayList<>(), new ArrayList<>());
		if (minecraft.level != null) {
			for (Player p : minecraft.level.players()) {
				names.get(Teams.CT.equals(Teams.of(p)) ? 1 : 0).add(p.getName().getString() + (p == minecraft.player ? " (you)" : ""));
			}
		}
		int locked = daysLeft();
		String current = current();
		for (int side = 0; side < 2; side++) {
			teamCard(g, side, names.get(side), locked, current, mouseX, mouseY);
		}
		if (hardcore()) {
			String note = locked > 0 ? "Your team is locked for " + locked + (locked == 1 ? " more day" : " more days")
					: "Counter-Craft: once you join a team you can't change it for " + TeamLock.LOCK_DAYS + " days";
			CsUi.text(g, note, width / 2f, 88 * k, 18, uiH, locked > 0 ? 0xFFE05050 : 0xFFBFBFBF, 0);
			if (firstPick) {
				CsUi.text(g, "Your run starts when you join a team", width / 2f, 114 * k, 14, uiH, 0xFF8A8A8A, 0);
			}
		}
		float[][] b = buttons();
		for (int i = 0; i < b.length; i++) {
			boolean hover = confirm == null && CsUi.inside(mouseX, mouseY, b[i][0], b[i][1], b[i][2], b[i][3]);
			CsUi.button(g, b[i], BUTTON_ICONS[i], BUTTONS[i], CsUi.hover("teamsel:" + i, hover), 0xFFFFFF, false, true, k, uiH);
		}
		if (confirm != null) {
			confirmPopup(g, mouseX, mouseY);
		}
		super.extractRenderState(g, mouseX, mouseY, delta);
	}

	/** A team's card: its colour fading down, the logo, title, players (count and names), and the join bar along the bottom. */
	private void teamCard(GuiGraphicsExtractor g, int side, List<String> names, int locked, String current, int mouseX, int mouseY) {
		float k = k();
		int uiH = uiH();
		String team = side == 0 ? Teams.T : Teams.CT;
		int color = side == 0 ? CsUi.T_COLOR : CsUi.CT_COLOR;
		int tint = side == 0 ? T_TINT : CT_TINT;
		boolean mine = team.equals(current);
		boolean closed = locked > 0 && !mine; // Counter-Craft: locked on the other team
		float[] c = card(side);
		int x0 = Math.round(c[0]), y0 = Math.round(c[1]), x1 = Math.round(c[0] + c[2]), y1 = Math.round(c[1] + c[3]);
		boolean hover = confirm == null && !closed && CsUi.inside(mouseX, mouseY, c[0], c[1], c[2], c[3]);
		float hv = CsUi.hover("teamcard:" + side, hover);
		g.fillGradient(x0, y0, x1, y1, Math.round(0x58 + 0x30 * hv) << 24 | tint, Math.round(0x10 + 0x14 * hv) << 24 | tint);
		g.outline(x0, y0, x1 - x0, y1 - y0, Math.round(0x1E + 0x50 * hv) << 24 | color & 0xFFFFFF);
		g.fill(x0, y0, x1, y0 + Math.max(2, Math.round(4 * k)), Math.round(0x90 + 0x6F * hv) << 24 | color & 0xFFFFFF);
		float cx = c[0] + c[2] / 2;
		// the logo, grey until hovered (CS2), a little larger when it is
		float logo = 240 * k * (1f + 0.05f * hv);
		int grey = Math.round(0xA0 + 0x5F * hv);
		float ly = c[1] + 80 * k + (240 * k - logo) / 2;
		CsUi.image(g, side == 0 ? T_LOGO : CT_LOGO, cx - logo / 2, ly, logo, logo, 256, 256, 0xFF000000 | grey << 16 | grey << 8 | grey);
		String title = side == 0 ? "TERRORISTS" : "COUNTER-TERRORISTS";
		CsUi.text(g, title, cx, c[1] + 370 * k, CsUi.fitSize(title, c[2] - 48 * k, 44, uiH), uiH, color, 0);
		int players = names.size();
		CsUi.text(g, players + (players == 1 ? " PLAYER" : " PLAYERS"), cx, c[1] + 432 * k, 18, uiH, 0xFFBFBFBF, 0);
		// who's on it (as many as fit above the join bar)
		float bh = 64 * k;
		float ny = c[1] + 476 * k;
		int fit = Math.max(1, (int) ((c[3] - bh - 476 * k - 12 * k) / (26 * k)));
		for (int i = 0; i < Math.min(players, fit); i++) {
			String n = i == fit - 1 && players > fit ? "+" + (players - fit + 1) + " more" : names.get(i);
			CsUi.text(g, CsUi.fit(n, c[2] - 48 * k, 16, uiH), cx, ny + i * 26 * k, 16, uiH, n.endsWith(" (you)") ? 0xFFFFFFFF : 0xFF9A9A9A, 0);
		}
		// the join bar: lights up in the team's colour on hover
		int by = Math.round(c[1] + c[3] - bh);
		String label = closed ? "LOCKED FOR " + locked + (locked == 1 ? " DAY" : " DAYS") : mine ? "YOUR TEAM" : "JOIN";
		g.fill(x0, by, x1, y1, Math.round(0x20 + 0xDF * hv) << 24 | color & 0xFFFFFF);
		CsUi.text(g, label, cx, by + (bh - 18 * k) / 2, 22, uiH, hv > 0.5f ? 0xFF000000 : closed ? 0xFF8A8A8A : color, 0, hv <= 0.5f);
		if (closed) {
			g.fill(x0, y0, x1, by, 0x8C000000);
		}
	}

	/** "Are you sure?" box: x, y, w, h; and its two buttons (join, back). */
	private float[] popup() {
		float k = k();
		float w = 760 * k;
		float h = 280 * k;
		return new float[] {(width - w) / 2, (height - h) / 2, w, h};
	}

	private float[] popupButton(int i) {
		float k = k();
		float[] p = popup();
		float bw = 220 * k;
		float bh = 44 * k;
		float gap = 20 * k;
		float x = p[0] + p[2] / 2 + (i == 0 ? -bw - gap / 2 : gap / 2);
		return new float[] {x, p[1] + p[3] - bh - 28 * k, bw, bh};
	}

	private void confirmPopup(GuiGraphicsExtractor g, int mouseX, int mouseY) {
		float k = k();
		int uiH = uiH();
		int color = Teams.CT.equals(confirm) ? CsUi.CT_COLOR : CsUi.T_COLOR;
		g.fill(0, 0, width, height, 0xA0000000);
		float[] p = popup();
		g.fill(Math.round(p[0]), Math.round(p[1]), Math.round(p[0] + p[2]), Math.round(p[1] + p[3]), 0xF5181A1D);
		g.outline(Math.round(p[0]), Math.round(p[1]), Math.round(p[2]), Math.round(p[3]), 0x30FFFFFF);
		g.fill(Math.round(p[0]), Math.round(p[1]), Math.round(p[0] + p[2]), Math.round(p[1] + Math.max(2, 4 * k)), color);
		String name = Teams.CT.equals(confirm) ? "COUNTER-TERRORISTS" : "TERRORISTS";
		CsUi.text(g, "JOIN THE " + name + "?", p[0] + p[2] / 2, p[1] + 36 * k, 30, uiH, color, 0);
		CsUi.text(g, "You won't be able to change teams until " + TeamLock.LOCK_DAYS + " days have passed.", p[0] + p[2] / 2, p[1] + 104 * k, 18, uiH,
				0xFFD0D0D0, 0);
		String[] labels = {"JOIN", "BACK"};
		for (int i = 0; i < 2; i++) {
			float[] b = popupButton(i);
			boolean hover = CsUi.inside(mouseX, mouseY, b[0], b[1], b[2], b[3]);
			CsUi.button(g, b, null, labels[i], CsUi.hover("teamsel:popup" + i, hover), color, i == 0, true, k, uiH);
		}
	}

	@Override
	public boolean mouseClicked(MouseButtonEvent e, boolean doubleClick) {
		if (e.button() != com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_LEFT) {
			return super.mouseClicked(e, doubleClick);
		}
		if (confirm != null) {
			float[] yes = popupButton(0);
			float[] no = popupButton(1);
			if (CsUi.inside(e.x(), e.y(), yes[0], yes[1], yes[2], yes[3])) {
				String team = confirm;
				confirm = null;
				send(team);
			} else if (CsUi.inside(e.x(), e.y(), no[0], no[1], no[2], no[3])) {
				confirm = null;
			}
			return true; // the popup takes every click
		}
		float[][] b = buttons();
		if (CsUi.inside(e.x(), e.y(), b[0][0], b[0][1], b[0][2], b[0][3])) {
			if (firstPick) {
				exitToTitle(); // no team, no run: back to the main menu, asked again on the next visit
			} else {
				onClose();
			}
			return true;
		}
		if (CsUi.inside(e.x(), e.y(), b[1][0], b[1][1], b[1][2], b[1][3])) {
			join(autoTeam());
			return true;
		}
		for (int side = 0; side < 2; side++) {
			float[] c = card(side);
			if (CsUi.inside(e.x(), e.y(), c[0], c[1], c[2], c[3])) {
				join(side == 0 ? Teams.T : Teams.CT);
				return true;
			}
		}
		return super.mouseClicked(e, doubleClick);
	}

	/** CS2 auto-select: the team with fewer players (T on a tie). */
	private String autoTeam() {
		int t = 0;
		int ct = 0;
		if (minecraft.level != null) {
			for (Player p : minecraft.level.players()) {
				if (Teams.CT.equals(Teams.of(p))) {
					ct++;
				} else {
					t++;
				}
			}
			if (minecraft.player != null) {
				// don't count yourself
				if (Teams.CT.equals(Teams.of(minecraft.player))) {
					ct--;
				} else {
					t--;
				}
			}
		}
		return ct < t ? Teams.CT : Teams.T;
	}

	private void join(String team) {
		if (hardcore()) {
			if (daysLeft() > 0) {
				return; // locked: the note at the top says for how long
			}
			confirm = team; // Counter-Craft: are you sure?
			return;
		}
		send(team);
	}

	private void send(String team) {
		ClientPlayNetworking.send(new TeamSelectPayload(team));
		onClose();
	}

	/** Leave the world for the title screen (as the death screen's Main Menu does). */
	private void exitToTitle() {
		if (minecraft.level != null) {
			minecraft.level.disconnect(net.minecraft.client.multiplayer.ClientLevel.DEFAULT_QUIT_MESSAGE);
		}
		minecraft.disconnectWithSavingScreen();
		minecraft.gui.setScreen(new net.minecraft.client.gui.screens.TitleScreen());
	}

	@Override
	public void removed() {
		// the choose-team track belongs to this screen
		Minecraft.getInstance().getMusicManager().stopPlaying();
		super.removed();
	}
}
