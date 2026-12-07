package dev.countercraft.client.options;

import dev.countercraft.client.crosshair.CrosshairScreen;
import dev.countercraft.client.loadout.LoadoutConfig;
import dev.countercraft.client.loadout.MusicKit;
import dev.countercraft.client.movement.MovementSettings;
import dev.countercraft.client.viewmodel.ViewmodelSettings;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

/**
 * Counter-Craft 2 Options (title screen and pause menu): a CS2-style settings panel with a tab sidebar. Music (which
 * music plays, CS2's music volume sliders, the challenge MVP anthem), HUD &amp; Gameplay (kill feed, first-person legs) and
 * Viewmodel (CS2's viewmodel_fov / viewmodel_offset_x/y/z, live: in a world the panel moves left so the weapon shows),
 * plus Crosshairs, which opens the crosshair editor.
 */
public final class CcOptionsScreen extends Screen {
	private static final int ACCENT = 0xFFDCB45A;
	private static final int TEXT = 0xFFE8E8E8;
	private static final int DIM = 0xFF8C9096;
	private static final int ROW = 24;
	private static final String[] TABS = {"Music & Sounds", "HUD & Gameplay", "Video", "Shaders", "Viewmodel", "Crosshairs", "About"};
	private static final String[] TAB_TITLES = {"MUSIC & SOUNDS", "HUD & GAMEPLAY", "VIDEO", "SHADERS", "VIEWMODEL", "CROSSHAIRS", "ABOUT"};
	private static final int VIDEO = 2;
	private static final int SHADERS = 3;
	private static final int VIEWMODEL = 4;
	/** Opens the crosshair editor instead of a tab. */
	private static final int CROSSHAIRS = 5;
	private static final int ABOUT = 6;
	/** Remembered while the game runs. */
	private static int tab;
	/** The name typed for a new shader preset (kept while the page rebuilds). */
	private static String presetName = "";

	private final Screen parent;
	/** Row labels of the current tab: text, y (unscrolled), colour, note (spans the row). */
	private final List<Label> labels = new ArrayList<>();
	/** Widgets of the current tab with their unscrolled y. */
	private final List<Placed> placed = new ArrayList<>();
	private int scroll;
	private int contentHeight;
	/** The warning before turning GPU Player Rendering off is up: only its two buttons take input. */
	private boolean gpuWarning;
	private Button warnCancel;
	private Button warnDisable;
	private Component status = Component.empty();

	private record Label(String text, int y, int color, boolean note, boolean value) {
		Label(String text, int y, int color, boolean note) {
			this(text, y, color, note, false);
		}
	}

	private record Placed(AbstractWidget widget, int y) {
	}

	public CcOptionsScreen(Screen parent) {
		super(Component.literal("Counter-Craft 2 Options"));
		this.parent = parent;
	}

	/** Straight to the About tab (the title screen's About button). */
	public static void openAbout(Screen parent) {
		tab = ABOUT;
		open(parent);
	}


	public static void open(Screen parent) {
		net.minecraft.client.Minecraft.getInstance().gui.setScreen(new CcOptionsScreen(parent));
	}

	// ---------------------------------------------------------------- layout

	private boolean inWorld() {
		return minecraft != null && minecraft.level != null;
	}

	private int panelW() {
		return Math.min(width - 24, 560);
	}

	/** In a world the Video and Viewmodel tabs sit on the left so the weapon stays visible on the right. */
	private boolean showsWeapon() {
		return (tab == VIDEO || tab == VIEWMODEL) && inWorld();
	}

	private int panelX() {
		return showsWeapon() ? 12 : (width - panelW()) / 2;
	}

	private int panelTop() {
		return 36;
	}

	private int panelBottom() {
		return height - 36;
	}

	private int sidebarW() {
		return 112;
	}

	private int contentX() {
		return panelX() + sidebarW() + 12;
	}

	private int contentW() {
		return panelW() - sidebarW() - 24;
	}

	/** Top of the scrolling rows (below the tab title). */
	private int rowsTop() {
		return panelTop() + 30;
	}

	private int rowsBottom() {
		return panelBottom() - 8;
	}

	private int controlW() {
		return Math.min(190, contentW() / 2);
	}

	private int controlX() {
		return contentX() + contentW() - controlW();
	}

	// ---------------------------------------------------------------- widgets

	@Override
	protected void init() {
		labels.clear();
		placed.clear();
		int y = 0;
		switch (tab) {
			case 0 -> y = music(y);
			case 1 -> y = hud(y);
			case VIDEO -> y = video(y);
			case SHADERS -> y = shaders(y);
			case VIEWMODEL -> y = viewmodel(y);
			case ABOUT -> y = about(y);
			default -> {
			}
		}
		contentHeight = y;
		if (gpuWarning) {
			for (Placed p : placed) {
				p.widget().active = false;
				p.widget().setTooltip(null);
			}
			int[] box = warnBox();
			int by = box[1] + box[3] - 10 - 20;
			int right = box[0] + box[2] - 12;
			warnDisable = addWidget(Button.builder(Component.literal("Disable Anyway").withColor(0xFF6A6A), b -> {
				gpuWarning = false;
				CcOptions.setGpuAgents(false);
				CcOptions.save();
				rebuildWidgets();
			}).bounds(right - 104, by, 104, 20).build());
			warnCancel = addWidget(Button.builder(Component.literal("Cancel"), b -> {
				gpuWarning = false;
				rebuildWidgets();
			}).bounds(right - 104 - 6 - 64, by, 64, 20).build());
		}
		scroll = Math.max(0, Math.min(scroll, maxScroll()));
		layout();
		addRenderableWidget(Button.builder(Component.literal("Done"), b -> onClose()).bounds(width / 2 - 100, height - 28, 200, 20).build()).active =
				!gpuWarning;
	}

	private int maxScroll() {
		return Math.max(0, contentHeight - (rowsBottom() - rowsTop()));
	}

	/** Position the widgets for the scroll; hide those outside the panel. */
	private void layout() {
		for (Placed p : placed) {
			int sy = rowsTop() + p.y() - scroll;
			p.widget().setY(sy);
			p.widget().visible = sy >= rowsTop() - 2 && sy + p.widget().getHeight() <= rowsBottom() + 2;
		}
	}

	private <T extends AbstractWidget> T place(T w, int y) {
		placed.add(new Placed(w, y));
		return addRenderableWidget(w);
	}

