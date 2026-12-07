package dev.countercraft.client.waypoint;

import dev.countercraft.waypoint.Waypoint;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.Vec3;

/**
 * Quick Waypoint (hold the ping key): a small panel in the CC2 menus' style, over the paused game: a name (what was pinged,
 * ready to type over), an icon (what was pinged first, then Counter-Craft's own) and a colour. Enter saves, Esc cancels;
 * the waypoint key opens every option.
 */
public final class QuickWaypointScreen extends Screen {
	private static final int W = 332;
	private static final int H = 206;
	private final Vec3 at;
	private final String dim;
	private final String suggestedName;
	private String icon;
	private int color;
	private EditBox name;
	private final WaypointUi.Grid grid = new WaypointUi.Grid(10, 2, 22);

	QuickWaypointScreen(Vec3 at, String dim, String name, String icon) {
		super(Component.literal("Quick Waypoint"));
		this.at = at;
		this.dim = dim;
		this.suggestedName = name;
		this.icon = icon;
		// a new colour each time (round the palette), so waypoints made one after another tell apart
		long mine = WaypointClient.all().stream().filter(WaypointClient::mayEdit).count();
		this.color = WaypointUi.PALETTE[(int) (mine % WaypointUi.PALETTE.length)];
	}

	private int px() {
		return (width - W) / 2;
	}

	private int py() {
		return (height - H) / 2;
	}

	@Override
	protected void init() {
		int x = px();
		int y = py();
		String typed = name != null ? name.getValue() : suggestedName;
		name = new EditBox(font, x + 64, y + 30, W - 78, 18, Component.literal("Name"));
		name.setMaxLength(Waypoint.NAME_MAX);
		name.setValue(typed);
		name.moveCursorToEnd(false);
		name.setHighlightPos(0);
		addRenderableWidget(name);
		setInitialFocus(name);
		List<String> icons = new ArrayList<>();
		icons.add(icon);
		WaypointIcons.own().stream().filter(i -> !i.equals(icon)).forEach(icons::add);
		grid.x = x + 64;
		grid.y = y + 58;
		grid.set(icons);
		addRenderableWidget(Button.builder(Component.literal("Cancel"), b -> onClose()).bounds(x + W - 172, y + H - 28, 76, 20).build());
		addRenderableWidget(Button.builder(Component.literal("Save"), b -> save()).bounds(x + W - 90, y + H - 28, 76, 20).build());
	}

	private void save() {
		var me = minecraft.player;
		if (me != null) {
			WaypointClient.save(new Waypoint(UUID.randomUUID(), me.getUUID(), me.getName().getString(), name.getValue(), icon, color, dim, at.x, at.y, at.z));
		}
		onClose();
	}

	@Override
	public void extractBackground(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
		WaypointUi.panel(g, width, height, px(), py(), W, H, true);
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
		int x = px();
		int y = py();
		g.text(font, "QUICK WAYPOINT", x + 12, y + 10, WaypointUi.ACCENT, true);
		String more = "[" + WaypointClient.MENU.getTranslatedKeyMessage().getString() + "] all waypoints";
		g.text(font, more, x + W - 12 - font.width(more), y + 10, WaypointUi.DIM, true);
		g.text(font, "Name", x + 12, y + 35, WaypointUi.TEXT, true);
		g.text(font, "Icon", x + 12, y + 64, WaypointUi.TEXT, true);
		g.text(font, "Colour", x + 12, y + 122, WaypointUi.TEXT, true);
		String hover = grid.draw(g, icon, 0xFF000000 | color, mouseX, mouseY);
		WaypointUi.swatches(g, x + 64, y + 120, 12, 3, WaypointUi.PALETTE.length, color);
		// what it'll look like, and where
		int bx = x + 22;
		int by = y + H - 18;
		g.fill(bx - 9, by - 9, bx + 9, by + 9, 0xC0000000);
		g.fill(bx - 8, by - 8, bx + 8, by + 8, 0xFF000000 | color);
		WaypointIcons.draw(g, icon, bx - 6, by - 6, 12, 0xFFFFFFFF);
		double dist = minecraft.player == null ? 0 : minecraft.player.position().distanceTo(at);
		g.text(font, String.format("%d, %d, %d  ·  %d m", Math.round(at.x), Math.round(at.y), Math.round(at.z), Math.round(dist)), bx + 14, by - 4,
				WaypointUi.DIM, true);
		super.extractRenderState(g, mouseX, mouseY, delta);
		if (hover != null) {
			g.setTooltipForNextFrame(font, Component.literal(WaypointIcons.name(hover)), mouseX, mouseY);
		}
	}

	@Override
	public boolean mouseClicked(MouseButtonEvent e, boolean doubleClick) {
		String hit = grid.at(e.x(), e.y());
		if (hit != null) {
			icon = hit;
			return true;
		}
		int c = WaypointUi.swatchAt(e.x(), e.y(), px() + 64, py() + 120, 12, 3, WaypointUi.PALETTE.length);
		if (c >= 0) {
			color = c;
			return true;
		}
		return super.mouseClicked(e, doubleClick);
	}

	@Override
	public boolean mouseScrolled(double mx, double my, double dx, double dy) {
		return grid.scroll(mx, my, dy) || super.mouseScrolled(mx, my, dx, dy);
	}

	@Override
	public boolean keyPressed(KeyEvent e) {
		if (e.key() == com.mojang.blaze3d.platform.InputConstants.KEY_RETURN || e.key() == com.mojang.blaze3d.platform.InputConstants.KEY_NUMPADENTER) {
			save();
			return true;
		}
		return super.keyPressed(e);
	}

	@Override
	public boolean isPauseScreen() {
		return true;
	}
}
