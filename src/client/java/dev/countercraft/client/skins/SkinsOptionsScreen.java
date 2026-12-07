package dev.countercraft.client.skins;

import dev.countercraft.CounterCraft;
import dev.countercraft.client.loadout.LoadoutConfig;
import dev.countercraft.client.steam.LinkedInventory;
import dev.countercraft.client.steam.SteamLinkClient;
import dev.countercraft.client.steam.SteamLinkScreen;
import dev.countercraft.client.steam.SteamProfileCard;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Checkbox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.ConfirmLinkScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

/**
 * Skins Options (title screen / pause menu): where your skins come from. Link your Steam account (Steam's own sign-in,
 * SteamLinkClient) and your own CS2 inventory is loaded: its finishes, knives, gloves, agents and music kits unlock.
 * Items traded in the last 7 days are trade-protected, and Steam shows them only to their owner signed in, so you open
 * that inventory page in your own browser and paste it in (as SkinSearch does; Step by step explains it): CC2 never
 * touches your browser or Steam session. Skinchanger Mode unlocks everything locally instead.
 */
public final class SkinsOptionsScreen extends Screen {
	private static final int W = 400;
	private final Screen parent;
	/** Whether the account was linked when the widgets were built (they're built again when that changes). */
	private boolean linkedAtInit;

	public SkinsOptionsScreen(Screen parent) {
		super(Component.literal("Skins Options"));
		this.parent = parent;
	}

	private static String linked() {
		return SteamLinkClient.steamId();
	}

	@Override
	protected void init() {
		int left = width / 2 - W / 2;
		String id = linked();
		linkedAtInit = id != null;
		// your Steam account
		if (id == null) {
			addRenderableWidget(Button.builder(Component.literal("Sign in through Steam"), b -> signIn()).bounds(left, 66, 196, 20).build());
		} else {
			addRenderableWidget(Button.builder(Component.literal("Unlink"), b -> {
				SteamLinkClient.unlink();
				rebuildWidgets();
			}).bounds(left + 208, 66, 192, 20).build());
		}
		addRenderableWidget(Button.builder(Component.literal("What linking shares"), b -> minecraft.gui.setScreen(new SteamLinkScreen(this)))
				.bounds(id == null ? left + 204 : left + 208, id == null ? 66 : 90, id == null ? 196 : 192, 20).build());
		// your inventory
		int y = 150;
		Button load = addRenderableWidget(Button.builder(Component.literal("Load from Steam"), b -> LinkedInventory.copy(true)).bounds(left, y, 196, 20).build());
		load.active = id != null;
		load.setTooltip(Tooltip.create(Component.literal("Loads your public CS2 inventory again (skins sold or bought since). What you pasted stays.")));
		Button reset = addRenderableWidget(Button.builder(Component.literal("Reset"), b -> {
			SkinsConfig.resetOwned();
			LoadoutConfig.unequipUnowned();
			LoadoutConfig.sync();
			SteamLinkClient.setMessage("Inventory reset: only CS2's default items are unlocked" + (SkinsConfig.skinchanger() ? " (Skinchanger Mode still unlocks everything)." : "."));
		}).bounds(left + 204, y, 196, 20).build());
		reset.setTooltip(Tooltip.create(Component.literal("Locks everything you loaded or pasted, and takes off what you no longer own")));
		y += 38;
		pasteButtons(this, left, y, new int[] {130, 92, 80}, id);
		Button how = addRenderableWidget(Button.builder(Component.literal("Step by step"), b -> minecraft.gui.setScreen(new HowTo())).bounds(left + 314, y, 86, 20).build());
		how.setTooltip(Tooltip.create(Component.literal("How to add the items Steam shows only you, one step at a time")));
		y += 28;
		addRenderableWidget(Checkbox.builder(Component.literal("Skinchanger Mode: unlock every skin, knife, glove, agent and music kit"), font)
				.pos(left, y).maxWidth(W).selected(SkinsConfig.skinchanger()).onValueChange((c, on) -> {
					SkinsConfig.setSkinchanger(on);
					if (!on) {
						LoadoutConfig.unequipUnowned(); // hidden again: back to what you own
					}
				}).build());
		addRenderableWidget(Button.builder(Component.literal("Done"), b -> onClose()).bounds(width / 2 - 100, height - 28, 200, 20).build());
	}

