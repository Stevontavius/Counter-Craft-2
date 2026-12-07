package dev.countercraft.client.crosshair;

import dev.countercraft.CounterCraft;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

/**
 * CS2's crosshair editor (settings_crosshair.xml) in the CC2 Options panel's style (CcOptionsScreen: dark panel, gold
 * accent, sections, labels left and controls right): a live preview on CS2's own editor backgrounds (arrows switch map,
 * "Dynamic Preview" sweeps the spread like CS2's), the style list in CS2's order, and only the options CS2 shows for the
 * chosen style (settingsmenu_crosshair.js), scrolling when they don't fit. Colours use an HSV picker with alpha and a hex
 * box. Pauses the game (singleplayer), like the options. Open with /cs_crosshair or the key in Controls.
 */
public final class CrosshairScreen extends Screen {
	private static final int[] STYLE_ORDER = {4, 3, 8, 6, 9, 0, 1, 2, 5, 7};
	private static final String[] STYLE_NAMES = {"Dynamic Cross", "Dynamic Circle", "Dynamic Cross (Classic)", "Static Circle", "Static Cross",
			"Dynamic Cross (Legacy/Shot Feedback)", "Dot Only", "Dynamic Quadrant", "Static Square", "Static Quadrant"};
	private static final String[] BACKGROUNDS = {"dust2", "mirage", "inferno", "nuke", "ancient", "anubis", "cache"};
	private static final String[] BACKGROUND_NAMES = {"Dust II", "Mirage", "Inferno", "Nuke", "Ancient", "Anubis", "Cache"};
	/** CcOptionsScreen's colours and row height. */
	private static final int ACCENT = 0xFFDCB45A;
	private static final int TEXT = 0xFFE8E8E8;
	private static final int DIM = 0xFF8C9096;
	private static final int LINE = 0xFF2A2F36;
	private static final int ROW = 24;
	private static boolean openNext;

	private final Screen parent;
	private final Map<String, Float> undo;
	private int bg;
	private boolean dynamicPreview = true;
	private ColorPicker picker;
	/** The "Import from CS2" share code box, while open. */
	private EditBox codeBox;
	private boolean importing;
	private String pickerPrefix;
	private Component status = Component.empty();
	private long opened = System.nanoTime();
	/** The settings column: its labels and colour swatches (unscrolled y), how far it's scrolled, how tall it is. */
	private final List<Row> rows = new ArrayList<>();
	/** The settings widgets' unscrolled y (init places them once the column is laid out). */
	private final Map<AbstractWidget, Integer> placedY = new java.util.IdentityHashMap<>();
	private int scroll;
	private int contentHeight;

	/** A settings row's label (or a section heading), and the colour cvar prefix whose swatch it shows (or null). */
	private record Row(String text, int y, boolean section, String swatch) {
	}

	public CrosshairScreen(Screen parent) {
		super(Component.literal("Crosshair"));
		this.parent = parent;
		this.undo = CrosshairSettings.snapshot();
	}

	/** Open on the next client tick (from a chat command, whose screen closes first). */
	public static void openLater() {
		openNext = true;
	}

	public static void tick(Minecraft mc) {
		if (openNext) {
			openNext = false;
			mc.gui.setScreen(new CrosshairScreen(null));
		}
	}

	// ---------------------------------------------------------------- geometry (CcOptionsScreen's panel)

	private int panelW() {
		return Math.min(width - 24, 640);
	}

	private int panelX() {
		return (width - panelW()) / 2;
	}

	private int panelTop() {
		return 36;
	}

	private int panelBottom() {
		return height - 36;
	}

	/** The preview column: left half of the panel, at most 300 wide. */
	private int previewX() {
		return panelX() + 14;
	}

	private int previewW() {
		return Math.min(300, (panelW() - 40) / 2);
	}

	private int previewH() {
		return previewW() * 9 / 16;
	}

	private int previewY() {
		return panelTop() + 30;
	}

	/** The settings column, right of the preview. */
	private int rowsX() {
		return previewX() + previewW() + 16;
	}