	private int label(String text, int y) {
		labels.add(new Label(text, y, TEXT, false));
		return y;
	}

	private int note(String text, int y) {
		labels.add(new Label(text, y, DIM, true));
		return y + 14;
	}

	private int section(String text, int y) {
		labels.add(new Label(text, y + 6, ACCENT, true));
		return y + 22;
	}

	private int toggle(String text, String tip, boolean on, java.util.function.Consumer<Boolean> set, int y) {
		label(text, y + 6);
		Button b = Button.builder(onOff(on), btn -> {
			boolean now = !btn.getMessage().getString().equals("ON");
			set.accept(now);
			CcOptions.save();
			btn.setMessage(onOff(now));
		}).bounds(controlX(), 0, controlW(), 20).build();
		if (tip != null) {
			b.setTooltip(Tooltip.create(Component.literal(tip)));
		}
		place(b, y);
		return y + ROW;
	}

	private static Component onOff(boolean on) {
		return Component.literal(on ? "ON" : "OFF").withColor(on ? 0x7ED37E : 0xE07070);
	}

	private int button(String text, String buttonText, String tip, Button.OnPress press, int y) {
		label(text, y + 6);
		Button b = Button.builder(Component.literal(buttonText), press).bounds(controlX(), 0, controlW(), 20).build();
		if (tip != null) {
			b.setTooltip(Tooltip.create(Component.literal(tip)));
		}
		place(b, y);
		return y + ROW;
	}

	/** A button that steps through {@code all} (saved on each press). */
	private <E extends Enum<E>> int cycle(String text, String tip, E[] all, java.util.function.Supplier<E> get, java.util.function.Consumer<E> set,
			java.util.function.Function<E, String> name, int y) {
		label(text, y + 6);
		Button b = Button.builder(Component.literal(name.apply(get.get())), btn -> {
			set.accept(all[(get.get().ordinal() + 1) % all.length]);
			CcOptions.save();
			btn.setMessage(Component.literal(name.apply(get.get())));
		}).bounds(controlX(), 0, controlW(), 20).build();
		if (tip != null) {
			b.setTooltip(Tooltip.create(Component.literal(tip)));
		}
		place(b, y);
		return y + ROW;
	}

	/** The Aspect Ratio slider's text: the ratio the world is drawn at ("Native (16:9)", "4:3 Stretched", "2.37:1 Skinny"). */
	private static String aspectLabel(double v) {
		var win = net.minecraft.client.Minecraft.getInstance().getWindow();
		double ratio = win.getHeight() > 0 ? (double) win.getWidth() / win.getHeight() : 16 / 9.0;
		if (Math.abs(v) < 1e-6) {
			return "Native (" + ratioName(ratio) + ")";
		}
		return ratioName(ratio * Math.pow(0.75, v)) + (v > 0 ? " Stretched" : " Skinny");
	}

	private static String ratioName(double r) {
		String[] names = {"5:4", "4:3", "3:2", "16:10", "16:9", "2:1", "21:9", "32:9"};
		double[] values = {1.25, 4 / 3.0, 1.5, 1.6, 16 / 9.0, 2, 64 / 27.0, 32 / 9.0};
		for (int i = 0; i < names.length; i++) {
			if (Math.abs(r / values[i] - 1) < 0.01) {
				return names[i];
			}
		}
		return String.format("%.2f:1", r);
	}

	private int slider(String text, double min, double max, double step, double current, java.util.function.DoubleFunction<String> fmt,
			java.util.function.DoubleConsumer apply, int y) {
		label(text, y + 6);
		place(new OptionSlider(controlX(), 0, controlW(), min, max, step, current, fmt, apply), y);
		return y + ROW;
	}

	private int music(int y) {
		y = section("SOURCE", y);
		label("Music", y + 6);
		Button mode = Button.builder(Component.literal(CcOptions.musicMode().label), b -> {
			CcOptions.MusicMode[] all = CcOptions.MusicMode.values();
			CcOptions.setMusicMode(all[(CcOptions.musicMode().ordinal() + 1) % all.length]);
			CcOptions.save();
			b.setMessage(Component.literal(CcOptions.musicMode().label));
		}).bounds(controlX(), 0, controlW(), 20).build();
		mode.setTooltip(Tooltip.create(Component.literal(
				"Both: your music kit in menus, Minecraft's music in the world.\nCS2 only / Minecraft only / none: just that.")));
		place(mode, y);
		y += ROW;
		y = section("WEAPONS", y);
		boolean csgo = dev.countercraft.client.CsgoSounds.available();
		label("Weapon Sound Style", y + 6);
		Button style = Button.builder(Component.literal(CcOptions.weaponSoundStyle().button), b -> {
			CcOptions.WeaponSoundStyle[] all = CcOptions.WeaponSoundStyle.values();
			CcOptions.setWeaponSoundStyle(all[(CcOptions.weaponSoundStyle().ordinal() + 1) % all.length]);
			CcOptions.save();
			b.setMessage(Component.literal(CcOptions.weaponSoundStyle().button));
		}).bounds(controlX(), 0, controlW(), 20).build();
		style.active = csgo;
		style.setTooltip(Tooltip.create(Component.literal(dev.countercraft.client.CsgoSounds.exclusive()
				? "Your asset pack was built with CS:GO's weapon sounds only (the installer's Weapon audio: CS:GO Legacy). Rebuild it with "
						+ "Both to choose in game"
				: csgo
				? "Counter-Strike 2 or Counter-Strike: Global Offensive: whose gunshots, reloads, knives and grenades you hear. CS:GO's come "
						+ "from your own CS:GO install, added to the asset "
						+ "pack by the converter. Sounds CS:GO never had stay CS2's"
				: "CS:GO's weapon sounds aren't in your asset pack. The converter adds them from your own CS:GO install (Steam: "
						+ "Counter-Strike: Global Offensive): convert.py --step csgo")));
		place(style, y);
		y += ROW;
		if (!csgo && !dev.countercraft.client.CsgoSounds.exclusive()) {
			y = note("Not in your asset pack: hover the button for how.", y);
		}
		y = section("MUSIC KIT", y);
		y = toggle("Challenges play MVP Track", "Completing a challenge advancement plays your equipped music kit's MVP anthem instead of the challenge chime.",
				CcOptions.challengeMvp(), CcOptions::setChallengeMvp, y);
		y = button("MVP Anthem: " + MusicKit.name(LoadoutConfig.musicKit()), "▶ Preview", "Plays your music kit's MVP anthem", b -> {
			status = Component.literal(MusicKit.mvp() ? "Playing " + MusicKit.name(LoadoutConfig.musicKit()) + " MVP anthem"
					: "Music kits are off (Music: " + CcOptions.musicMode().label + ")");
		}, y);
		y += 4;
		y = section("VOLUME", y);
		for (var e : CcOptions.VOLUMES.entrySet()) {
			String cvar = e.getKey();
			y = slider(e.getValue(), 0, 1, 0.01, CcOptions.slider(CcOptions.volume(cvar)), v -> Math.round(v * 100) + "%", v -> {
				CcOptions.setVolume(cvar, CcOptions.fromSlider(v));
				CcOptions.save();
			}, y);
		}
		y = note("Round, bomb, ten-second and death camera tracks will play once rounds exist.", y + 2);
		y += 2;
		y = button("Copy volumes from CS2", "Import from CS2", "Reads the music volumes from your own CS2 settings (read only)", b -> {
			int n = CcOptions.importVolumesFromCs2();
			status = Component.literal(n < 0 ? "No CS2 config found" : "Imported " + n + " music volumes from CS2");
			rebuildWidgets();
		}, y);
		return y;
	}

