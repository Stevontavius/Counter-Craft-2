package dev.countercraft.client.waypoint;

import dev.countercraft.client.radio.Pings;
import dev.countercraft.waypoint.Waypoint;
import java.util.ArrayList;
import java.util.Comparator;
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
 * Every waypoint (the waypoint key, Y), in the CC2 menus' style, over the paused game. On the left the world's waypoints,
 * grouped by who made them: show or hide each one (or everything a player made: their group's box), pick one to edit,
 * delete yours (click twice). On the right the one picked: its name, icon (Counter-Craft's own, CS2's, any mob's face,
 * any item or block, searchable), colour (the palette or any hex) and place: typed in, where you stand, where your
 * crosshair is, or picked with the mouse in the world behind the menu. Other players' waypoints are view-only (unless
 * you're an operator).
 */
public final class WaypointScreen extends Screen {
	private static final int ROW = 20;
	private static final String[] TABS = {"Icons", "CS2", "Mobs", "Items"};
	private final Screen parent;

	/** A list row: a player's group (w null) or one of their waypoints. */
	private record Row(Waypoint w, UUID owner, String ownerName, int count) {
	}

	private final List<Row> rows = new ArrayList<>();
	private int listScroll;
	/** The waypoint being edited (a working copy), and whether it has unsaved typing. */
	private Waypoint edit;
	private boolean dirty;
	/** A waypoint just made here, until the server's list has it. */
	private UUID pending;
	private UUID armedDelete;
	private long armedAt;
	private int tab;
	private EditBox name;
	private EditBox search;
	private EditBox hex;
	private EditBox ex;
	private EditBox ey;
	private EditBox ez;
	private final WaypointUi.Grid grid = new WaypointUi.Grid(12, 4, 22);
	/** Picking a place with the mouse: the menu out of the way, the world under the mouse. */
	private boolean picking;
	private Vec3 pickHover;
	/** Where the editor's sections start (laid out in init, scrolled), its full height and its scroll. */
	private int yName;
	private int yIcon;
	private int yColor;
	private int ySwatch;
	private int yPos;
	private int edContent;
	private int edScroll;

	public WaypointScreen(Screen parent) {
		super(Component.literal("Waypoints"));
		this.parent = parent;
	}

	// ---- geometry (the crosshair editor's panel) ----

	private int panelW() {
		return Math.min(width - 24, 700);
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

	private int listX() {
		return panelX() + 14;
	}

	/** The list takes about 40% of the panel (140 to 250 wide), the editor the rest. */
	private int listW() {
		return Math.max(140, Math.min(250, (panelW() - 46) * 2 / 5));
	}

	private int listTop() {
		return panelTop() + 12;
	}

	private int listBottom() {
		return panelBottom() - 38;
	}

	private int edX() {
		return listX() + listW() + 18;
	}

	private int edW() {
		return panelX() + panelW() - 14 - edX();
	}

	/** The editor's scrolled part: below its heading, down to the footer. */
	private int edTop() {
		return listTop() + 16;
	}

	private int maxEdScroll() {
		return Math.max(0, edContent - (listBottom() - edTop()));
	}

	private int swatchSize() {
		return Math.max(9, Math.min(14, (edW() - 3 * 15) / 16));
	}

	// ---- the list ----

	private void buildRows() {
		rows.clear();
		UUID me = minecraft.player == null ? null : minecraft.player.getUUID();
		List<Waypoint> all = new ArrayList<>(WaypointClient.all());
		all.sort(Comparator.comparing((Waypoint w) -> !w.owner().equals(me)).thenComparing(Waypoint::ownerName, String.CASE_INSENSITIVE_ORDER)
				.thenComparing(Waypoint::name, String.CASE_INSENSITIVE_ORDER));
		UUID last = null;
		for (int i = 0; i < all.size(); i++) {
			Waypoint w = all.get(i);
			if (!w.owner().equals(last)) {
				last = w.owner();
				UUID o = last;
				int n = (int) all.stream().filter(x -> x.owner().equals(o)).count();
				rows.add(new Row(null, w.owner(), w.ownerName(), n));
			}
			rows.add(new Row(w, w.owner(), w.ownerName(), 0));
		}
		listScroll = Math.max(0, Math.min(listScroll, maxListScroll()));
	}

	private int maxListScroll() {
		return Math.max(0, rows.size() * ROW - (listBottom() - listTop()));
	}

	/** The server's list changed: the rows again, and the waypoint being edited as the server has it now. */
	void refresh() {
		buildRows();
		if (edit != null) {
			Waypoint now = WaypointClient.all().stream().filter(w -> w.id().equals(edit.id())).findFirst().orElse(null);
			if (now != null) {
				pending = null;
				if (!dirty) {
					edit = now;
					rebuildWidgets();
				}
			} else if (!edit.id().equals(pending)) {
				edit = null; // deleted (here or by someone else)
				dirty = false;
				rebuildWidgets();
			}
		}
	}

	@Override
	protected void init() {
		buildRows();
		if (picking) {
			return; // nothing in the way of the world
		}
		int fy = panelBottom() - 28;
		addRenderableWidget(Button.builder(Component.literal("New waypoint"), b -> create()).bounds(listX(), fy, 110, 20).build());
		addRenderableWidget(Button.builder(Component.literal("Done"), b -> onClose()).bounds(panelX() + panelW() - 94, fy, 80, 20).build());
		if (edit == null) {
			return;
		}
		boolean can = WaypointClient.mayEdit(edit);
		addRenderableWidget(Button.builder(Component.literal("Delete"), b -> deleteEdited()).bounds(panelX() + panelW() - 182, fy, 80, 20).build()).active = can;
		int x = edX();
		int w = edW();
		edScroll = Math.max(0, edScroll);
		int top = edTop();
		int y = top - edScroll;
		List<net.minecraft.client.gui.components.AbstractWidget> scrolled = new ArrayList<>();
		yName = y;
		scrolled.add(name = box(x + 34, y, w - 34, 16, Waypoint.NAME_MAX, edit.name(), can, s -> {
			edit = new Waypoint(edit.id(), edit.owner(), edit.ownerName(), s, edit.icon(), edit.color(), edit.dim(), edit.x(), edit.y(), edit.z());
			dirty = true;
		}));
		y += 24;
		yIcon = y;
		y += 13;
		int tw = Math.min(54, w / 4);
		for (int i = 0; i < TABS.length; i++) {
			int t = i;
			Button b = addRenderableWidget(Button.builder(Component.literal(TABS[i]), btn -> {
				tab = t;
				grid.scroll = 0;
				rebuildWidgets();
			}).bounds(x + i * tw, y, tw - 3, 16).build());
			b.active = can && tab != i;
			scrolled.add(b);
		}
		y += 20;
		if (tab >= 2) {
			String q = search != null ? search.getValue() : "";
			search = box(x, y, w, 16, 40, q, can, s -> grid.set(icons()));
			search.setHint(Component.literal("Search " + (tab == 2 ? "mobs" : "items and blocks")));
			scrolled.add(search);
			y += 20;
		} else {
			search = null;
		}
		int cols = Math.max(6, (w - 8) / grid.cell);
		if (grid.cols != cols) {
			grid.cols = cols;
			grid.scroll = 0;
		}
		grid.x = x;
		grid.y = y;
		grid.set(icons());
		y += grid.height() + 10;
		yColor = y;
		y += 13;
		ySwatch = y;
		int ss = swatchSize();
		int per = WaypointUi.perRow(w - 70, ss, 3);
		int swRows = (WaypointUi.PALETTE.length + per - 1) / per;
		scrolled.add(hex = box(x + per * (ss + 3) + 6, y, Math.min(62, w - per * (ss + 3) - 6), 14, 7, String.format("%06X", edit.color()), can, s -> {
			String t = s.startsWith("#") ? s.substring(1) : s;
			if (t.length() == 6) {
				try {
					setColor(Integer.parseInt(t, 16), false);
				} catch (NumberFormatException ignored) {
					// keep typing
				}
			}
		}));
		y += swRows * (ss + 3) + 8;
		yPos = y;
		y += 13;
		int fw = (w - 30) / 3;
		scrolled.add(ex = box(x + 10, y, fw, 16, 12, num(edit.x()), can, s -> typedPos()));
		scrolled.add(ey = box(x + 20 + fw, y, fw, 16, 12, num(edit.y()), can, s -> typedPos()));
		scrolled.add(ez = box(x + 30 + 2 * fw, y, fw, 16, 12, num(edit.z()), can, s -> typedPos()));
		y += 30;
		int bw = (w - 8) / 3;
		Button mine = addRenderableWidget(Button.builder(Component.literal("My position"), b -> {
			if (minecraft.player != null) {
				place(minecraft.player.position());
			}
		}).bounds(x, y, bw, 18).build());
		Button aim = addRenderableWidget(Button.builder(Component.literal("Crosshair"), b -> {
			Vec3 at = Pings.underScreen(width / 2.0, height / 2.0, width, height);
			if (at != null) {
				place(at);
			}
		}).bounds(x + bw + 4, y, bw, 18).build());
		Button pick = addRenderableWidget(Button.builder(Component.literal("Pick in world"), b -> {
			commit();
			picking = true;
			rebuildWidgets();
		}).bounds(x + 2 * (bw + 4), y, bw, 18).build());
		for (Button b : List.of(mine, aim, pick)) {
			b.active = can;
			scrolled.add(b);
		}
		y += 22;
		edContent = y + edScroll - top;
		if (edScroll > maxEdScroll()) {
			edScroll = maxEdScroll();
			rebuildWidgets();
			return;
		}
		// scrolled out of the editor: hidden (and not clickable)
		for (var wdg : scrolled) {
			if (wdg.getY() < top - 1 || wdg.getY() + wdg.getHeight() > listBottom() + 1) {
				wdg.visible = false;
			}
		}
	}

	private EditBox box(int x, int y, int w, int h, int max, String value, boolean editable, java.util.function.Consumer<String> change) {
		EditBox b = new EditBox(font, x, y, w, h, Component.empty());
		b.setMaxLength(max);
		b.setValue(value);
		b.setEditable(editable);
		b.setResponder(change);
		return addRenderableWidget(b);
	}

	private static String num(double v) {
		return Math.abs(v - Math.round(v)) < 0.05 ? Long.toString(Math.round(v)) : String.format(java.util.Locale.ROOT, "%.1f", v);
	}

	private List<String> icons() {
		String q = search != null ? search.getValue() : "";
		return switch (tab) {
			case 1 -> WaypointIcons.cs2();
			case 2 -> WaypointIcons.mobs(q);
			case 3 -> WaypointIcons.items(q);
			default -> WaypointIcons.own();
		};
	}

	// ---- edits ----

	private void create() {
		commit();
		var me = minecraft.player;
		if (me == null) {
			return;
		}
		long mine = WaypointClient.all().stream().filter(w -> w.owner().equals(me.getUUID())).count();
		Waypoint w = new Waypoint(UUID.randomUUID(), me.getUUID(), me.getName().getString(), "Waypoint " + (mine + 1), Waypoint.DEFAULT_ICON,
				WaypointUi.PALETTE[(int) (mine % WaypointUi.PALETTE.length)], WaypointClient.dimension(), me.getX(), me.getY(), me.getZ());
		WaypointClient.save(w);
		pending = w.id();
		edit = w;
		dirty = false;
		rebuildWidgets();
	}

	private void select(Waypoint w) {
		commit();
		edScroll = 0;
		edit = w;
		dirty = false;
		rebuildWidgets();
	}

	/** Unsaved typing goes to the server. */
	private void commit() {
		if (edit != null && dirty && WaypointClient.mayEdit(edit)) {
			WaypointClient.save(edit);
		}
		dirty = false;
	}

	private void setColor(int rgb, boolean rebuild) {
		edit = new Waypoint(edit.id(), edit.owner(), edit.ownerName(), edit.name(), edit.icon(), rgb & 0xFFFFFF, edit.dim(), edit.x(), edit.y(), edit.z());
		dirty = true;
		if (rebuild) {
			commit();
			rebuildWidgets();
		}
	}

	private void typedPos() {
		try {
			double x = Double.parseDouble(ex.getValue());
			double y = Double.parseDouble(ey.getValue());
			double z = Double.parseDouble(ez.getValue());
			edit = edit.withPos(edit.dim(), x, y, z);
			dirty = true;
		} catch (NumberFormatException ignored) {
			// keep typing
		}
	}

	/** A new place (in this dimension), saved at once. */
	private void place(Vec3 at) {
		edit = edit.withPos(WaypointClient.dimension(), at.x, at.y, at.z);
		dirty = true;
		commit();
		rebuildWidgets();
	}

	private void deleteEdited() {
		if (edit != null && WaypointClient.mayEdit(edit)) {
			WaypointClient.delete(edit);
			edit = null;
			dirty = false;
			rebuildWidgets();
		}
	}

	// ---- drawing ----

	@Override
	public void extractBackground(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
		if (picking) {
			return; // the world as it is, to pick from
		}
		WaypointUi.panel(g, width, height, panelX(), panelTop(), panelW(), panelBottom() - panelTop(), true);
		g.fill(panelX() + 2, panelBottom() - 34, panelX() + panelW(), panelBottom() - 33, WaypointUi.LINE);
		g.fill(edX() - 9, listTop(), edX() - 8, listBottom(), WaypointUi.LINE);
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
		if (picking) {
			drawPicking(g, mouseX, mouseY);
			return;
		}
		int px = panelX();
		var pose = g.pose();
		pose.pushMatrix();
		pose.translate(px, 12);
		pose.scale(1.5f, 1.5f);
		g.text(font, "COUNTER-CRAFT 2", 0, 0, WaypointUi.TEXT, true);
		pose.popMatrix();
		g.text(font, "WAYPOINTS", px + Math.round(font.width("COUNTER-CRAFT 2") * 1.5f) + 8, 16, WaypointUi.ACCENT, true);
		String tooltip = drawList(g, mouseX, mouseY);
		String hover = null;
		if (edit == null) {
			g.text(font, rows.isEmpty() ? "No waypoints yet: make one, or hold the ping key on a spot" : "Pick a waypoint to edit it", edX(),
					listTop() + 4, WaypointUi.DIM, true);
		} else {
			boolean can = WaypointClient.mayEdit(edit);
			String head = can ? "WAYPOINT" : "BY " + edit.ownerName().toUpperCase(java.util.Locale.ROOT) + " (VIEW ONLY)";
			WaypointUi.heading(g, font, head, edX(), listTop(), edW() - 18);
			// the marker as it'll look, by the heading
			int bx = edX() + edW() - 7;
			int by = listTop() + 3;
			g.fill(bx - 7, by - 7, bx + 7, by + 7, 0xC0000000);
			g.fill(bx - 6, by - 6, bx + 6, by + 6, 0xFF000000 | edit.color());
			WaypointIcons.draw(g, edit.icon(), bx - 5, by - 5, 10, 0xFFFFFFFF);
			g.enableScissor(edX() - 2, edTop() - 1, edX() + edW() + 8, listBottom() + 1);
			g.text(font, "Name", edX(), yName + 4, WaypointUi.TEXT, true);
			WaypointUi.heading(g, font, "ICON", edX(), yIcon, edW());
			if (grid.y < listBottom() && grid.y + grid.height() > edTop()) {
				hover = grid.draw(g, edit.icon(), 0xFF000000 | edit.color(), mouseX, mouseY);
				if (mouseY < edTop() || mouseY > listBottom()) {
					hover = null;
				}
			}
			WaypointUi.heading(g, font, "COLOUR", edX(), yColor, edW());
			int ss = swatchSize();
			WaypointUi.swatches(g, edX(), ySwatch, ss, 3, WaypointUi.perRow(edW() - 70, ss, 3), edit.color());
			WaypointUi.heading(g, font, "POSITION", edX(), yPos, edW());
			int fw = (edW() - 30) / 3;
			g.text(font, "X", edX(), yPos + 17, WaypointUi.DIM, true);
			g.text(font, "Y", edX() + 10 + fw, yPos + 17, WaypointUi.DIM, true);
			g.text(font, "Z", edX() + 20 + 2 * fw, yPos + 17, WaypointUi.DIM, true);
			String dim = edit.dim().replace("minecraft:", "").replace('_', ' ');
			g.text(font, "in " + dim, edX(), yPos + 33, WaypointUi.DIM, true);
			g.disableScissor();
			if (maxEdScroll() > 0) {
				int track = listBottom() - edTop();
				int bar = Math.max(16, track * track / edContent);
				int sy = edTop() + (track - bar) * edScroll / maxEdScroll();
				int sx = panelX() + panelW() - 6;
				g.fill(sx, edTop(), sx + 3, listBottom(), 0x30FFFFFF);
				g.fill(sx, sy, sx + 3, sy + bar, 0xA0DCB45A);
			}
		}
		super.extractRenderState(g, mouseX, mouseY, delta);
		if (hover != null) {
			g.setTooltipForNextFrame(font, Component.literal(WaypointIcons.name(hover)), mouseX, mouseY);
		} else if (tooltip != null) {
			g.setTooltipForNextFrame(font, Component.literal(tooltip), mouseX, mouseY);
		}
	}

	/** The list; returns the tooltip for what the mouse is over (or null). */
	private String drawList(GuiGraphicsExtractor g, int mx, int my) {
		int x = listX();
		int w = listW();
		String tip = null;
		UUID me = minecraft.player == null ? null : minecraft.player.getUUID();
		Vec3 eye = minecraft.player == null ? Vec3.ZERO : minecraft.player.position();
		String here = WaypointClient.dimension();
		g.enableScissor(x, listTop(), x + w, listBottom());
		for (int i = 0; i < rows.size(); i++) {
			int y = listTop() + i * ROW - listScroll;
			if (y + ROW < listTop() || y > listBottom()) {
				continue;
			}
			Row r = rows.get(i);
			boolean over = mx >= x && mx < x + w && my >= y && my < y + ROW && my >= listTop() && my < listBottom();
			if (r.w() == null) {
				String title = r.owner().equals(me) ? "YOURS" : r.ownerName().toUpperCase(java.util.Locale.ROOT);
				boolean shown = !WaypointClient.ownerHidden(r.owner());
				box(g, x + w - 12, y + 6, shown);
				WaypointUi.heading(g, font, title + " (" + r.count() + ")", x, y + 7, w - 18);
				if (over && mx >= x + w - 16) {
					tip = shown ? "Hide all of " + (r.owner().equals(me) ? "your" : r.ownerName() + "'s") + " waypoints" : "Show them again";
				}
				continue;
			}
			Waypoint wp = r.w();
			boolean sel = edit != null && edit.id().equals(wp.id());
			if (sel) {
				g.fill(x, y, x + w, y + ROW, 0x40DCB45A);
				g.fill(x, y, x + 2, y + ROW, WaypointUi.ACCENT);
			} else if (over) {
				g.fill(x, y, x + w, y + ROW, 0x18FFFFFF);
			}
			boolean shown = WaypointClient.shown(wp);
			box(g, x + 5, y + 6, !WaypointClient.hidden(wp));
			g.fill(x + 18, y + 3, x + 32, y + 17, 0xFF000000 | wp.color());
			WaypointIcons.draw(g, wp.icon(), x + 19, y + 4, 12, 0xFFFFFFFF);
			String where = wp.dim().equals(here) ? Math.round(eye.distanceTo(new Vec3(wp.x(), wp.y(), wp.z()))) + " m"
					: wp.dim().replace("minecraft:", "").replace('_', ' ');
			boolean can = WaypointClient.mayEdit(wp);
			int right = x + w - (can ? 16 : 4);
			g.text(font, where, right - font.width(where), y + 6, WaypointUi.DIM, true);
			String n = font.plainSubstrByWidth(wp.name(), right - font.width(where) - 8 - (x + 37));
			g.text(font, n, x + 37, y + 6, shown ? WaypointUi.TEXT : WaypointUi.DIM, true);
			if (can) {
				boolean armed = wp.id().equals(armedDelete) && (System.nanoTime() - armedAt) / 1e9 < 2.5;
				boolean xOver = over && mx >= x + w - 14;
				g.text(font, "×", x + w - 10, y + 6, armed ? 0xFFFF5050 : xOver ? 0xFFFFFFFF : WaypointUi.DIM, true);
				if (xOver) {
					tip = armed ? "Click again to delete" : "Delete";
				}
			}
			if (over && mx < x + 15) {
				tip = WaypointClient.hidden(wp) ? "Show on your screen" : "Hide from your screen";
			}
		}
		g.disableScissor();
		if (maxListScroll() > 0) {
			int track = listBottom() - listTop();
			int total = rows.size() * ROW;
			int bar = Math.max(16, track * track / total);
			int by = listTop() + (track - bar) * listScroll / maxListScroll();
			g.fill(x + w + 3, listTop(), x + w + 5, listBottom(), 0x30FFFFFF);
			g.fill(x + w + 3, by, x + w + 5, by + bar, 0xA0DCB45A);
		}
		return tip;
	}

	/** A small show / hide box: filled gold when shown. */
	private static void box(GuiGraphicsExtractor g, int x, int y, boolean on) {
		g.fill(x, y, x + 8, y + 8, 0xFF5A5F66);
		g.fill(x + 1, y + 1, x + 7, y + 7, on ? WaypointUi.ACCENT : 0xFF15181C);
	}

	private void drawPicking(GuiGraphicsExtractor g, int mx, int my) {
		g.fill(0, 0, width, 22, 0xC0000000);
		g.fill(0, 22, width, 23, WaypointUi.ACCENT);
		String hint = "Click a spot in the world for \"" + (edit != null ? edit.name() : "") + "\"   ·   right-click or Esc: cancel";
		g.text(font, hint, (width - font.width(hint)) / 2, 7, WaypointUi.TEXT, true);
		pickHover = Pings.underScreen(mx, my, width, height);
		int c = pickHover != null ? WaypointUi.ACCENT : 0xFFFF5050;
		g.fill(mx - 8, my, mx - 2, my + 1, c);
		g.fill(mx + 3, my, mx + 9, my + 1, c);
		g.fill(mx, my - 8, mx + 1, my - 2, c);
		g.fill(mx, my + 3, mx + 1, my + 9, c);
		String at = pickHover == null ? "nothing there (sky)" : String.format("%d, %d, %d", Math.round(pickHover.x), Math.round(pickHover.y), Math.round(pickHover.z));
		g.fill(mx + 10, my + 10, mx + 14 + font.width(at), my + 22, 0xC0000000);
		g.text(font, at, mx + 12, my + 12, 0xFFFFFFFF, true);
	}

	// ---- input ----

	@Override
	public boolean mouseClicked(MouseButtonEvent e, boolean doubleClick) {
		double mx = e.x();
		double my = e.y();
		if (picking) {
			if (e.button() == com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_LEFT && pickHover != null && edit != null) {
				picking = false;
				place(pickHover);
			} else if (e.button() == com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_RIGHT) {
				picking = false;
				rebuildWidgets();
			}
			return true;
		}
		if (mx >= listX() && mx < listX() + listW() && my >= listTop() && my < listBottom()) {
			int i = (int) ((my - listTop() + listScroll) / ROW);
			if (i >= 0 && i < rows.size()) {
				clickRow(rows.get(i), mx);
			}
			return true;
		}
		if (edit != null && WaypointClient.mayEdit(edit) && my >= edTop() && my <= listBottom()) {
			String hit = grid.at(mx, my);
			if (hit != null) {
				edit = new Waypoint(edit.id(), edit.owner(), edit.ownerName(), edit.name(), hit, edit.color(), edit.dim(), edit.x(), edit.y(), edit.z());
				dirty = true;
				commit();
				return true;
			}
			int ss = swatchSize();
			int c = WaypointUi.swatchAt(mx, my, edX(), ySwatch, ss, 3, WaypointUi.perRow(edW() - 70, ss, 3));
			if (c >= 0) {
				setColor(c, true);
				return true;
			}
		}
		return super.mouseClicked(e, doubleClick);
	}

	private void clickRow(Row r, double mx) {
		int x = listX();
		int w = listW();
		if (r.w() == null) {
			if (mx >= x + w - 16) {
				WaypointClient.setOwnerHidden(r.owner(), !WaypointClient.ownerHidden(r.owner()));
			}
			return;
		}
		Waypoint wp = r.w();
		if (mx < x + 15) {
			WaypointClient.setHidden(wp, !WaypointClient.hidden(wp));
		} else if (mx >= x + w - 14 && WaypointClient.mayEdit(wp)) {
			if (wp.id().equals(armedDelete) && (System.nanoTime() - armedAt) / 1e9 < 2.5) {
				armedDelete = null;
				WaypointClient.delete(wp);
				if (edit != null && edit.id().equals(wp.id())) {
					edit = null;
					dirty = false;
					rebuildWidgets();
				}
			} else {
				armedDelete = wp.id();
				armedAt = System.nanoTime();
			}
		} else {
			select(wp);
		}
	}

	@Override
	public boolean mouseScrolled(double mx, double my, double dx, double dy) {
		if (!picking && mx >= listX() && mx < listX() + listW() + 6 && my >= listTop() && my < listBottom()) {
			listScroll = Math.max(0, Math.min(maxListScroll(), listScroll - (int) Math.round(dy * ROW)));
			return true;
		}
		if (picking) {
			return true;
		}
		if (my >= edTop() && my <= listBottom() && grid.scroll(mx, my, dy)) {
			return true;
		}
		if (edit != null && mx >= edX() - 4 && my >= edTop() && my <= listBottom() && maxEdScroll() > 0) {
			edScroll = Math.max(0, Math.min(maxEdScroll(), edScroll - (int) Math.round(dy * 16)));
			rebuildWidgets();
			return true;
		}
		return super.mouseScrolled(mx, my, dx, dy);
	}

	@Override
	public boolean keyPressed(KeyEvent e) {
		int k = e.key();
		if (picking && k == com.mojang.blaze3d.platform.InputConstants.KEY_ESCAPE) {
			picking = false;
			rebuildWidgets();
			return true;
		}
		if (k == com.mojang.blaze3d.platform.InputConstants.KEY_RETURN || k == com.mojang.blaze3d.platform.InputConstants.KEY_NUMPADENTER) {
			commit();
			return true;
		}
		return super.keyPressed(e);
	}

	@Override
	public void onClose() {
		commit();
		minecraft.gui.setScreen(parent);
	}

	@Override
	public boolean isPauseScreen() {
		return true;
	}
}