	private int rowsW() {
		return panelX() + panelW() - 14 - rowsX();
	}

	private int rowsTop() {
		return panelTop() + 12;
	}

	/** Above the action buttons along the panel's foot. */
	private int rowsBottom() {
		return panelBottom() - 38;
	}

	private int controlW() {
		return Math.min(150, rowsW() / 2);
	}

	private int controlX() {
		return rowsX() + rowsW() - controlW();
	}

	private int maxScroll() {
		return Math.max(0, contentHeight - (rowsBottom() - rowsTop()));
	}

	@Override
	protected void init() {
		rows.clear();
		placedY.clear();
		int style = CrosshairSettings.i("cl_crosshairstyle");
		int pw = previewW();
		int ph = previewH();
		// preview: the map arrows on its edges, the dynamic preview toggle under it
		int px = previewX();
		int py = previewY();
		addRenderableWidget(Button.builder(Component.literal("<"), b -> bg = (bg + BACKGROUNDS.length - 1) % BACKGROUNDS.length)
				.bounds(px + 4, py + ph / 2 - 10, 16, 20).build());
		addRenderableWidget(Button.builder(Component.literal(">"), b -> bg = (bg + 1) % BACKGROUNDS.length)
				.bounds(px + pw - 20, py + ph / 2 - 10, 16, 20).build());
		addRenderableWidget(Button.builder(onOff(dynamicPreview), b -> {
			dynamicPreview = !dynamicPreview;
			rebuildWidgets();
		}).bounds(px + pw - 60, py + ph + 22, 60, 20).build());

		// settings, CS2's order: style, colour, size, the style's own, behaviour
		int y = 0;
		y = section("STYLE", y);
		y = cycle("Crosshair Style", STYLE_NAMES[style], b -> {
			int k = 0;
			for (int i = 0; i < STYLE_ORDER.length; i++) {
				if (STYLE_ORDER[i] == style) {
					k = i;
				}
			}
			CrosshairSettings.set("cl_crosshairstyle", STYLE_ORDER[(k + 1) % STYLE_ORDER.length]);
			rebuildWidgets();
		}, y);
		y = section("COLOR", y);
		y = colorRow("Crosshair Color", "cl_crosshaircolor", y);
		int outline = CrosshairSettings.i("cl_crosshair_drawoutline");
		y = cycle("Outline", outline == 1 ? "Full Outline" : outline == 2 ? "Half Outline" : "No Outline", b -> {
			int o = CrosshairSettings.i("cl_crosshair_drawoutline");
			CrosshairSettings.set("cl_crosshair_drawoutline", o == 1 ? 2 : o == 2 ? 0 : 1);
			rebuildWidgets();
		}, y);
		if (outline != 0) {
			y = colorRow("Outline Color", "cl_crosshairoutline", y);
		}
		// per-style options (CS2: SettingsMenuCrosshairSettings.OnCrosshairStyleChange)
		boolean dot = style != 6;
		boolean gap = style == 0 || style == 3 || style == 4 || style == 5 || style == 7 || style == 8 || style == 9;
		boolean classicGap = style == 2;
		boolean length = style == 0 || style == 2 || style == 4 || style == 5 || style == 7;
		boolean tStyle = length;
		boolean spreadLimit = style == 0 || style == 1 || style == 7;
		boolean split = style == 2;
		boolean quad = style == 9;
		y = section("SIZE", y);
		y = slider("Thickness", "cl_crosshair_thickness", 0, 32, 0, y);
		if (length) {
			y = slider("Length", "cl_crosshair_length", 0, 255, 0, y);
		}
		if (gap) {
			y = slider("Gap", "cl_crosshair_gap", 0, 128, 0, y);
		}
		if (classicGap) {
			y = slider("Gap", "cl_crosshair_gap", -10, 128, 0, y);
		}
		if (dot) {
			y = toggle("Center Dot", "cl_crosshairdot", y);
		}
		if (tStyle) {
			y = toggle("T Style", "cl_crosshair_t", y);
		}
		if (spreadLimit || split || quad) {
			y = section(quad ? "QUADRANTS" : "DYNAMIC SPREAD", y);
		}
		if (spreadLimit) {
			y = slider("Spread Limit", "cl_crosshair_dynamic_spread_limit", 0, 255, 0, y);
		}
		if (split) {
			y = slider("Split Distance", "cl_crosshair_dynamic_splitdist", 0, 127, 0, y);
			y = slider("Inner Split Alpha", "cl_crosshair_dynamic_splitalpha_innermod", 0, 1, 2, y);
			y = slider("Outer Split Alpha", "cl_crosshair_dynamic_splitalpha_outermod", 0.3f, 1, 2, y);
			y = slider("Split Size Ratio", "cl_crosshair_dynamic_maxdist_splitratio", 0, 1, 2, y);
		}
		if (quad) {
			y = slider("Quadrant Size", "cl_crosshair_dynamic_maxdist_splitratio", 0, 1, 2, y);
		}
		y = section("BEHAVIOUR", y);
		y = toggle("Follow Recoil", "cl_crosshair_recoil", y);
		contentHeight = y;
		scroll = Math.max(0, Math.min(scroll, maxScroll()));
		placedY.forEach((w, uy) -> {
			int sy = rowsTop() + uy - scroll;
			w.setY(sy);
			w.visible = sy >= rowsTop() - 2 && sy + w.getHeight() <= rowsBottom() + 2;
		});

		// actions, along the panel's foot
		int by = panelBottom() - 27;
		int bx = panelX() + 14;
		addRenderableWidget(Button.builder(Component.literal("Import Code"), b -> {
			importing = true;
			rebuildWidgets();
		}).bounds(bx, by, 90, 20).build());
		addRenderableWidget(Button.builder(Component.literal("Undo Changes"), b -> {
			CrosshairSettings.restore(undo);
			rebuildWidgets();
		}).bounds(bx + 94, by, 90, 20).build());
		addRenderableWidget(Button.builder(Component.literal("Reset"), b -> {
			CrosshairSettings.resetAll();
			rebuildWidgets();
		}).bounds(bx + 188, by, 60, 20).build());
		addRenderableWidget(Button.builder(Component.literal("Done"), b -> onClose()).bounds(panelX() + panelW() - 14 - 80, by, 80, 20).build());
		if (picker != null) {
			picker = new ColorPicker(pickerPrefix, width / 2 - 110, height / 2 - 80);
			for (AbstractWidget wdg : picker.widgets()) {
				addRenderableWidget(wdg);
			}
		}
		if (importing) {
			// CS2's "Import crosshair code" box: paste a share code (CS2: Settings > Game > Crosshair > Share or Import)
			int ix = width / 2 - 150;
			int iy = height / 2 - 30;
			String old = codeBox == null ? clipboardCode() : codeBox.getValue();
			codeBox = new EditBox(font, ix + 8, iy + 22, 284, 20, Component.literal("Crosshair code"));
			codeBox.setMaxLength(64);
			codeBox.setHint(Component.literal("CS... or CSGO-xxxxx-xxxxx-xxxxx-xxxxx-xxxxx").withColor(0xFF7A7A7A));
			codeBox.setValue(old);
			addRenderableWidget(codeBox);
			setInitialFocus(codeBox);
			addRenderableWidget(Button.builder(Component.literal("Import"), b -> importCode()).bounds(ix + 8, iy + 48, 138, 20).build());
			addRenderableWidget(Button.builder(Component.literal("Cancel"), b -> {
				importing = false;
				codeBox = null;
				rebuildWidgets();
			}).bounds(ix + 154, iy + 48, 138, 20).build());
		}
	}