	private int hud(int y) {
		y = section("HUD", y);
		y = toggle("Kill Feed / Death Notices", "CS2's death notices in the top right corner", CcOptions.killFeed(), CcOptions::setKillFeed, y);
		y = toggle("Compass", "A heading strip at the top of the screen, with the players Minecraft's locator bar shows as their faces, in its place "
				+ "(off by default)", CcOptions.compass(),
				CcOptions::setCompass, y);
		y = toggle("CS Hotbar Rarity Colours", "Underlines each weapon in the CS hotbar in its finish's rarity colour (Mil-Spec blue, Covert red...)",
				CcOptions.hotbarRarity(), CcOptions::setHotbarRarity, y);
		y = toggle("X-Ray While Alive", "Your teammates show through walls in their team colour (T gold, CT blue). In hardcore, where everyone is on one "
				+ "side, every player does. Spectating, X toggles it either way", CcOptions.xray(), CcOptions::setXray, y);
		label("Paperdoll", y + 6);
		Button doll = Button.builder(Component.literal(CcOptions.paperdoll().label), b -> {
			CcOptions.Paperdoll[] all = CcOptions.Paperdoll.values();
			CcOptions.Paperdoll next = CcOptions.paperdoll();
			do {
				next = all[(next.ordinal() + 1) % all.length];
			} while (!next.available()); // (Agent Pose: BETA, -devcc only)
			CcOptions.setPaperdoll(next);
			CcOptions.save();
			b.setMessage(Component.literal(CcOptions.paperdoll().label));
		}).bounds(controlX(), 0, controlW(), 20).build();
		doll.setTooltip(Tooltip.create(Component.literal("A still 3D figure of you above your health in survival: your Minecraft skin"
				+ (dev.countercraft.client.Experimental.on() ? ", your Minecraft skin standing as your agent does (BETA)" : "") + " or your equipped CS2 agent")));
		place(doll, y);
		y += ROW;
		y += 4;
		y = section("PLAYER LIST (HARDCORE)", y);
		y = toggle("Player List", "Hardcore: every player's coordinates and dimension (or DEAD), with their skin's face. It fits itself around the money "
				+ "panel, kill feed, paperdoll and chat", CcOptions.teamList(), CcOptions::setTeamList, y);
		CcOptions.PlayerList list = CcOptions.playerList();
		y = cycle("Side", "Left: under your money, above the paperdoll and chat. Right: under status effects and the kill feed, above the CS hotbar",
				CcOptions.PlayerList.Side.values(), () -> list.side, v -> list.side = v, v -> v.label, y);
		y = cycle("Sort By", "Name, or nearest first (the dead and players in other dimensions last)", CcOptions.PlayerList.Sort.values(),
				() -> list.sort, v -> list.sort = v, v -> v.label, y);
		y = slider("Size", 0.5, 1.5, 0.05, list.scale, v -> Math.round(v * 100) + "%", v -> {
			list.scale = (float) v;
			CcOptions.save();
		}, y);
		y = slider("Background Opacity", 0, 1, 0.05, list.opacity, v -> Math.round(v * 100) + "%", v -> {
			list.opacity = (float) v;
			CcOptions.save();
		}, y);
		y = toggle("Skin Faces", null, list.faces, v -> list.faces = v, y);
		y = toggle("Coordinates", null, list.coordinates, v -> list.coordinates = v, y);
		y = toggle("Dimension", null, list.dimension, v -> list.dimension = v, y);
		y = toggle("Distance", "How far each player in your dimension is from you, in blocks", list.distance, v -> list.distance = v, y);
		y = toggle("Show Yourself", "Your own row, with your coordinates", list.self, v -> list.self = v, y);
		y += 4;
		y = section("MOVEMENT", y);
		label("Edge Guard", y + 6);
		Button edge = Button.builder(Component.literal(MovementSettings.edgeGuard.label), b -> {
			MovementSettings.edgeGuard = MovementSettings.edgeGuard.next();
			MovementSettings.save();
			b.setMessage(Component.literal(MovementSettings.edgeGuard.label));
		}).bounds(controlX(), 0, controlW(), 20).build();
		edge.setTooltip(Tooltip.create(Component.literal(
				"CS2 movement: which keys stop you walking off a block edge, like sneaking in Minecraft.\nCrouch / Walk / Both / None")));
		place(edge, y);
		y += ROW;
		label("Scroll Wheel", y + 6);
		Button wheel = Button.builder(Component.literal(MovementSettings.scrollWheel.label), b -> {
			MovementSettings.scrollWheel = MovementSettings.scrollWheel.next();
			MovementSettings.save();
			b.setMessage(Component.literal(MovementSettings.scrollWheel.label));
		}).bounds(controlX(), 0, controlW(), 20).build();
		wheel.setTooltip(Tooltip.create(Component.literal(
				"What the mouse wheel does.\nSwitch Items: Minecraft's hotbar (and CS2's weapon slots).\nJump: every notch is a jump, like CS2's"
						+ " bind mwheeldown +jump, for bunny hops. Space still jumps; the number keys still switch.")));
		place(wheel, y);
		y += ROW;
		y += 4;
		y = section("FIRST PERSON", y);
		y = toggle("First Person Legs", "See your agent's legs and body when you look down", CcOptions.firstPersonLegs(), CcOptions::setFirstPersonLegs, y);
		y = button("Crosshair", "Open Crosshair Editor", null, b -> minecraft.gui.setScreen(new CrosshairScreen(this)), y);
		y = button("Viewmodel", "Open Viewmodel Settings", null, b -> setTab(VIEWMODEL), y);
		if (minecraft.player != null) {
			// your survival record in this world (also /survival)
			dev.countercraft.SurvivalRecord r = minecraft.player.getAttached(dev.countercraft.SurvivalRecord.RECORD);
			if (r == null) {
				r = dev.countercraft.SurvivalRecord.NEW;
			}
			y += 4;
			y = section("THIS WORLD", y);
			label("Days survived (since last death)", y + 2);
			labels.add(new Label(Integer.toString(r.streak()) + " days", y + 2, ACCENT, false, true));
			y += 16;
			label("Best streak", y + 2);
			labels.add(new Label(r.best() + " days", y + 2, TEXT, false, true));
			y += 16;
			label("Total days survived", y + 2);
			labels.add(new Label(r.total() + " days", y + 2, TEXT, false, true));
			y += 16;
			label("Deaths", y + 2);
			labels.add(new Label(Integer.toString(r.deaths()), y + 2, TEXT, false, true));
			y += 16;
		}
		return y;
	}