	/** Trade-protected items, Tradable items and Paste, side by side ({@code widths}, 4 apart) on {@code screen}. */
	private void pasteButtons(Screen screen, int x, int y, int[] widths, String id) {
		Button prot = Button.builder(Component.literal("Trade-protected items"), b -> open(screen, id, "16")).bounds(x, y, widths[0], 20).build();
		prot.setTooltip(Tooltip.create(Component.literal("Opens your trade-protected items in your browser: Steam shows that page only to you, signed in")));
		x += widths[0] + 4;
		Button trad = Button.builder(Component.literal("Tradable items"), b -> open(screen, id, "2")).bounds(x, y, widths[1], 20).build();
		trad.setTooltip(Tooltip.create(Component.literal("Opens the rest of your inventory in your browser (this works with a private inventory too)")));
		x += widths[1] + 4;
		Button paste = Button.builder(Component.literal("Paste"), b -> paste()).bounds(x, y, widths[2], 20).build();
		paste.setTooltip(Tooltip.create(Component.literal("Adds the inventory page you copied to what's unlocked")));
		for (Button b : new Button[] {prot, trad, paste}) {
			b.active = id != null;
			if (screen == this) {
				addRenderableWidget(b);
			} else {
				((HowTo) screen).add(b);
			}
		}
	}

	private void signIn() {
		try {
			// Minecraft's own "open this link?" screen shows the full Steam address before the browser opens
			ConfirmLinkScreen.confirmLinkNow(this, SteamLinkClient.begin());
		} catch (Exception e) {
			CounterCraft.LOG.warn("[countercraft] steam sign-in couldn't start: {}", e.toString());
		}
	}

	/** Your own inventory page (context 2: tradable, 16: trade-protected) in your browser, to copy and paste back. */
	private void open(Screen back, String id, String context) {
		if (id != null) {
			SteamLinkClient.setMessage("Now copy all of the page in your browser (step 2 of Step by step), then come back and press Paste.");
			ConfirmLinkScreen.confirmLinkNow(back, URI.create("https://steamcommunity.com/inventory/" + id + "/730/" + context + "?l=english&count=2000"));
		}
	}

	private void paste() {
		String id = linked();
		if (id == null) {
			return;
		}
		String text = minecraft.keyboardHandler.getClipboard();
		SteamGrabber.Pasted p = SteamGrabber.parse(text);
		if (p.error() != null) {
			CounterCraft.LOG.info("[countercraft] inventory paste not read ({} characters): {}", text == null ? 0 : text.length(), p.error());
			SteamLinkClient.setMessage(p.error());
			return;
		}
		int added = SkinsConfig.addOwned(SteamGrabber.unlocks(p.items()), "Steam " + id, id);
		CounterCraft.LOG.info("[countercraft] inventory paste: {} items ({} trade-protected), {} newly unlocked", p.items().size(), p.tradeProtected(), added);
		LoadoutConfig.sync();
		SteamLinkClient.setMessage(p.items().size() + " items read" + (p.tradeProtected() > 0 ? " (" + p.tradeProtected() + " trade-protected)" : "") + ": "
				+ (added > 0 ? added + " newly unlocked." : "nothing new to unlock."));
	}

	@Override
	public void tick() {
		if ((linked() != null) != linkedAtInit) {
			rebuildWidgets(); // signed in (or out) meanwhile
		}
	}

	@Override
	public void extractBackground(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
		g.fill(0, 0, width, height, 0xF0101214);
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
		int left = width / 2 - W / 2;
		g.centeredText(font, "SKINS OPTIONS", width / 2, 16, 0xFFFFFFFF);
		g.text(font, "STEAM ACCOUNT", left, 40, 0xFFBFBFBF, true);
		String id = linked();
		if (id == null) {
			g.text(font, "Link your Steam account to unlock the skins you own in CS2.", left, 54, 0xFF8A8A8A, false);
		} else {
			SteamProfileCard.draw(g, font, left, 54, false);
		}
		g.text(font, "YOUR INVENTORY", left, 126, 0xFFBFBFBF, true);
		String summary = SkinsConfig.summary();
		g.text(font, font.plainSubstrByWidth(summary.isEmpty() ? "Nothing loaded: only CS2's default items are unlocked." : "Unlocked: " + summary + ".", W),
				left, 138, summary.isEmpty() ? 0xFF8A8A8A : 0xFF8BC34A, false);
		g.text(font, "Traded in the last 7 days? Add those items here:", left, 176, 0xFF8A8A8A, false);
		message(g, font, left, 240, W);
		super.extractRenderState(g, mouseX, mouseY, delta);
	}

