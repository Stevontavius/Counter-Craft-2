package dev.countercraft.client.waypoint;

import java.util.List;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;

/** The waypoint screens' shared look (CcOptionsScreen's: dark panel, gold accent and headings) and their swatches and icon grids. */
final class WaypointUi {
	static final int ACCENT = 0xFFDCB45A;
	static final int TEXT = 0xFFE8E8E8;
	static final int DIM = 0xFF8C9096;
	static final int LINE = 0xFF2A2F36;
	static final int PANEL = 0xE6121518;
	/** Waypoint colours: CS2's teammate colours, the team colours and a spread of the rest. */
	static final int[] PALETTE = {0xF2C63D, 0xF28B2E, 0xE5484D, 0xF290B0, 0xE05CD0, 0xA05CF2, 0x5A6CF2, 0x4BA3F2, 0x3FD6C8, 0x3FC15A, 0x8BD650,
			0xFFFFFF, 0x9AA0A8, 0xA0704A, 0xEABE54, 0x6F9CE6};

	private WaypointUi() {
	}

	/** The panel: the world dimmed behind, the panel with its edges and gold stripe. */
	static void panel(GuiGraphicsExtractor g, int screenW, int screenH, int x, int y, int w, int h, boolean dim) {
		if (dim) {
			g.fill(0, 0, screenW, screenH, 0xA0000000);
		}
		g.fill(x, y, x + w, y + h, PANEL);
		g.fill(x, y - 1, x + w, y, LINE);
		g.fill(x, y + h, x + w, y + h + 1, LINE);
		g.fill(x, y, x + 2, y + h, ACCENT);
	}

	/** A section heading: gold, with a faint gold rule to the column's end. */
	static void heading(GuiGraphicsExtractor g, Font font, String text, int x, int y, int w) {
		g.text(font, text, x, y, ACCENT, true);
		g.fill(x + font.width(text) + 6, y + 4, x + w, y + 5, 0x30DCB45A);
	}

	/** How many swatches go in a row of {@code width}: all of them, else half (two rows). */
	static int perRow(int width, int size, int gap) {
		return PALETTE.length * (size + gap) - gap <= width ? PALETTE.length : (PALETTE.length + 1) / 2;
	}

	/** The palette in rows of {@code perRow} squares of {@code size}; the chosen one framed in white. */
	static void swatches(GuiGraphicsExtractor g, int x, int y, int size, int gap, int perRow, int chosen) {
		for (int i = 0; i < PALETTE.length; i++) {
			int sx = x + i % perRow * (size + gap);
			int sy = y + i / perRow * (size + gap);
			boolean on = (PALETTE[i] & 0xFFFFFF) == (chosen & 0xFFFFFF);
			g.fill(sx - (on ? 2 : 1), sy - (on ? 2 : 1), sx + size + (on ? 2 : 1), sy + size + (on ? 2 : 1), on ? 0xFFFFFFFF : LINE);
			g.fill(sx, sy, sx + size, sy + size, 0xFF000000 | PALETTE[i]);
		}
	}

	/** The palette colour under the mouse, or -1. */
	static int swatchAt(double mx, double my, int x, int y, int size, int gap, int perRow) {
		if (my < y || mx < x) {
			return -1;
		}
		int c = (int) ((mx - x) / (size + gap));
		int r = (int) ((my - y) / (size + gap));
		int i = r * perRow + c;
		boolean inside = c < perRow && mx - x - c * (size + gap) < size && my - y - r * (size + gap) < size;
		return inside && i < PALETTE.length ? PALETTE[i] : -1;
	}

	/** A grid of icons, scrolled by rows; the chosen one framed in gold, the hovered one lit. */
	static final class Grid {
		int x;
		int y;
		int cols;
		final int rows;
		final int cell;
		List<String> icons = List.of();
		int scroll;

		Grid(int cols, int rows, int cell) {
			this.cols = cols;
			this.rows = rows;
			this.cell = cell;
		}

		int width() {
			return cols * cell;
		}

		int height() {
			return rows * cell;
		}

		void set(List<String> icons) {
			this.icons = icons;
			scroll = Math.max(0, Math.min(scroll, maxScroll()));
		}

		int maxScroll() {
			return Math.max(0, (icons.size() + cols - 1) / cols - rows);
		}

		/** Draw, with {@code tint} for glyphs; returns the hovered icon (for its tooltip), or null. */
		String draw(GuiGraphicsExtractor g, String chosen, int tint, double mx, double my) {
			String hover = null;
			g.fill(x - 1, y - 1, x + width() + 1, y + height() + 1, LINE);
			g.fill(x, y, x + width(), y + height(), 0xFF0B0D10);
			for (int r = 0; r < rows; r++) {
				for (int c = 0; c < cols; c++) {
					int i = (r + scroll) * cols + c;
					if (i >= icons.size()) {
						break;
					}
					String icon = icons.get(i);
					int cx = x + c * cell;
					int cy = y + r * cell;
					boolean over = mx >= cx && mx < cx + cell && my >= cy && my < cy + cell;
					if (icon.equals(chosen)) {
						g.fill(cx, cy, cx + cell, cy + cell, 0x40DCB45A);
						g.outline(cx, cy, cell, cell, ACCENT);
					} else if (over) {
						g.fill(cx, cy, cx + cell, cy + cell, 0x22FFFFFF);
					}
					if (over) {
						hover = icon;
					}
					float pad = cell * 0.16f;
					WaypointIcons.draw(g, icon, cx + pad, cy + pad, cell - 2 * pad, WaypointIcons.tintable(icon) ? tint : 0xFFFFFFFF);
				}
			}
			if (maxScroll() > 0) {
				int track = height();
				int bar = Math.max(10, track * rows / (rows + maxScroll()));
				int by = y + (track - bar) * scroll / maxScroll();
				g.fill(x + width() + 3, y, x + width() + 5, y + track, 0x30FFFFFF);
				g.fill(x + width() + 3, by, x + width() + 5, by + bar, 0xA0DCB45A);
			}
			return hover;
		}

		String at(double mx, double my) {
			if (mx < x || my < y || mx >= x + width() || my >= y + height()) {
				return null;
			}
			int i = ((int) (my - y) / cell + scroll) * cols + (int) (mx - x) / cell;
			return i < icons.size() ? icons.get(i) : null;
		}

		/** Scroll the grid under the mouse; false at its end that way (the page around it scrolls instead). */
		boolean scroll(double mx, double my, double dy) {
			if (mx < x || my < y || mx >= x + width() + 6 || my >= y + height()) {
				return false;
			}
			int to = Math.max(0, Math.min(maxScroll(), scroll - (int) Math.signum(dy)));
			if (to == scroll) {
				return false;
			}
			scroll = to;
			return true;
		}
	}
}