	private int viewmodel(int y) {
		y = section("VIEWMODEL (CS2 CVARS)", y);
		y = slider("Field of View  (viewmodel_fov)", 54, 68, 1, ViewmodelSettings.fov, v -> Integer.toString((int) Math.round(v)), v -> {
			ViewmodelSettings.fov = (float) v;
			ViewmodelSettings.save();
		}, y);
		y = slider("Offset X: right  (viewmodel_offset_x)", -2.5, 2.5, 0.1, ViewmodelSettings.offsetX, CcOptionsScreen::num, v -> {
			ViewmodelSettings.offsetX = (float) v;
			ViewmodelSettings.save();
		}, y);
		y = slider("Offset Y: forward  (viewmodel_offset_y)", -2, 2, 0.1, ViewmodelSettings.offsetY, CcOptionsScreen::num, v -> {
			ViewmodelSettings.offsetY = (float) v;
			ViewmodelSettings.save();
		}, y);
		y = slider("Offset Z: up  (viewmodel_offset_z)", -2, 2, 0.1, ViewmodelSettings.offsetZ, CcOptionsScreen::num, v -> {
			ViewmodelSettings.offsetZ = (float) v;
			ViewmodelSettings.save();
		}, y);
		y = toggle("Left Hand  (cl_righthand 0)", "Mirror the viewmodel into the left hand, like CS:GO (key: H)", !ViewmodelSettings.rightHand, v -> {
			ViewmodelSettings.rightHand = !v;
			ViewmodelSettings.save();
		}, y);
		y = button("Defaults", "Reset to CS2 Defaults", "viewmodel_fov 68, offsets 1 / 1 / -1", b -> {
			ViewmodelSettings.fov = 68f;
			ViewmodelSettings.offsetX = 1f;
			ViewmodelSettings.offsetY = 1f;
			ViewmodelSettings.offsetZ = -1f;
			ViewmodelSettings.rightHand = true;
			ViewmodelSettings.save();
			rebuildWidgets();
		}, y);
		y = note(inWorld() ? "Changes show live on the weapon in your hands." : "Open this in a world to see your weapon change live.", y + 4);
		return y;
	}

	/**
	 * About: the legal notices (about/about.txt) and the Q&amp;A (about/faq.txt), both plain text in the mod's assets so
	 * they can be edited (or overridden by a resource pack). "# " lines are headings; faq.txt uses Q: / A: lines.
	 */
	private int about(int y) {
		for (String line : readText("about/about.txt")) {
			y = aboutLine(line, y);
		}
		y += 4;
		y = section("Q & A", y);
		for (String line : readText("about/faq.txt")) {
			if (line.startsWith("Q:")) {
				y = wrapped(line.substring(2).trim(), 0xFFF0D898, y + 4); // not ACCENT: that colour draws a section rule
			} else if (line.startsWith("A:")) {
				y = wrapped(line.substring(2).trim(), TEXT, y);
			}
		}
		return y;
	}

	private int aboutLine(String line, int y) {
		if (line.startsWith("# ")) {
			return section(line.substring(2).trim(), y);
		}
		return line.isBlank() ? y + 6 : wrapped(line, TEXT, y);
	}

	/** A paragraph wrapped to the content width. */
	private int wrapped(String text, int color, int y) {
		for (var part : font.getSplitter().splitLines(text, contentW() - 10, net.minecraft.network.chat.Style.EMPTY)) {
			labels.add(new Label(part.getString(), y, color, true));
			y += 11;
		}
		return y + 2;
	}

	private java.util.List<String> readText(String path) {
		var res = minecraft.getResourceManager().getResource(dev.countercraft.CounterCraft.id(path));
		if (res.isEmpty()) {
			return java.util.List.of("(" + path + " is missing)");
		}
		try (var r = res.get().openAsReader()) {
			return r.lines().toList();
		} catch (java.io.IOException e) {
			return java.util.List.of("(couldn't read " + path + ")");
		}
	}

	private static String num(double v) {
		return String.format(Locale.ROOT, "%.1f", v);
	}

