package dev.countercraft.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.countercraft.CounterCraft;
import java.io.InputStream;
import java.net.URI;
import java.net.URLConnection;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.ConfirmLinkScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.network.chat.Component;

/**
 * Is there a newer Counter-Craft 2? Once a start, off the main thread, it reads the public release list on GitHub (the
 * installer's: nothing about the player is sent) and, if a release newer than this build is out, the title screen says
 * so at the top: your version is out of date, which is out, and a click opens its page (Minecraft asks first). Drafts
 * don't count. {@code -Dcc2.releases=<url>} reads another list (testing); {@code -Dcc2.updatecheck=false} turns it off.
 */
public final class UpdateCheck {
	private static final String REPO = "Stevontavius/Counter-Craft-2";
	private static final String API = System.getProperty("cc2.releases", "https://api.github.com/repos/" + REPO + "/releases?per_page=20");
	private static final Pattern NUMBERS = Pattern.compile("(\\d+)\\.(\\d+)(?:\\.(\\d+))?");

	/** A newer release: its name ("BETA 1.5") and page. */
	private record Newer(String name, String page) {
	}

	private static volatile Newer newer;

	private UpdateCheck() {
	}

	public static void init() {
		if (!Boolean.parseBoolean(System.getProperty("cc2.updatecheck", "true"))) {
			return;
		}
		Thread t = new Thread(UpdateCheck::check, "countercraft update check");
		t.setDaemon(true);
		t.start();
		ScreenEvents.AFTER_INIT.register((mc, screen, w, h) -> {
			Newer n = newer;
			if (n == null || !(screen instanceof TitleScreen)) {
				return;
			}
			Component text = Component.literal("⚠ Your Counter-Craft 2 (" + CounterCraft.RELEASE + ") is out of date: " + n.name() + " is out")
					.withColor(0xFFDCB45A);
			int bw = Math.min(w - 280, mc.font.width(text) + 24); // between the Loadout button and the right edge's
			Button b = Button.builder(text, btn -> ConfirmLinkScreen.confirmLinkNow(screen, URI.create(n.page()))).bounds((w - bw) / 2, 4, bw, 20)
					.build();
			b.setTooltip(Tooltip.create(Component.literal("Update with the Counter-Craft 2 Installer (it updates itself), or click for "
					+ n.name() + "'s page")));
			Screens.getWidgets(screen).add(b);
		});
	}

	private static void check() {
		try {
			URLConnection c = URI.create(API).toURL().openConnection();
			c.setConnectTimeout(10_000);
			c.setReadTimeout(20_000);
			c.setRequestProperty("Accept", "application/vnd.github+json");
			c.setRequestProperty("User-Agent", "Counter-Craft-2");
			JsonElement list;
			try (InputStream in = c.getInputStream()) {
				list = JsonParser.parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8));
			}
			int[] ours = version(CounterCraft.RELEASE);
			int[] best = ours;
			Newer found = null;
			if (ours != null && list instanceof JsonArray releases) {
				for (JsonElement e : releases) {
					if (!(e instanceof JsonObject r) || r.has("draft") && r.get("draft").getAsBoolean()) {
						continue;
					}
					int[] v = version(str(r, "tag_name"));
					if (v != null && newer(v, best)) {
						best = v;
						String name = str(r, "name");
						found = new Newer(name == null || name.isBlank() ? str(r, "tag_name") : name,
								str(r, "html_url") != null ? str(r, "html_url") : "https://github.com/" + REPO + "/releases");
					}
				}
			}
			newer = found;
			if (found != null) {
				CounterCraft.LOG.info("[countercraft] {} is out (this is {})", found.name(), CounterCraft.RELEASE);
				// the title screen already up: lay it out again, with the notice
				net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
				mc.execute(() -> {
					if (mc.gui.screen() instanceof TitleScreen t) {
						t.init(mc.getWindow().getGuiScaledWidth(), mc.getWindow().getGuiScaledHeight());
					}
				});
			}
		} catch (Exception e) {
			CounterCraft.LOG.info("[countercraft] no update check ({})", e.toString()); // offline: say nothing in game
		}
	}

	private static String str(JsonObject o, String key) {
		return o.has(key) && o.get(key).isJsonPrimitive() ? o.get(key).getAsString() : null;
	}

	/** "BETA 1.4" / "beta-1.3.1" -> {1, 4, 0} / {1, 3, 1}; null without numbers. */
	static int[] version(String s) {
		Matcher m = s == null ? null : NUMBERS.matcher(s);
		if (m == null || !m.find()) {
			return null;
		}
		return new int[] {Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)), m.group(3) == null ? 0 : Integer.parseInt(m.group(3))};
	}

	static boolean newer(int[] a, int[] b) {
		for (int i = 0; i < 3; i++) {
			if (a[i] != b[i]) {
				return a[i] > b[i];
			}
		}
		return false;
	}
}
