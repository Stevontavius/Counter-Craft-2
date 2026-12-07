package dev.countercraft.client.retakes;

import dev.countercraft.CounterCraft;
import dev.countercraft.client.hud.VitalsHud;
import dev.countercraft.client.loadout.CsUi;
import dev.countercraft.net.RetakesSetupPayload;
import dev.countercraft.net.RetakesVotePayload;
import dev.countercraft.retakes.Retakes;
import dev.countercraft.team.Teams;
import java.util.ArrayList;
import java.util.List;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * Minecraft Retakes' setup, in the CS2 menus' style (the team select screen's cards and buttons): a card for each of
 * Minecraft's dimensions, with its team (Terrorists or Counter-Terrorists) and whether the run starts there. Single
 * player: you choose, then Start (the world waits meanwhile). Multiplayer: everyone votes, with the tally on each
 * choice, until all are ready or the time's up. Teams can't be changed once it's over. Leave goes back to the main menu
 * (you're asked again next time). The music kit's choose-team track plays.
 */
public final class RetakesSetupScreen extends Screen {
	private static final Identifier T_LOGO = CounterCraft.id("textures/gui/team/t_logo.png");
	private static final Identifier CT_LOGO = CounterCraft.id("textures/gui/team/ct_logo.png");
	private static final Identifier CANCEL = CounterCraft.id("textures/gui/icons/cancel.png");
	private static final String[] BUTTONS = {"LEAVE"};
	private static final Identifier[] BUTTON_ICONS = {CANCEL};
	private static final ItemStack[] ICONS = {new ItemStack(Items.GRASS_BLOCK), new ItemStack(Items.NETHERRACK), new ItemStack(Items.END_STONE)};
	/** Each dimension's colour (ours): grass, netherrack, end stone. */
	static final int[] COLORS = {0xFF6FB13A, 0xFFC2412F, 0xFFD9CF8F};

	private RetakesSetupPayload state;
	private final String[] teams = new String[Retakes.DIMENSIONS.size()];
	private int start = -1;
	private boolean ready;

	RetakesSetupScreen(RetakesSetupPayload state) {
		super(Component.literal("Minecraft Retakes"));
		this.state = state;
		if (!state.vote()) {
			// single player: everything starts chosen (Terrorists, the Overworld); change what you like, then Start
			java.util.Arrays.fill(teams, Teams.T);
			start = 0;
		}
	}

	void update(RetakesSetupPayload state) {
		this.state = state;
	}

	@Override
	public boolean isPauseScreen() {
		return !state.vote() && !ready; // single player: the world waits while you choose
	}

	@Override
	public boolean shouldCloseOnEsc() {
		return false;
	}

	@Override
	public void extractBackground(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
		// the backdrop is drawn below
	}

	private float k() {
		return Math.min(CsUi.k(height), width / 1500f);
	}

	private int uiH() {
		return Math.round(k() * 1080f);
	}

	private float[][] buttons() {
		return CsUi.headerButtons(BUTTONS, BUTTON_ICONS, width, k(), uiH());
	}

	/** Dimension card d: x, y, w, h. */
	private float[] card(int d) {
		float k = k();
		float w = 420 * k;
		float gap = 30 * k;
		float x = width / 2f - (3 * w + 2 * gap) / 2 + d * (w + gap);
		float top = Math.max(140 * k, (height - 640 * k) / 2);
		return new float[] {x, top, w, Math.min(560 * k, height - top - 130 * k)};
	}

	/** Card d's team button (0 T, 1 CT). */
	private float[] teamButton(int d, int side) {
		float k = k();
		float[] c = card(d);
		float w = (c[2] - 60 * k) / 2;
		return new float[] {c[0] + 20 * k + side * (w + 20 * k), c[1] + 200 * k, w, Math.min(230 * k, c[3] - 300 * k)};
	}

	private float[] startButton(int d) {
		float k = k();
		float[] c = card(d);
		return new float[] {c[0] + 20 * k, c[1] + c[3] - 70 * k, c[2] - 40 * k, 50 * k};
	}

	private float[] goButton() {
		float k = k();
		float w = 320 * k;
		float[] c = card(0);
		return new float[] {(width - w) / 2, c[1] + c[3] + 30 * k, w, 56 * k};
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
		float k = k();
		int uiH = uiH();
		CsUi.backdrop(g, width, height);
		CsUi.header(g, "MINECRAFT RETAKES", width, k, uiH);
		String note = state.vote()
				? "Vote for each dimension's team and where the run starts. " + (state.seconds() >= 0 ? state.seconds() + " s left. " : "")
						+ state.ready() + " of " + state.players() + " ready."
				: "Choose each dimension's team and where your run starts.";
		CsUi.text(g, note, width / 2f, 84 * k, 18, uiH, 0xFFBFBFBF, 0);
		CsUi.text(g, "Everyone plays the same side in a dimension. Teams can't be changed once the run starts.", width / 2f, 110 * k, 14, uiH,
				0xFF8A8A8A, 0);
		boolean open = !ready || state.vote();
		for (int d = 0; d < Retakes.DIMENSIONS.size(); d++) {
			dimensionCard(g, d, open, mouseX, mouseY);
		}
		float[] go = goButton();
		boolean hover = open && CsUi.inside(mouseX, mouseY, go[0], go[1], go[2], go[3]);
		String label = state.vote() ? ready ? "READY - WAITING" : "READY" : ready ? "STARTING..." : "START";
		CsUi.button(g, go, null, label, CsUi.hover("retakes:go", hover), 0xFFFFFF, !ready, open, k, uiH);
		float[][] b = buttons();
		CsUi.button(g, b[0], BUTTON_ICONS[0], BUTTONS[0], CsUi.hover("retakes:leave", CsUi.inside(mouseX, mouseY, b[0][0], b[0][1], b[0][2], b[0][3])),
				0xFFFFFF, false, true, k, uiH);
		super.extractRenderState(g, mouseX, mouseY, delta);
	}

	private void dimensionCard(GuiGraphicsExtractor g, int d, boolean open, int mouseX, int mouseY) {
		float k = k();
		int uiH = uiH();
		float[] c = card(d);
		int color = COLORS[d];
		int x0 = Math.round(c[0]), y0 = Math.round(c[1]), x1 = Math.round(c[0] + c[2]), y1 = Math.round(c[1] + c[3]);
		g.fillGradient(x0, y0, x1, y1, 0x40000000 | color & 0xFFFFFF, 0x0C000000 | color & 0xFFFFFF);
		g.outline(x0, y0, x1 - x0, y1 - y0, 0x30000000 | color & 0xFFFFFF);
		g.fill(x0, y0, x1, y0 + Math.max(2, Math.round(4 * k)), color);
		float cx = c[0] + c[2] / 2;
		VitalsHud.item(g, ICONS[d], cx - 40 * k, c[1] + 30 * k, 80 * k, 1f);
		String name = Retakes.dimName(Retakes.DIMENSIONS.get(d)).toUpperCase(java.util.Locale.ROOT);
		CsUi.text(g, name, cx, c[1] + 132 * k, CsUi.fitSize(name, c[2] - 40 * k, 34, uiH), uiH, 0xFFFFFFFF, 0);
		for (int side = 0; side < 2; side++) {
			String team = side == 0 ? Teams.T : Teams.CT;
			int tc = side == 0 ? CsUi.T_COLOR : CsUi.CT_COLOR;
			float[] b = teamButton(d, side);
			boolean mine = team.equals(teams[d]);
			boolean hover = open && CsUi.inside(mouseX, mouseY, b[0], b[1], b[2], b[3]);
			float hv = CsUi.hover("retakes:team" + d + side, hover);
			CsUi.card(g, b[0], b[1], b[2], b[3], hv, tc, mine);
			if (mine) {
				g.fill(Math.round(b[0]), Math.round(b[1]), Math.round(b[0] + b[2]), Math.round(b[1] + b[3]), 0x30000000 | tc & 0xFFFFFF);
			}
			float logo = Math.min(110 * k, b[3] - 80 * k);
			int grey = mine ? 0xFF : Math.round(0x90 + 0x50 * hv);
			CsUi.image(g, side == 0 ? T_LOGO : CT_LOGO, b[0] + (b[2] - logo) / 2, b[1] + 16 * k, logo, logo, 256, 256,
					0xFF000000 | grey << 16 | grey << 8 | grey);
			String title = side == 0 ? "TERRORISTS" : "COUNTER-TERRORISTS";
			CsUi.text(g, title, b[0] + b[2] / 2, b[1] + 24 * k + logo, CsUi.fitSize(title, b[2] - 16 * k, 18, uiH), uiH, mine ? tc : 0xFFBFBFBF, 0);
			if (state.vote()) {
				int votes = state.tally().get(d * 2 + side);
				CsUi.text(g, votes + (votes == 1 ? " VOTE" : " VOTES"), b[0] + b[2] / 2, b[1] + 50 * k + logo, 14, uiH, 0xFF9A9A9A, 0);
			}
		}
		float[] s = startButton(d);
		boolean here = start == d;
		boolean hover = open && CsUi.inside(mouseX, mouseY, s[0], s[1], s[2], s[3]);
		String label = here ? "THE RUN STARTS HERE" : "START HERE";
		if (state.vote()) {
			int votes = state.tally().get(Retakes.DIMENSIONS.size() * 2 + d);
			label += " (" + votes + ")";
		}
		CsUi.button(g, s, null, label, CsUi.hover("retakes:start" + d, hover), color, here, open, k, uiH);
	}

	@Override
	public boolean mouseClicked(MouseButtonEvent e, boolean doubleClick) {
		if (e.button() != com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_LEFT) {
			return super.mouseClicked(e, doubleClick);
		}
		float[][] b = buttons();
		if (CsUi.inside(e.x(), e.y(), b[0][0], b[0][1], b[0][2], b[0][3])) {
			leave();
			return true;
		}
		if (ready && !state.vote()) {
			return true; // starting: nothing more to change
		}
		boolean changed = false;
		for (int d = 0; d < Retakes.DIMENSIONS.size(); d++) {
			for (int side = 0; side < 2; side++) {
				float[] t = teamButton(d, side);
				if (CsUi.inside(e.x(), e.y(), t[0], t[1], t[2], t[3])) {
					teams[d] = side == 0 ? Teams.T : Teams.CT;
					changed = true;
				}
			}
			float[] s = startButton(d);
			if (CsUi.inside(e.x(), e.y(), s[0], s[1], s[2], s[3])) {
				start = d;
				changed = true;
			}
		}
		float[] go = goButton();
		if (CsUi.inside(e.x(), e.y(), go[0], go[1], go[2], go[3])) {
			ready = !state.vote() || !ready;
			changed = true;
		}
		if (changed) {
			click();
			if (state.vote() || ready) {
				send();
			}
		}
		return true;
	}

	private void click() {
		minecraft.getSoundManager().play(net.minecraft.client.resources.sounds.SimpleSoundInstance.forUI(net.minecraft.sounds.SoundEvents.UI_BUTTON_CLICK, 1f));
	}

	private void send() {
		List<String> t = new ArrayList<>();
		for (String team : teams) {
			t.add(team == null ? "" : team);
		}
		ClientPlayNetworking.send(new RetakesVotePayload(t, start, ready));
	}

	/** Leave the world for the title screen (as the team select screen's Cancel does on a first pick). */
	private void leave() {
		if (minecraft.level != null) {
			minecraft.level.disconnect(net.minecraft.client.multiplayer.ClientLevel.DEFAULT_QUIT_MESSAGE);
		}
		minecraft.disconnectWithSavingScreen();
		minecraft.gui.setScreen(new net.minecraft.client.gui.screens.TitleScreen());
	}

	@Override
	public void removed() {
		// the choose-team track belongs to this screen
		minecraft.getMusicManager().stopPlaying();
		super.removed();
	}
}