	private <W extends AbstractWidget> W place(W w, int y) {
		placedY.put(w, y);
		return addRenderableWidget(w);
	}

	private int section(String text, int y) {
		if (y > 0) {
			y += 4;
		}
		rows.add(new Row(text, y + 6, true, null));
		return y + 20;
	}

	private int cycle(String label, String value, Button.OnPress press, int y) {
		rows.add(new Row(label, y + 6, false, null));
		place(Button.builder(Component.literal(value), press).bounds(controlX(), 0, controlW(), 20).build(), y);
		return y + ROW;
	}

	/** A colour: its swatch (its alpha over a checkerboard) left of the button that opens the picker. */
	private int colorRow(String label, String prefix, int y) {
		rows.add(new Row(label, y + 6, false, prefix));
		int a = Math.round(CrosshairSettings.i(prefix + "_a") * 100 / 255f);
		String hex = String.format("#%02X%02X%02X  %d%%", CrosshairSettings.i(prefix + "_r"), CrosshairSettings.i(prefix + "_g"),
				CrosshairSettings.i(prefix + "_b"), a);
		place(Button.builder(Component.literal(hex), b -> openPicker(prefix)).bounds(controlX() + 24, 0, controlW() - 24, 20).build(), y);
		return y + ROW;
	}

	private static Component onOff(boolean on) {
		return Component.literal(on ? "ON" : "OFF").withColor(on ? 0x7ED37E : 0xE07070);
	}