	private static void message(GuiGraphicsExtractor g, net.minecraft.client.gui.Font font, int x, int y, int w) {
		String msg = SteamLinkClient.message();
		if (!msg.isEmpty()) {
			for (FormattedCharSequence line : font.split(Component.literal(msg), w)) {
				g.text(font, line, x, y, 0xFF8FC8FF, false);
				y += 11;
			}
		}
	}

	@Override
	public void onClose() {
		minecraft.gui.setScreen(parent);
	}

	/** For the title screen / pause menu button. */
	public static void open(Screen parent) {
		net.minecraft.client.Minecraft.getInstance().gui.setScreen(new SkinsOptionsScreen(parent));
	}

	/** Step by step: adding the items Steam shows only you (trade-protected), with the buttons to do it. */
	private final class HowTo extends Screen {
		private static final String[] STEPS = {
				"Press Trade-protected items below. Steam's page opens in your browser (sign in to Steam there if it asks).",
				"Copy the whole page. Firefox: click Raw Data at the top, then Copy. Chrome or Edge: click the page, press Ctrl+A, then Ctrl+C.",
				"Come back here and press Paste.",
		};
		private static final String[] NOTES = {
				"The page only says null? Steam is limiting your connection: wait a few minutes, then reload the page.",
				"A private inventory? Do the same with Tradable items. What you paste stays until you press Reset.",
				"CC2 reads only the text you paste, never your browser, cookies or Steam session.",
		};

		private record Line(FormattedCharSequence text, int x, int y, int color) {
		}

		private final List<Line> lines = new ArrayList<>();
		private int left;
		private int w;
		private int messageY;

		HowTo() {
			super(Component.literal("Step by step"));
		}

		void add(Button b) {
			addRenderableWidget(b);
		}

		@Override
		protected void init() {
			w = Math.min(width - 32, 460);
			left = width / 2 - w / 2;
			lines.clear();
			int y = para("Items traded to you in the last 7 days are trade-protected: Steam shows them only to you, so Load from Steam can't "
					+ "see them. Copy them in from your own browser:", left, w, 34, 0xFFBFBFBF) + 6;
			for (int i = 0; i < STEPS.length; i++) {
				lines.add(new Line(Component.literal((i + 1) + ".").getVisualOrderText(), left, y, 0xFFFFFFFF));
				y = para(STEPS[i], left + 12, w - 12, y, 0xFFFFFFFF) + 3;
			}
			int third = (w - 8) / 3;
			pasteButtons(this, left, y + 3, new int[] {third, third, w - 8 - 2 * third}, linked());
			y += 31;
			for (String n : NOTES) {
				y = para(n, left, w, y, 0xFF8A8A8A) + 2;
			}
			messageY = y + 6;
			addRenderableWidget(Button.builder(Component.literal("Back"), b -> onClose()).bounds(width / 2 - 100, height - 28, 200, 20).build());
		}

		/** {@code s} wrapped to {@code width} from {@code y}; returns the y under it. */
		private int para(String s, int x, int width, int y, int color) {
			for (FormattedCharSequence l : font.split(Component.literal(s), width)) {
				lines.add(new Line(l, x, y, color));
				y += 10;
			}
			return y;
		}

		@Override
		public void extractBackground(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
			g.fill(0, 0, width, height, 0xF0101214);
		}

		@Override
		public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
			g.centeredText(font, "ADDING TRADE-PROTECTED ITEMS", width / 2, 16, 0xFFFFFFFF);
			for (Line l : lines) {
				g.text(font, l.text(), l.x(), l.y(), l.color(), false);
			}
			message(g, font, left, messageY, w);
			super.extractRenderState(g, mouseX, mouseY, delta);
		}

		@Override
		public void onClose() {
			minecraft.gui.setScreen(SkinsOptionsScreen.this);
		}
	}
}