	private int video(int y) {
		y = section("DISPLAY", y);
		y = slider("Aspect Ratio", -1, 1, 0.05, CcOptions.aspect(), CcOptionsScreen::aspectLabel, v -> {
			CcOptions.setAspect((float) v);
			CcOptions.save();
		}, y);
		y = note("Middle: native. Left: skinny. Right: stretched, to 4:3 on a 16:9 screen.", y);
		y = section("GPU RENDERING", y);
		y = toggle("GPU Player Rendering", "Players, ragdolls and dropped guns drawn on the graphics card (much faster). Turn off only if they look wrong",
				CcOptions.gpuAgents(), v -> {
					if (v) {
						CcOptions.setGpuAgents(true);
					} else {
						gpuWarning = true; // asks first (warning below)
					}
					rebuildWidgets(); // anti-aliasing's availability
				}, y);
		if (!CcOptions.gpuAgents()) {
			((Button) placed.getLast().widget()).setMessage(Component.literal("OFF – NOT RECOMMENDED!!").withColor(0xE05050));
		}
		y = toggle("GPU Environment Rendering", "Mobs and animals drawn on the graphics card like the agents: each model goes up once, then "
				+ "only its pose each frame (much faster with many mobs). Translucent, tinted or glowing mobs draw as before. "
				+ "Restart the game to apply", CcOptions.gpuEnvironment(), v -> {
					CcOptions.setGpuEnvironment(v);
					rebuildWidgets(); // the restart note and anti-aliasing's availability
				}, y);
		if (CcOptions.gpuEnvironment() != CcOptions.gpuEnvironmentActive()) {
			y = note("Restart the game to apply GPU Environment Rendering.", y);
		}
		y = section("TEXTURES", y);
		label("Texture Quality", y + 6);
		Button tq = Button.builder(Component.literal(CcOptions.textureQuality().label), b -> {
			CcOptions.TextureQuality[] all = CcOptions.TextureQuality.values();
			CcOptions.setTextureQuality(all[(CcOptions.textureQuality().ordinal() + 1) % all.length]);
			CcOptions.save();
			dev.countercraft.client.gpu.TextureStream.reloadAll();
			b.setMessage(Component.literal(CcOptions.textureQuality().label));
		}).bounds(controlX(), 0, controlW(), 20).build();
		tq.setTooltip(Tooltip.create(Component.literal("The largest size Counter-Craft's own textures load at (guns, agents, skins, gloves). "
				+ "Lower saves video memory and loading time; Minecraft's textures aren't affected. Applies straight away")));
		place(tq, y);
		y += ROW;
		y = section("VIEWMODEL", y);
		y = toggle("Viewmodel Shaders", "CS:GO-style lighting on your first-person weapon and arms (shine, reflections, normal maps). "
				+ "Off: plain Minecraft shading; the weapon keeps its textures. Needs GPU Player Rendering (without it the viewmodel is always plain)",
				CcOptions.viewmodelShaders(), CcOptions::setViewmodelShaders, y);
		y = section("AGENTS", y);
		y = toggle("Agent Shaders", "CS:GO-style lighting on agents (players, ragdolls, the menus' previews) and the guns they hold: shine, "
				+ "reflections, roughness and normal maps. Off: plain Minecraft shading, same textures. Needs GPU Player Rendering",
				CcOptions.agentShaders(), CcOptions::setAgentShaders, y);
		y = section("EFFECTS", y);
		y = toggle("Tracers on Every Bullet", "A tracer on every bullet. Off: CS2's own frequency, a tracer on every 3rd bullet from rifles "
				+ "and SMGs (pistols, snipers, shotguns and machine guns have one on each). Silenced weapons never have them",
				CcOptions.everyTracer(), CcOptions::setEveryTracer, y);
		boolean holes = dev.countercraft.client.fx.BulletHoles.available();
		y = toggle("Bullet Holes", holes ? "CS2's bullet holes where your shots (and everyone's) hit blocks, each surface its own (concrete, "
				+ "wood, metal, glass...). They go when the block changes; the oldest go past 512"
				: "Your Counter-Craft 2 assets don't have CS2's bullet holes yet: update them with the installer",
				holes && CcOptions.bulletHoles(), CcOptions::setBulletHoles, y);
		if (!holes) {
			placed.getLast().widget().active = false;
			y = note("Update your CS2 assets with the installer to get bullet holes.", y);
		}
		boolean blood = dev.countercraft.client.fx.BloodFx.available();
		y = toggle("Blood", blood ? "CS2's blood when a player is shot or knifed: the spray out of the hit the way the bullet went, the mist, "
				+ "and where it lands, its splatter on the ground and the wall behind. Mobs don't bleed"
				: "Your Counter-Craft 2 assets don't have CS2's blood yet: update them with the installer",
				blood && CcOptions.blood(), CcOptions::setBlood, y);
		if (!blood) {
			placed.getLast().widget().active = false;
			y = note("Update your CS2 assets with the installer to get blood.", y);
		}
		y = section("SKINS", y);
		y = slider("Pearlescence", 0, 2, 0.05, CcOptions.pearlescence(), v -> Math.round(v * 100) + "%", v -> {
			CcOptions.setPearlescence((float) v);
			CcOptions.save();
		}, y);
		y = note("Printstream's sheen. 100%: CS2's own strength.", y);
		y = section("ANTI-ALIASING", y);
		// with CC2 Shaders on, the pack does it (this same setting): no Vulkan needed
		boolean viaShaders = dev.countercraft.client.shaders.CcShaders.enabled();
		String why = viaShaders ? null : dev.countercraft.client.gpu.AntiAliasingPass.unavailableReason();
		label("Anti-Aliasing", y + 6);
		Button aa = Button.builder(Component.literal(why == null ? CcOptions.antiAliasing().label : "Off"), b -> {
			CcOptions.AntiAliasing[] all = CcOptions.AntiAliasing.values();
			CcOptions.setAntiAliasing(all[(CcOptions.antiAliasing().ordinal() + 1) % all.length]);
			CcOptions.save();
			b.setMessage(Component.literal(CcOptions.antiAliasing().label));
		}).bounds(controlX(), 0, controlW(), 20).build();
		aa.active = why == null;
		aa.setTooltip(Tooltip.create(Component.literal(why != null ? why
				: "FXAA: smooths edges on the finished frame (cheap, a little soft). TAA: blends jittered frames over time (smoothest, "
						+ "the viewmodel isn't included; fast motion can trail briefly)")));
		place(aa, y);
		y += ROW;
		if (why != null) {
			y = note("Unavailable: hover the button to see why.", y);
		} else if (viaShaders) {
			y = note("CC2 Shaders is on: the shader pack does it.", y);
		}
		return y;
	}