	/** The clipboard, if it holds a crosshair code (so it's ready to import). */
	private String clipboardCode() {
		String c = minecraft.keyboardHandler.getClipboard().trim();
		return c.startsWith("CS") && c.length() < 64 ? c : "";
	}

	private void importCode() {
		try {
			CrosshairShareCode.Result r = CrosshairShareCode.decode(codeBox.getValue());
			r.cvars().forEach(CrosshairSettings::set);
			CrosshairSettings.save();
			status = Component.literal(r.approximate() ? "Imported an old CS:GO crosshair code (sizes converted approximately)" : "Crosshair imported from CS2 code");
			importing = false;
			codeBox = null;
		} catch (CrosshairShareCode.InvalidCode e) {
			status = Component.literal(e.getMessage()).withColor(0xFFFF5050);
		}
		rebuildWidgets();
	}

	private int slider(String label, String cvar, float min, float max, int decimals, int y) {
		rows.add(new Row(label, y + 6, false, null));
		place(new CvarSlider(controlX(), 0, controlW(), cvar, min, max, decimals), y);
		return y + ROW;
	}

	private int toggle(String label, String cvar, int y) {
		rows.add(new Row(label, y + 6, false, null));
		place(Button.builder(onOff(CrosshairSettings.i(cvar) != 0), b -> {
			CrosshairSettings.set(cvar, CrosshairSettings.i(cvar) != 0 ? 0 : 1);
			rebuildWidgets();
		}).bounds(controlX(), 0, controlW(), 20).build(), y);
		return y + ROW;
	}

	private void openPicker(String prefix) {
		pickerPrefix = prefix;
		picker = new ColorPicker(prefix, width / 2 - 110, height / 2 - 80);
		rebuildWidgets();
	}

	/** A section heading as the options draw them: gold, with a faint gold rule to the column's end. */
	private void heading(GuiGraphicsExtractor g, String text, int x, int y, int w) {
		g.text(font, text, x, y, ACCENT, true);
		g.fill(x + font.width(text) + 6, y + 4, x + w, y + 5, 0x30DCB45A);
	}

	/** A colour's swatch, 20 x 20: its alpha over a checkerboard, in a frame. */
	private void swatch(GuiGraphicsExtractor g, String prefix, int x, int y) {
		g.fill(x, y, x + 20, y + 20, LINE);
		for (int i = 0; i < 3; i++) {
			for (int j = 0; j < 3; j++) {
				g.fill(x + 1 + i * 6, y + 1 + j * 6, x + 1 + (i + 1) * 6, y + 1 + (j + 1) * 6, (i + j) % 2 == 0 ? 0xFF8A8A8A : 0xFFCFCFCF);
			}
		}
		int col = CrosshairSettings.i(prefix + "_a") << 24 | CrosshairSettings.i(prefix + "_r") << 16 | CrosshairSettings.i(prefix + "_g") << 8
				| CrosshairSettings.i(prefix + "_b");
		g.fill(x + 1, y + 1, x + 19, y + 19, col);
	}

