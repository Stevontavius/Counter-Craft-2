package dev.countercraft.client.retakes;

import dev.countercraft.CounterCraft;
import dev.countercraft.client.hud.VitalsHud;
import dev.countercraft.client.loadout.CsUi;
import dev.countercraft.net.RetakesLoadingPayload;
import dev.countercraft.retakes.Retakes;
import dev.countercraft.team.Teams;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * Minecraft Retakes' loading screen while a dimension's match is got ready (the server finds its structure, copies it
 * for the rounds and looks for a flat, open place outside it for the team's spawn and intro): laid out as CS2's loading
 * screen is, the mode and the map (here the dimension) at the bottom left over a backdrop in the dimension's colour,
 * and the bar along the bottom with how far it's got. It gives way to the intro.
 */
public final class RetakesLoadingScreen extends Screen {
	private static final Identifier T_LOGO = CounterCraft.id("textures/gui/team/t_logo.png");
	private static final Identifier CT_LOGO = CounterCraft.id("textures/gui/team/ct_logo.png");
	private static final ItemStack[] ICONS = {new ItemStack(Items.GRASS_BLOCK), new ItemStack(Items.NETHERRACK), new ItemStack(Items.END_STONE)};

	private RetakesLoadingPayload state;
	/** The bar eases toward the search's progress. */
	private float shown;
	private long last;

	RetakesLoadingScreen(RetakesLoadingPayload state) {
		super(Component.literal("Loading the match"));
		this.state = state;
	}

	void update(RetakesLoadingPayload state) {
		this.state = state;
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}

	@Override
	public boolean shouldCloseOnEsc() {
		return false;
	}

	private int dim() {
		for (int d = 0; d < Retakes.DIMENSIONS.size(); d++) {
			if (Retakes.DIMENSIONS.get(d).identifier().toString().equals(state.dim())) {
				return d;
			}
		}
		return 0;
	}

	@Override
	public void extractBackground(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
		// drawn below
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
		float k = CsUi.k(height);
		int d = dim();
		int color = RetakesSetupScreen.COLORS[d] & 0xFFFFFF;
		int dark = (color >> 16 & 0xFF) / 4 << 16 | (color >> 8 & 0xFF) / 4 << 8 | (color & 0xFF) / 4;
		g.fill(0, 0, width, height, 0xFF060708);
		g.fillGradient(0, 0, width, height, 0xFF000000 | dark, 0xFF060708);
		g.fillGradient(0, height / 2, width, height, 0x00000000, 0xC0000000);
		// bottom left: the mode, the dimension, the team
		boolean ct = Teams.CT.equals(state.team());
		int tc = ct ? CsUi.CT_COLOR : CsUi.T_COLOR;
		float x = 80 * k;
		float y = height - 300 * k;
		CsUi.text(g, "MINECRAFT RETAKES", x, y, 20, height, 0xFFBFBFBF, -1);
		String name = Retakes.dimName(Retakes.DIMENSIONS.get(d)).toUpperCase(java.util.Locale.ROOT);
		VitalsHud.item(g, ICONS[d], x, y + 34 * k, 64 * k, 1f);
		CsUi.text(g, name, x + 84 * k, y + 40 * k, 64, height, 0xFFFFFFFF, -1);
		CsUi.image(g, ct ? CT_LOGO : T_LOGO, x, y + 118 * k, 40 * k, 40 * k, 256, 256, 0xFFFFFFFF);
		CsUi.text(g, "Playing as " + Retakes.teamName(state.team()), x + 52 * k, y + 130 * k, 22, height, tc, -1);
		// the bar along the bottom
		long now = System.nanoTime();
		float dt = last == 0 ? 0f : Math.min(0.1f, (now - last) / 1e9f);
		last = now;
		shown += (Math.max(shown, state.progress()) - shown) * Math.min(1f, dt * 8f);
		float by = height - 70 * k;
		float bw = width - 160 * k;
		String poi = d == 1 ? "Bastion Remnant" : d == 2 ? "End City" : "Pillager Outpost";
		CsUi.text(g, "Finding the " + poi + " and the team's spawn...", x, by - 30 * k, 16, height, 0xFFBFBFBF, -1);
		CsUi.text(g, Math.round(shown * 100) + "%", x + bw, by - 30 * k, 16, height, 0xFFBFBFBF, 1);
		g.fill(Math.round(x), Math.round(by), Math.round(x + bw), Math.round(by + 6 * k), 0x40FFFFFF);
		g.fill(Math.round(x), Math.round(by), Math.round(x + bw * shown), Math.round(by + 6 * k), 0xFF000000 | color);
		super.extractRenderState(g, mouseX, mouseY, delta);
	}
}