	/**
	 * CC2 Shaders (Counter-Craft 2's own CS:GO-styled shader pack, through Iris): on or off, its presets (a CS:GO map's
	 * daylight each, and the player's own), and every one of its options (the pack's own list, applied straight away).
	 * Without Iris: how to get it.
	 */
	private int shaders(int y) {
		y = section("CC2 SHADERS", y);
		y = note("Counter-Craft 2's own shaders, styled after CS:GO's sunny maps.", y);
		if (!dev.countercraft.client.shaders.CcShaders.irisInstalled()) {
			y = note("They need Sodium and Iris: tick \"Sodium + Iris (shaders)\" in the Counter-Craft 2 installer,", y);
			y = note("or put both mods (from Modrinth) in your mods folder, then restart the game.", y);
			return y;
		}
		y = toggle("CC2 Shaders", "Counter-Craft 2's shader pack, through Iris. Off by default: shaders cost frames",
				dev.countercraft.client.shaders.CcShaders.enabled(), v -> {
					dev.countercraft.client.shaders.CcShaders.setEnabled(v);
					rebuildWidgets();
				}, y);
		if (dev.countercraft.client.shaders.CcShaders.vulkan()) {
			y = note("Iris works on OpenGL only: Options > Video Settings > Graphics API: OpenGL, then restart the game.", y);
		}
		String other = dev.countercraft.client.shaders.CcShaders.otherPack();
		if (other != null) {
			y = note("In use now: " + other + ". Turning CC2 Shaders on replaces it.", y);
		}
		String error = dev.countercraft.client.shaders.CcShaders.enabled() ? dev.countercraft.client.shaders.CcShaders.error() : null;
		if (error != null) {
			y = note("The pack didn't load: " + (error.length() > 90 ? error.substring(0, 90) + "..." : error), y);
		}
		y = shaderPresets(y);
		y = shaderUniversal(y);
		String section = null;
		for (var o : dev.countercraft.client.shaders.CcShaders.options()) {
			if (o.name().equals(dev.countercraft.client.shaders.CcShaders.LOOK) || dev.countercraft.client.shaders.CcShaders.universal(o)) {
				continue; // the presets pick the map style; the universal settings are above
			}
			if (!o.section().equals(section)) {
				section = o.section();
				y = section(section, y);
			}
			y = shaderOption(o, y);
		}
		y = button("All Shader Options", "Reset to Defaults", "Every CC2 Shaders option back to the pack's own value", b -> {
			dev.countercraft.client.shaders.CcShaders.reset();
			rebuildWidgets();
		}, y);
		return y;
	}

	/** One of the pack's options: a toggle, or a slider through its values. */
	private int shaderOption(dev.countercraft.client.shaders.CcShaders.Option o, int y) {
		if (o.toggle()) {
			return toggle(o.label(), null, Boolean.parseBoolean(dev.countercraft.client.shaders.CcShaders.value(o)), v -> {
				dev.countercraft.client.shaders.CcShaders.set(o, Boolean.toString(v));
				rebuildWidgets();
			}, y);
		}
		int index = Math.max(0, o.values().indexOf(dev.countercraft.client.shaders.CcShaders.value(o)));
		return slider(o.label(), 0, o.values().size() - 1, 1, index, v -> shaderValue(o.name(), o.values().get((int) Math.round(v))),
				v -> dev.countercraft.client.shaders.CcShaders.set(o, o.values().get((int) Math.round(v))), y);
	}

	/**
	 * The Shaders tab's universal settings, which presets leave alone: the quality (a level, or each option) and the
	 * anti-aliasing (Counter-Craft 2's own setting, the Video tab's: one choice with shaders or without).
	 */
	private int shaderUniversal(int y) {
		y = section("UNIVERSAL SETTINGS", y);
		y = note("These stay as they are whichever preset you pick.", y);
		labels.add(new Label("Quality Settings", y + 6, TEXT, false));
		y += 20;
		String level = dev.countercraft.client.shaders.CcShaders.qualityLevel();
		var levels = new ArrayList<>(dev.countercraft.client.shaders.CcShaders.QUALITY_LEVELS.keySet());
		int gap = 4;
		int w = (contentW() - gap * (levels.size() - 1)) / levels.size();
		for (int i = 0; i < levels.size(); i++) {
			String l = levels.get(i);
			Button b = Button.builder(Component.literal(l).withColor(l.equals(level) ? ACCENT : 0xFFFFFF), btn -> {
				dev.countercraft.client.shaders.CcShaders.setQualityLevel(l);
				status = Component.literal("Shader quality: " + l);
				rebuildWidgets();
			}).bounds(contentX() + i * (w + gap), 0, w, 20).build();
			b.setTooltip(Tooltip.create(Component.literal(switch (l) {
				case "Low" -> "Small, near shadows; no ambient occlusion or water reflections. The fastest";
				case "Medium" -> "Small shadows a little further out, ambient occlusion and water reflections";
				case "High" -> "The pack's own: sharper shadows out to 128 blocks, ambient occlusion and water reflections";
				default -> "The sharpest shadows, out to 192 blocks, ambient occlusion and water reflections. The slowest";
			})));
			place(b, y);
		}
		y += ROW;
		for (var o : dev.countercraft.client.shaders.CcShaders.options()) {
			if (dev.countercraft.client.shaders.CcShaders.universal(o) && !o.name().equals(dev.countercraft.client.shaders.CcShaders.AA)) {
				y = shaderOption(o, y);
			}
		}
		y = cycle("Anti-Aliasing", "Counter-Craft 2's anti-aliasing, the same setting as Video > Anti-Aliasing. With CC2 Shaders on, the pack does it. "
				+ "FXAA: smooths edges on the finished frame (cheap, a little soft). TAA: blends jittered frames over time (smoothest; "
				+ "the viewmodel isn't included; fast motion can trail briefly)", CcOptions.AntiAliasing.values(), CcOptions::antiAliasing,
				CcOptions::setAntiAliasing, a -> a.label, y);
		return y;
	}