	@Override
	public boolean mouseScrolled(double mx, double my, double dx, double dy) {
		if (picker == null && !importing && maxScroll() > 0 && mx >= rowsX()) {
			scroll = Math.max(0, Math.min(maxScroll(), scroll - (int) Math.round(dy * ROW)));
			rebuildWidgets();
			return true;
		}
		return super.mouseScrolled(mx, my, dx, dy);
	}

	@Override
	public void extractBackground(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
		// CcOptionsScreen's: the world dimmed (or the menu background), the panel, its edges and gold stripe
		if (minecraft.level == null) {
			super.extractBackground(g, mouseX, mouseY, delta);
			g.fill(0, 0, width, height, 0xB0080A0C);
		} else {
			g.fill(0, 0, width, height, 0xA0000000);
		}
		int px = panelX();
		int pw = panelW();
		g.fill(px, panelTop(), px + pw, panelBottom(), 0xE6121518);
		g.fill(px, panelTop() - 1, px + pw, panelTop(), LINE);
		g.fill(px, panelBottom(), px + pw, panelBottom() + 1, LINE);
		g.fill(px, panelTop(), px + 2, panelBottom(), ACCENT);
		g.fill(px + 2, panelBottom() - 34, px + pw, panelBottom() - 33, LINE);
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
		int panelX = panelX();
		// title, as the options'
		var pose = g.pose();
		pose.pushMatrix();
		pose.translate(panelX, 12);
		pose.scale(1.5f, 1.5f);
		g.text(font, "COUNTER-CRAFT 2", 0, 0, TEXT, true);
		pose.popMatrix();
		g.text(font, "CROSSHAIR", panelX + Math.round(font.width("COUNTER-CRAFT 2") * 1.5f) + 8, 16, ACCENT, true);

		// the preview: its heading, the picture in a frame, the map's name and the dynamic preview toggle under it
		int pw = previewW();
		int ph = previewH();
		int px = previewX();
		int py = previewY();
		heading(g, "PREVIEW", px, py - 18, pw);
		Identifier tex = CounterCraft.id("textures/hud/crosshair_bg/" + BACKGROUNDS[bg] + ".png");
		g.fill(px - 1, py - 1, px + pw + 1, py + ph + 1, LINE);
		g.blit(RenderPipelines.GUI_TEXTURED, tex, px, py, 0f, 0f, pw, ph, pw, ph);
		g.text(font, BACKGROUND_NAMES[bg], px, py + ph + 6, DIM, true);
		g.text(font, "Dynamic Preview", px, py + ph + 28, TEXT, true);
		// the crosshair at its real in-game size, centred on the preview
		double gs = minecraft.getWindow().getGuiScale();
		float cx = (float) ((px + pw / 2.0) * gs);
		float cy = (float) ((py + ph / 2.0) * gs);
		int h = minecraft.getWindow().getHeight();
		float spread = 0f;
		float fire = 0f;
		if (dynamicPreview) {
			// CS2's dynamic preview: the spread swells and settles, like a short burst
			double t = ((System.nanoTime() - opened) / 1e9) % 2.0;
			double s = t < 0.6 ? t / 0.6 : Math.exp(-(t - 0.6) * 3);
			double vfov = Math.toRadians(minecraft.options.fov().get());
			double k = h / 2.0 / Math.tan(vfov / 2);
			spread = (float) (Math.tan(0.0070 + 0.03 * s) * k);
			fire = (float) (Math.tan(0.03 * s) * k);
		}
		CrosshairRenderer.drawPreview(g, new CrosshairGeometry.Frame(spread, fire, 0, 0, h), Math.round(cx), Math.round(cy), tex,
				(int) Math.round(px * gs), (int) Math.round(py * gs), (int) Math.round(pw * gs), (int) Math.round(ph * gs));

		// the settings column: section headings and labels (scrolled, clipped), colour swatches
		int rx = rowsX();
		g.enableScissor(rx, rowsTop() - 2, rx + rowsW(), rowsBottom() + 2);
		for (Row r : rows) {
			int ly = rowsTop() + r.y() - scroll;
			if (ly < rowsTop() - 10 || ly > rowsBottom()) {
				continue;
			}
			if (r.section()) {
				heading(g, r.text(), rx, ly, rowsW());
			} else {
				g.text(font, font.plainSubstrByWidth(r.text(), controlX() - rx - 8), rx, ly, TEXT, true);
				if (r.swatch() != null) {
					swatch(g, r.swatch(), controlX(), ly - 6);
				}
			}
		}
		g.disableScissor();
		if (maxScroll() > 0) {
			int track = rowsBottom() - rowsTop();
			int bar = Math.max(16, track * track / (track + maxScroll()));
			int by = rowsTop() + (track - bar) * scroll / maxScroll();
			int sx = panelX + panelW() - 6;
			g.fill(sx, rowsTop(), sx + 3, rowsBottom(), 0x30FFFFFF);
			g.fill(sx, by, sx + 3, by + bar, 0xA0DCB45A);
		}
		g.text(font, status, panelX + 14 + 254, panelBottom() - 21, 0xFFBFBFBF, true);
		super.extractRenderState(g, mouseX, mouseY, delta);
		if (picker != null) {
			picker.draw(g, font);
		}
		if (importing) {
			int ix = width / 2 - 150;
			int iy = height / 2 - 30;
			g.fill(0, 0, width, height, 0x90000000);
			g.fill(ix, iy, ix + 300, iy + 76, 0xF0121518);
			g.outline(ix, iy, 300, 76, LINE);
			g.fill(ix, iy, ix + 2, iy + 76, ACCENT);
			g.text(font, "IMPORT CROSSHAIR CODE", ix + 8, iy + 8, ACCENT, true);
			// the box and buttons draw again on top of the dimming
			for (var child : children()) {
				if (child instanceof AbstractWidget wdg && (wdg == codeBox || wdg.getY() == iy + 48)) {
					wdg.extractRenderState(g, mouseX, mouseY, delta);
				}
			}
		}
	}

