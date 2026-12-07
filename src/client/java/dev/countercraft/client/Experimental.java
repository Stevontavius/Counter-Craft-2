package dev.countercraft.client;

import dev.countercraft.CounterCraft;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.AlertScreen;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;

/**
 * Counter-Craft's experimental features (for now: Minecraft Retakes (ALPHA) as a new world's game mode, and the HUD
 * paperdoll's "Minecraft Skin, Agent Pose (BETA)"), on only with
 * the -devcc launch flag: {@code -Ddevcc} in the launcher's JVM arguments ({@code -devcc} or {@code --devcc} as a game
 * argument works too; a bare -devcc among the JVM arguments would stop Java starting). With it, each launch says so
 * first, and multiplayer is locked: Multiplayer, Minecraft Realms, Friends and Open to LAN are off, and no server can be joined
 * (ConnectScreenMixin).
 */
public final class Experimental {
	private static final boolean ON = flag();
	public static final Component TITLE = Component.literal("Experimental Features Activated");
	private static final Component TEXT = Component.literal("Experimental features are enabled. This will lock you out of multiplayer.\n\n"
			+ "To disable this, remove the fast flag (-Ddevcc) in your launcher's JVM arguments\nand relaunch the game.");
	public static final Component LOCKED = Component.literal("Multiplayer is locked while experimental features are enabled.\n\n"
			+ "To unlock it, remove the fast flag (-Ddevcc) in your launcher's JVM arguments\nand relaunch the game.");
	/** This launch's notice has been shown. */
	private static boolean told;

	private Experimental() {
	}

	public static boolean on() {
		return ON;
	}

	private static boolean flag() {
		if (System.getProperty("devcc") != null) {
			return true;
		}
		for (String a : FabricLoader.getInstance().getLaunchArguments(false)) {
			if (a.equals("-devcc") || a.equals("--devcc")) {
				return true;
			}
		}
		return false;
	}

	/** Client init: with the flag, the launch's notice (over its first menu) and multiplayer's buttons off. */
	static void init() {
		if (!ON) {
			return;
		}
		CounterCraft.LOG.info("[countercraft] experimental features on (-devcc): multiplayer locked");
		// over the launch's first menu, once it has settled (the title screen, or the asset pack's screen, which takes the
		// title screen's place when the pack is missing or out of date); Continue goes back to it
		net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents.END_CLIENT_TICK.register(mc -> {
			var screen = mc.gui.screen();
			if (told || !(screen instanceof TitleScreen || screen instanceof dev.countercraft.client.options.AssetPackScreen)) {
				return;
			}
			told = true;
			mc.gui.setScreen(new AlertScreen(() -> mc.gui.setScreen(screen), TITLE, TEXT, Component.literal("Continue"), false));
		});
		ScreenEvents.AFTER_INIT.register((mc, screen, w, h) -> {
			if (screen instanceof TitleScreen || screen instanceof PauseScreen) {
				for (var wd : Screens.getWidgets(screen)) {
					if (wd instanceof AbstractWidget aw && aw.getMessage().getContents() instanceof TranslatableContents tc
							&& java.util.Set.of("menu.multiplayer", "menu.online", "gui.friends.open", "menu.shareToLan").contains(tc.getKey())) {
						aw.active = false;
						aw.setTooltip(Tooltip.create(LOCKED));
					}
				}
			}
		});
	}
}