	/**
	 * The Shaders tab's presets: Biome-Based (the biome you're in picks the map) or one map, the pack's own (a CS:GO map's
	 * daylight each) in a row, the player's own (apply, delete), and the look now saved as a new one.
	 */
	private int shaderPresets(int y) {
		y = section("PRESETS", y);
		var current = dev.countercraft.client.shaders.CcShaders.current();
		boolean biomes = dev.countercraft.client.shaders.CcShaders.biomeBased();
		List<dev.countercraft.client.shaders.CcShaders.Preset> pack = new ArrayList<>();
		List<dev.countercraft.client.shaders.CcShaders.Preset> mine = new ArrayList<>();
		for (var p : dev.countercraft.client.shaders.CcShaders.presets()) {
			if (!dev.countercraft.client.shaders.CcShaders.BIOME_BASED.equals(p.values().get(dev.countercraft.client.shaders.CcShaders.LOOK))) {
				(p.builtIn() ? pack : mine).add(p);
			} else if (!p.builtIn()) {
				mine.add(p);
			}
		}
		y = toggle("Biome-Based", "The biome you're in picks the map: deserts and badlands Dust II, snow, ice and peaks Nuke, savannas and "
				+ "beaches Mirage, jungles and swamps Ancient, the rest Cobblestone. Walking from one into another fades between them. "
				+ "Off: one map everywhere (the buttons below)", biomes, v -> {
					dev.countercraft.client.shaders.CcShaders.setBiomeBased(v);
					rebuildWidgets();
				}, y);
		String here = biomes ? dev.countercraft.client.shaders.CcShaders.hereName() : null;
		int gap = 4;
		int w = (contentW() - gap * (pack.size() - 1)) / Math.max(1, pack.size());
		for (int i = 0; i < pack.size(); i++) {
			var p = pack.get(i);
			// gold: the one in use; soft gold: the one Biome-Based gives where you are
			int color = p.equals(current) ? ACCENT : p.name().equals(here) ? 0xC8A86A : 0xFFFFFF;
			Button b = Button.builder(Component.literal(p.name()).withColor(color), btn -> {
				dev.countercraft.client.shaders.CcShaders.apply(p);
				status = Component.literal("Shaders: " + p.name());
				rebuildWidgets();
			}).bounds(contentX() + i * (w + gap), 0, w, 20).build();
			b.setTooltip(Tooltip.create(Component.literal("CS:GO's " + p.name() + " daylight: its sun, shade, sky, haze and colour. Your shadow, "
					+ "ambient occlusion, water reflection and FXAA settings stay as they are")));
			place(b, y);
		}
		y += ROW;
		for (var p : mine) {
			labels.add(new Label(p.name(), y + 6, p.equals(current) ? ACCENT : TEXT, false));
			int half = (controlW() - 4) / 2;
			place(Button.builder(Component.literal("Apply"), btn -> {
				dev.countercraft.client.shaders.CcShaders.apply(p);
				status = Component.literal("Shaders: " + p.name());
				rebuildWidgets();
			}).bounds(controlX(), 0, half, 20).build(), y);
			place(Button.builder(Component.literal("Delete").withColor(0xE07070), btn -> {
				dev.countercraft.client.shaders.CcShaders.delete(p);
				status = Component.literal("Deleted the preset \"" + p.name() + "\"");
				rebuildWidgets();
			}).bounds(controlX() + half + 4, 0, controlW() - half - 4, 20).build(), y);
			y += ROW;
		}
		String inUse = current != null ? current.name() + (current.builtIn() ? "" : " (yours)")
				: dev.countercraft.client.shaders.CcShaders.lookName() + ", changed";
		y = note("In use: " + inUse + (here != null && current != null && !current.builtIn() ? ", Biome-Based" : "")
				+ (here != null ? " (here: " + here + ")" : "") + (current == null ? ". Save it to keep it as a preset." : ""), y);
		var name = new net.minecraft.client.gui.components.EditBox(font, contentX(), 0, contentW() - controlW() - 8, 20,
				Component.literal("Preset name"));
		name.setMaxLength(24);
		name.setHint(Component.literal("Name your preset").withColor(DIM));
		name.setValue(presetName);
		name.setResponder(v -> presetName = v);
		place(name, y);
		Button save = Button.builder(Component.literal("Save as Preset"), btn -> {
			String why = dev.countercraft.client.shaders.CcShaders.save(presetName);
			status = Component.literal(why != null ? why : "Saved the preset \"" + presetName.strip() + "\"");
			if (why == null) {
				presetName = "";
			}
			rebuildWidgets();
		}).bounds(controlX(), 0, controlW(), 20).build();
		save.setTooltip(Tooltip.create(Component.literal("Every look option as it's set now (the quality ones stay out), under this name. "
				+ "A preset of yours with the same name is replaced")));
		place(save, y);
		return y + ROW;
	}

	/** A shader option's value as the slider shows it: degrees, blocks, the shadow map's size, else a percentage. */
	private static String shaderValue(String name, String value) {
		double v;
		try {
			v = Double.parseDouble(value);
		} catch (NumberFormatException e) {
			return value;
		}
		return switch (name) {
			case "sunPathRotation" -> Math.round(v) + "°";
			case "shadowDistance" -> Math.round(v) + " blocks";
			case "shadowMapResolution" -> Math.round(v) + " px";
			case "WARMTH", "SUN_WARMTH" -> (v > 0 ? "+" : "") + Math.round(v * 100) + "%";
			default -> Math.round(v * 100) + "%";
		};
	}

	private void setTab(int t) {
		if (t == CROSSHAIRS) {
			minecraft.gui.setScreen(new CrosshairScreen(this));
			return;
		}
		tab = t;
		scroll = 0;
		status = Component.empty();
		rebuildWidgets();
	}

	// ---------------------------------------------------------------- drawing