	@Override
	public boolean mouseClicked(MouseButtonEvent e, boolean doubleClick) {
		if (importing) {
			for (var child : children()) {
				if (child instanceof AbstractWidget wdg && (wdg == codeBox || wdg.getY() == height / 2 - 30 + 48) && wdg.isMouseOver(e.x(), e.y())) {
					return super.mouseClicked(e, doubleClick);
				}
			}
			return true; // modal: nothing behind it
		}
		if (picker != null) {
			if (picker.click(e.x(), e.y())) {
				return true;
			}
			if (!picker.contains(e.x(), e.y())) {
				picker = null;
				rebuildWidgets();
				return true;
			}
		}
		return super.mouseClicked(e, doubleClick);
	}

	@Override
	public boolean keyPressed(net.minecraft.client.input.KeyEvent e) {
		if (importing && (e.key() == com.mojang.blaze3d.platform.InputConstants.KEY_RETURN || e.key() == com.mojang.blaze3d.platform.InputConstants.KEY_NUMPADENTER)) {
			importCode();
			return true;
		}
		return super.keyPressed(e);
	}

	@Override
	public boolean mouseDragged(MouseButtonEvent e, double dx, double dy) {
		if (picker != null && picker.drag(e.x(), e.y())) {
			return true;
		}
		return super.mouseDragged(e, dx, dy);
	}

	@Override
	public boolean mouseReleased(MouseButtonEvent e) {
		if (picker != null) {
			picker.release();
		}
		return super.mouseReleased(e);
	}

	@Override
	public void onClose() {
		CrosshairSettings.save();
		minecraft.gui.setScreen(parent);
	}

	@Override
	public boolean isPauseScreen() {
		return true; // (singleplayer: the game waits, as in the options)
	}

	/** A slider bound to a cvar, showing CS2's value (its label is the row's). */
	private static final class CvarSlider extends AbstractSliderButton {
		private final String cvar;
		private final float min;
		private final float max;
		private final int decimals;

		CvarSlider(int x, int y, int w, String cvar, float min, float max, int decimals) {
			super(x, y, w, 20, Component.empty(), (CrosshairSettings.get(cvar) - min) / (max - min));
			this.cvar = cvar;
			this.min = min;
			this.max = max;
			this.decimals = decimals;
			updateMessage();
		}

		private float current() {
			float v = (float) (min + value * (max - min));
			if (decimals == 0) {
				return Math.round(v);
			}
			float p = (float) Math.pow(10, decimals);
			return Math.round(v * p) / p;
		}

		@Override
		protected void updateMessage() {
			float v = current();
			setMessage(Component.literal(decimals == 0 ? Integer.toString(Math.round(v)) : String.format(java.util.Locale.ROOT, "%." + decimals + "f", v)));
		}

		@Override
		protected void applyValue() {
			CrosshairSettings.set(cvar, current());
		}
	}

	/** HSV colour picker with an alpha bar, hex box and the result swatch (CS2's context_menu_color_picker). */
	private final class ColorPicker {
		private static final int SV = 120;
		private final String prefix;
		private final int x;
		private final int y;
		private float hue;
		private float sat;
		private float val;
		private int dragging;
		private final EditBox hex;
		private final List<AbstractWidget> widgets = new ArrayList<>();

		ColorPicker(String prefix, int x, int y) {
			this.prefix = prefix;
			this.x = x;
			this.y = y;
			int r = CrosshairSettings.i(prefix + "_r");
			int g = CrosshairSettings.i(prefix + "_g");
			int b = CrosshairSettings.i(prefix + "_b");
			float[] hsv = java.awt.Color.RGBtoHSB(r, g, b, null);
			hue = hsv[0];
			sat = hsv[1];
			val = hsv[2];
			hex = new EditBox(font, x + 8, y + SV + 18, 70, 16, Component.literal("hex"));
			hex.setMaxLength(9);
			hex.setValue(hexValue());
			hex.setResponder(s -> {
				String t = s.startsWith("#") ? s.substring(1) : s;
				if (t.length() == 6 || t.length() == 8) {
					try {
						long v = Long.parseLong(t, 16);
						int a = t.length() == 8 ? (int) (v & 255) : CrosshairSettings.i(prefix + "_a");
						int rgb = (int) (t.length() == 8 ? v >> 8 : v);
						apply(rgb >> 16 & 255, rgb >> 8 & 255, rgb & 255, a, false);
					} catch (NumberFormatException ignored) {
						// keep typing
					}
				}
			});
			widgets.add(hex);
			widgets.add(Button.builder(Component.literal("OK"), btn -> {
				picker = null;
				rebuildWidgets();
			}).bounds(x + 180, y + SV + 16, 40, 20).build());
		}

		List<AbstractWidget> widgets() {
			return widgets;
		}

		boolean contains(double mx, double my) {
			return mx >= x - 4 && mx <= x + 224 && my >= y - 16 && my <= y + SV + 40;
		}

		private String hexValue() {
			return String.format("%02X%02X%02X%02X", CrosshairSettings.i(prefix + "_r"), CrosshairSettings.i(prefix + "_g"), CrosshairSettings.i(prefix + "_b"),
					CrosshairSettings.i(prefix + "_a"));
		}

		private void apply(int r, int g, int b, int a, boolean fromHsv) {
			CrosshairSettings.set(prefix + "_r", r);
			CrosshairSettings.set(prefix + "_g", g);
			CrosshairSettings.set(prefix + "_b", b);
			CrosshairSettings.set(prefix + "_a", a);
			if (!fromHsv) {
				float[] hsv = java.awt.Color.RGBtoHSB(r, g, b, null);
				hue = hsv[0];
				sat = hsv[1];
				val = hsv[2];
			}
		}

		private void fromHsv() {
			int rgb = java.awt.Color.HSBtoRGB(hue, sat, val);
			apply(rgb >> 16 & 255, rgb >> 8 & 255, rgb & 255, CrosshairSettings.i(prefix + "_a"), true);
			hex.setValue(hexValue());
		}