	@Override
	public void extractBackground(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
		int px = panelX();
		int pw = panelW();
		if (!inWorld()) {
			super.extractBackground(g, mouseX, mouseY, delta);
			g.fill(0, 0, width, height, 0xB0080A0C);
		} else if (!showsWeapon()) {
			g.fill(0, 0, width, height, 0xA0000000);
		}
		// panel, sidebar and the header strip
		g.fill(px, panelTop(), px + pw, panelBottom(), 0xE6121518);
		g.fill(px, panelTop(), px + sidebarW(), panelBottom(), 0xF00B0D10);
		g.fill(px, panelTop() - 1, px + pw, panelTop(), 0xFF2A2F36);
		g.fill(px, panelBottom(), px + pw, panelBottom() + 1, 0xFF2A2F36);
		g.fill(px, panelTop(), px + 2, panelBottom(), ACCENT);
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
		int px = panelX();
		// title
		var pose = g.pose();
		pose.pushMatrix();
		pose.translate(px, 12);
		pose.scale(1.5f, 1.5f);
		g.text(font, "COUNTER-CRAFT 2", 0, 0, TEXT, true);
		pose.popMatrix();
		g.text(font, "OPTIONS", px + Math.round(font.width("COUNTER-CRAFT 2") * 1.5f) + 8, 16, ACCENT, true);
		// sidebar tabs
		for (int i = 0; i < TABS.length; i++) {
			int ty = panelTop() + 8 + i * 22;
			boolean hover = mouseX >= px && mouseX < px + sidebarW() && mouseY >= ty && mouseY < ty + 20;
			boolean selected = i == tab;
			if (selected) {
				g.fill(px + 2, ty, px + sidebarW(), ty + 20, 0x40DCB45A);
				g.fill(px + 2, ty, px + 4, ty + 20, ACCENT);
			} else if (hover) {
				g.fill(px + 2, ty, px + sidebarW(), ty + 20, 0x20FFFFFF);
			}
			String name = i == CROSSHAIRS ? TABS[i] + " →" : TABS[i];
			g.text(font, name, px + 12, ty + 6, selected ? 0xFFFFFFFF : hover ? TEXT : DIM, selected);
		}
		// content title
		int cx = contentX();
		g.text(font, TAB_TITLES[tab], cx, panelTop() + 10, TEXT, true);
		g.fill(cx, panelTop() + 22, cx + contentW(), panelTop() + 23, 0xFF2A2F36);
		// rows
		g.enableScissor(cx, rowsTop() - 2, cx + contentW(), rowsBottom() + 2);
		for (Label l : labels) {
			int ly = rowsTop() + l.y() - scroll;
			if (ly < rowsTop() - 10 || ly > rowsBottom()) {
				continue;
			}
			if (l.note()) {
				g.text(font, l.text(), cx, ly, l.color(), l.color() != DIM);
				if (l.color() == ACCENT) {
					g.fill(cx + font.width(l.text()) + 6, ly + 4, cx + contentW(), ly + 5, 0x30DCB45A);
				}
			} else if (l.value()) {
				g.text(font, l.text(), controlX(), ly, l.color(), true);
			} else {
				String t = font.plainSubstrByWidth(l.text(), controlX() - cx - 8);
				g.text(font, t, cx, ly, l.color(), true);
			}
		}
		g.disableScissor();
		// scroll bar
		if (maxScroll() > 0) {
			int track = rowsBottom() - rowsTop();
			int bar = Math.max(16, track * track / (track + maxScroll()));
			int by = rowsTop() + (track - bar) * scroll / maxScroll();
			int sx = panelX() + panelW() - 6;
			g.fill(sx, rowsTop(), sx + 3, rowsBottom(), 0x30FFFFFF);
			g.fill(sx, by, sx + 3, by + bar, 0xA0DCB45A);
		}
		g.centeredText(font, status, width / 2, height - 42 + 2, 0xFFBFBFBF);
		super.extractRenderState(g, mouseX, mouseY, delta);
		if (gpuWarning) {
			warning(g, mouseX, mouseY, delta);
		}
	}

	// ---------------------------------------------------------------- GPU Player Rendering warning

	private static final int WARN_W = 320;
	private static final Component WARN_TITLE = Component.literal("WARNING — GPU Player Rendering").withStyle(net.minecraft.ChatFormatting.BOLD);
	private static final Component WARN_LOSS = Component.literal("Disabling GPU rendering for players may cause ")
			.append(Component.literal("SIGNIFICANT performance loss").withStyle(net.minecraft.ChatFormatting.BOLD))
			.append(", especially when multiple Counter-Strike agents are visible.");
	private static final Component WARN_FALLBACK = Component.literal(
			"If GPU rendering fails or becomes unavailable, Counter-Craft 2 will automatically switch to CPU rendering and notify you.");

	/** The warning box {x, y, w, h}: centred, as tall as its wrapped text. */
	private int[] warnBox() {
		int w = Math.min(WARN_W, width - 24);
		int textW = w - 24;
		int h = 12 + 14 + 6 + font.split(WARN_LOSS, textW).size() * 10 + 6 + font.split(WARN_FALLBACK, textW).size() * 10 + 12 + 20 + 10;
		return new int[] {(width - w) / 2, (height - h) / 2, w, h};
	}

	private void warning(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
		g.nextStratum();
		g.fill(0, 0, width, height, 0xA0000000);
		int[] b = warnBox();
		int x = b[0];
		int y = b[1];
		g.fill(x, y, x + b[2], y + b[3], 0xF5141619);
		g.outline(x, y, b[2], b[3], 0xFF3A3F46);
		g.fill(x, y, x + 2, y + b[3], 0xFFE05050);
		int tx = x + 12;
		int ty = y + 12;
		g.text(font, "⚠", tx, ty, 0xFFE05050, false);
		g.text(font, WARN_TITLE, tx + 14, ty, 0xFFFFFFFF, false);
		ty += 14 + 6;
		for (var line : font.split(WARN_LOSS, b[2] - 24)) {
			g.text(font, line, tx, ty, 0xFFD0D0D0, false);
			ty += 10;
		}
		ty += 6;
		for (var line : font.split(WARN_FALLBACK, b[2] - 24)) {
			g.text(font, line, tx, ty, 0xFFD0D0D0, false);
			ty += 10;
		}
		warnCancel.extractRenderState(g, mouseX, mouseY, delta);
		warnDisable.extractRenderState(g, mouseX, mouseY, delta);
	}

	@Override
	public boolean mouseClicked(MouseButtonEvent e, boolean doubleClick) {
		if (gpuWarning) {
			super.mouseClicked(e, doubleClick); // only the warning's buttons are active
			return true;
		}
		if (e.button() == com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_LEFT) {
			int px = panelX();
			for (int i = 0; i < TABS.length; i++) {
				int ty = panelTop() + 8 + i * 22;
				if (e.x() >= px && e.x() < px + sidebarW() && e.y() >= ty && e.y() < ty + 20) {
					setTab(i);
					minecraft.getSoundManager().play(net.minecraft.client.resources.sounds.SimpleSoundInstance.forUI(
							net.minecraft.sounds.SoundEvents.UI_BUTTON_CLICK, 1f));
					return true;
				}
			}
		}
		return super.mouseClicked(e, doubleClick);
	}

	@Override
	public boolean mouseScrolled(double mx, double my, double dx, double dy) {
		if (gpuWarning) {
			return true;
		}
		if (maxScroll() > 0 && mx >= contentX() && mx < panelX() + panelW() && my >= rowsTop() && my < rowsBottom()) {
			scroll = (int) Math.max(0, Math.min(maxScroll(), scroll - dy * ROW));
			layout();
			return true;
		}
		return super.mouseScrolled(mx, my, dx, dy);
	}

	@Override
	public void onClose() {
		if (gpuWarning) {
			gpuWarning = false; // Escape: the same as Cancel
			rebuildWidgets();
			return;
		}
		CcOptions.save();
		minecraft.gui.setScreen(parent);
	}
}