		boolean click(double mx, double my) {
			dragging = 0;
			if (mx >= x && mx < x + SV && my >= y && my < y + SV) {
				dragging = 1;
			} else if (mx >= x + SV + 8 && mx < x + SV + 22 && my >= y && my < y + SV) {
				dragging = 2;
			} else if (mx >= x + SV + 28 && mx < x + SV + 42 && my >= y && my < y + SV) {
				dragging = 3;
			}
			return dragging != 0 && drag(mx, my);
		}

		boolean drag(double mx, double my) {
			float fy = (float) Math.max(0, Math.min(1, (my - y) / SV));
			switch (dragging) {
				case 1 -> {
					sat = (float) Math.max(0, Math.min(1, (mx - x) / SV));
					val = 1 - fy;
					fromHsv();
				}
				case 2 -> {
					hue = fy;
					fromHsv();
				}
				case 3 -> {
					CrosshairSettings.set(prefix + "_a", Math.round((1 - fy) * 255));
					hex.setValue(hexValue());
				}
				default -> {
					return false;
				}
			}
			return true;
		}

		void release() {
			dragging = 0;
		}

		void draw(GuiGraphicsExtractor g, net.minecraft.client.gui.Font f) {
			g.fill(x - 6, y - 18, x + 228, y + SV + 42, 0xF0121518);
			g.outline(x - 6, y - 18, 234, SV + 60, LINE);
			g.fill(x - 6, y - 18, x - 4, y + SV + 42, ACCENT);
			g.text(f, prefix.endsWith("outline") ? "OUTLINE COLOR AND TRANSPARENCY" : "CROSSHAIR COLOR", x, y - 13, ACCENT, true);
			int cells = 30;
			float cs = SV / (float) cells;
			for (int i = 0; i < cells; i++) {
				for (int j = 0; j < cells; j++) {
					int rgb = java.awt.Color.HSBtoRGB(hue, (i + 0.5f) / cells, 1 - (j + 0.5f) / cells);
					g.fill(x + Math.round(i * cs), y + Math.round(j * cs), x + Math.round((i + 1) * cs), y + Math.round((j + 1) * cs), 0xFF000000 | rgb);
				}
			}
			for (int j = 0; j < SV; j++) {
				g.fill(x + SV + 8, y + j, x + SV + 22, y + j + 1, 0xFF000000 | java.awt.Color.HSBtoRGB(j / (float) SV, 1, 1));
				int a = Math.round((1 - j / (float) SV) * 255);
				int base = ((j / 6) % 2 == 0) ? 0xFF888888 : 0xFFCCCCCC;
				g.fill(x + SV + 28, y + j, x + SV + 42, y + j + 1, base);
				g.fill(x + SV + 28, y + j, x + SV + 42, y + j + 1, a << 24 | (java.awt.Color.HSBtoRGB(hue, sat, val) & 0xFFFFFF));
			}
			// markers and swatch
			int mx = x + Math.round(sat * SV);
			int my = y + Math.round((1 - val) * SV);
			g.fill(mx - 2, my - 2, mx + 3, my + 3, 0xFFFFFFFF);
			int hy = y + Math.round(hue * SV);
			g.fill(x + SV + 6, hy - 1, x + SV + 24, hy + 1, 0xFFFFFFFF);
			int ay = y + Math.round((1 - CrosshairSettings.i(prefix + "_a") / 255f) * SV);
			g.fill(x + SV + 26, ay - 1, x + SV + 44, ay + 1, 0xFFFFFFFF);
			int col = CrosshairSettings.i(prefix + "_a") << 24 | CrosshairSettings.i(prefix + "_r") << 16 | CrosshairSettings.i(prefix + "_g") << 8
					| CrosshairSettings.i(prefix + "_b");
			g.fill(x + SV + 50, y, x + 222, y + 40, 0xFFFFFFFF);
			g.fill(x + SV + 51, y + 1, x + 221, y + 39, col);
			g.text(f, "Hex RGBA", x + 84, y + SV + 22, 0xFFBFBFBF, true);
		}
	}
}
