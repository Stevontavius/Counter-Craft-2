package dev.countercraft.client.crosshair;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.ToDoubleFunction;

/**
 * CS2's crosshair (the Rush Hour update's, 2026-09-22 and its 23/30 September patches), measured in CS2 at 2560x1440
 * native (measure/xhair2_*.py, 31 captures, 2026-10-19):
 * <ul>
 * <li>Every size is the setting x (screen height / cl_crosshair_screen_height), rounded half up to whole pixels; the
 * cross, dot and square are drawn on the pixel grid with no anti-aliasing at any scale.</li>
 * <li>Even thickness: centred on the pixel corner at the screen centre; odd: on the pixel up-left of it, the gap half a
 * pixel smaller (right / bottom arms start at gap - 1, left / top arms end at -gap).</li>
 * <li>All parts are one shape (overlapping arms, the dot in a small gap: no double blending).</li>
 * <li>Outline: 1 pixel at any scale, square, around the whole shape (full), or only up and left of it (half), drawn
 * under the fill; under a translucent fill it shows at its alpha x (1 - the fill's).</li>
 * <li>Circles: a (thickness - 1) pixel stroke from gap + 1 to gap + thickness, anti-aliased; quadrant arcs: gap to
 * gap + thickness, each the quadrant size x 90 degrees about a diagonal.</li>
 * <li>Blending is in linear light ({@link CrosshairRenderer} does it against the frame).</li>
 * </ul>
 * No Minecraft dependencies (measure/xhair_check renders it offline against CS2's captures).
 */
public final class CrosshairGeometry {
	private CrosshairGeometry() {
	}

	/** Inputs that change per frame: the dynamic spread and the firing part of it (pixels), the recoil offset, the screen height. */
	public record Frame(float spreadPx, float firePx, float offX, float offY, int screenH) {
	}

	/** One part, in pixels about the screen centre's pixel corner (x right, y down), with its alpha (the split arms' mods). */
	public sealed interface Part permits Box, Ring {
	}

	/** Pixels [x0, x1) x [y0, y1). */
	public record Box(int x0, int y0, int x1, int y1, float alpha) implements Part {
	}

	/**
	 * A ring from radius rin to rout about (cx, cy), anti-aliased; with arcs > 0 only the four arcs about the diagonals,
	 * each arcs radians either side of one.
	 */
	public record Ring(float cx, float cy, float rin, float rout, float arcs, float alpha) implements Part {
		float sd(float x, float y) {
			float dx = x - cx;
			float dy = y - cy;
			float r = (float) Math.sqrt(dx * dx + dy * dy);
			float d = Math.max(rin - r, r - rout);
			if (arcs > 0) {
				double a = Math.atan2(Math.abs(dy), Math.abs(dx)); // 0..90 degrees in the quadrant
				d = Math.max(d, (float) ((Math.abs(a - Math.PI / 4) - arcs) * r));
			}
			return d;
		}
	}

	/** CS2's rounding of a scaled size: half up. */
	static int px(double v) {
		return (int) Math.floor(v + 0.5);
	}

	/** The parts for the current settings. */
	public static List<Part> parts(Frame f, ToDoubleFunction<String> cvar) {
		double u = f.screenH() / Math.max(240.0, cvar.applyAsDouble("cl_crosshair_screen_height"));
		int style = (int) Math.round(cvar.applyAsDouble("cl_crosshairstyle"));
		double thick = cvar.applyAsDouble("cl_crosshair_thickness");
		// (a thickness the scale rounds to nothing still draws a pixel: APPROXIMATION, CS2 not measured below 0.5 px)
		int t = thick <= 0 ? 0 : Math.max(1, px(thick * u));
		int len = px(cvar.applyAsDouble("cl_crosshair_length") * u);
		int gap = px(cvar.applyAsDouble("cl_crosshair_gap") * u);
		boolean dot = (int) Math.round(cvar.applyAsDouble("cl_crosshairdot")) != 0;
		boolean tStyle = (int) Math.round(cvar.applyAsDouble("cl_crosshair_t")) != 0;
		double limit = cvar.applyAsDouble("cl_crosshair_dynamic_spread_limit") * u;
		int spread = px(Math.min(f.spreadPx(), limit));
		int fire = px(Math.min(f.firePx(), limit));
		List<Part> out = new ArrayList<>();
		if (t <= 0) {
			return out;
		}
		switch (style) {
			case 0 -> cross(out, spread, len, t, tStyle, 1f);
			case 5 -> cross(out, gap + fire, len, t, tStyle, 1f);
			case 2 -> {
				// Classic Dynamic: past the split distance the arms split, the inner part staying nearer (inner / outer
				// alpha mods). APPROXIMATION: the split itself isn't measured since the update (one sample before it)
				int split = px(cvar.applyAsDouble("cl_crosshair_dynamic_splitdist") * u);
				double ratio = cvar.applyAsDouble("cl_crosshair_dynamic_maxdist_splitratio");
				if (spread > split && ratio < 1) {
					int inner = px(len * (1 - ratio));
					cross(out, gap + px(spread * (1 - ratio)), inner, t, tStyle, (float) cvar.applyAsDouble("cl_crosshair_dynamic_splitalpha_innermod"));
					cross(out, gap + spread + inner, len - inner, t, tStyle, (float) cvar.applyAsDouble("cl_crosshair_dynamic_splitalpha_outermod"));
				} else {
					cross(out, gap + spread, len, t, tStyle, 1f);
				}
			}
			case 1 -> ring(out, spread, t, 0f);
			case 3 -> ring(out, gap, t, 0f);
			case 7 -> {
				// Dynamic Quad: the static cross and a circle at the spread, a pixel nearer than Dynamic Circle's
				// (APPROXIMATION: one sample, AK standing)
				cross(out, gap, len, t, tStyle, 1f);
				ring(out, spread - 1, t, 0f);
			}
			case 8 -> {
				// Static Square: a square ring, inner half the gap, outer half the gap + thickness
				int a = gap;
				int b = gap + t;
				out.add(new Box(-b, -b, b, -a, 1f));
				out.add(new Box(-b, a, b, b, 1f));
				out.add(new Box(-b, -a, -a, a, 1f));
				out.add(new Box(a, -a, b, a, 1f));
			}
			case 9 -> {
				double q = cvar.applyAsDouble("cl_crosshair_dynamic_maxdist_splitratio");
				if (q > 0) {
					float c = -(t & 1) * 0.5f;
					out.add(new Ring(c, c, gap, gap + t, (float) (q * Math.PI / 4), 1f));
				}
			}
			case 6 -> dot = true;
			default -> cross(out, gap, len, t, tStyle, 1f);
		}
		if (dot) {
			int b = -(t + (t & 1)) / 2;
			out.add(new Box(b, b, b + t, b + t, 1f));
		}
		return out;
	}

	/** A circle: a (t - 1) px stroke from r + 1 to r + t (CS2's). APPROXIMATION: a 1 px circle draws a 1 px stroke. */
	private static void ring(List<Part> out, int r, int t, float arcs) {
		float c = -(t & 1) * 0.5f;
		float rin = r + 1;
		float rout = Math.max(r + t, rin + 1);
		if (rout > 0) {
			out.add(new Ring(c, c, Math.max(0, rin), rout, arcs, 1f));
		}
	}

	/** The four arms (no top one in T style) at {@code d} from the centre, {@code len} long, {@code t} thick. */
	private static void cross(List<Part> out, int d, int len, int t, boolean tStyle, float alpha) {
		if (len <= 0 || alpha <= 0) {
			return;
		}
		int odd = t & 1;
		int b = -(t + odd) / 2; // the bar across: [b, b + t)
		int near = d - odd;     // right / bottom arms start here; left / top end at -d
		out.add(new Box(near, b, near + len, b + t, alpha));
		out.add(new Box(-d - len, b, -d, b + t, alpha));
		out.add(new Box(b, near, b + t, near + len, alpha));
		if (!tStyle) {
			out.add(new Box(b, -d - len, b + t, -d, alpha));
		}
	}

	/** The pixels the parts and their outline can touch: {x0, y0, x1, y1} about the centre corner, or null if none. */
	public static int[] bounds(List<Part> parts) {
		int x0 = Integer.MAX_VALUE, y0 = Integer.MAX_VALUE, x1 = Integer.MIN_VALUE, y1 = Integer.MIN_VALUE;
		for (Part p : parts) {
			int[] b = box(p);
			x0 = Math.min(x0, b[0]);
			y0 = Math.min(y0, b[1]);
			x1 = Math.max(x1, b[2]);
			y1 = Math.max(y1, b[3]);
		}
		return x0 > x1 ? null : new int[] {x0, y0, x1, y1};
	}

	/** One part's pixels, outline (1 px) and anti-aliasing (1 px) included. */
	private static int[] box(Part p) {
		if (p instanceof Box b) {
			return new int[] {b.x0() - 1, b.y0() - 1, b.x1() + 1, b.y1() + 1};
		}
		Ring r = (Ring) p;
		int e = (int) Math.ceil(r.rout() + 2);
		return new int[] {(int) Math.floor(r.cx() - e), (int) Math.floor(r.cy() - e), (int) Math.ceil(r.cx() + e), (int) Math.ceil(r.cy() + e)};
	}

	/**
	 * The crosshair over pixels [x0, x0 + w) x [y0, y0 + h) (about the centre corner) as CS2 composites it: each pixel's
	 * colour (sRGB) and alpha, to be laid over the background in linear light ({@code out}: ARGB, alpha 0 = nothing).
	 * Outline mode 0 none, 1 full, 2 half.
	 */
	public static void raster(List<Part> parts, int outlineMode, int fillArgb, int outlineArgb, int x0, int y0, int w, int h, int[] out) {
		int n = w * h;
		float[] fill = new float[n];
		float[] line = new float[n];
		boolean outline = outlineMode != 0 && (outlineArgb >>> 24) != 0;
		for (Part p : parts) {
			if (p instanceof Box b) {
				fillBox(fill, b.x0(), b.y0(), b.x1(), b.y1(), b.alpha(), x0, y0, w, h);
				if (outline) {
					fillBox(line, b.x0() - 1, b.y0() - 1, outlineMode == 1 ? b.x1() + 1 : b.x1(), outlineMode == 1 ? b.y1() + 1 : b.y1(), b.alpha(), x0, y0, w, h);
				}
			} else {
				ringCoverage((Ring) p, outline ? outlineMode : 0, fill, line, x0, y0, w, h);
			}
		}
		float af = (fillArgb >>> 24) / 255f;
		float ao = outline ? (outlineArgb >>> 24) / 255f : 0f;
		float[] fl = linear(fillArgb);
		float[] ol = linear(outlineArgb);
		Arrays.fill(out, 0, n, 0);
		for (int i = 0; i < n; i++) {
			float cf = fill[i];
			float co = line[i];
			if (cf <= 0 && co <= 0) {
				continue;
			}
			// CS2's composite (measured on translucent fills and outlines): the outline under the fill at its alpha
			// x (1 - the fill's), the fill over it, all in linear light
			float a1 = cf * af;
			float a2 = co * ao * (1 - a1);
			float alpha = 1 - (1 - a1) * (1 - a2);
			if (alpha <= 0) {
				continue;
			}
			int argb = Math.round(alpha * 255) << 24;
			for (int c = 0; c < 3; c++) {
				float v = (a1 * fl[c] + (1 - a1) * a2 * ol[c]) / alpha;
				argb |= srgb8(v) << (16 - 8 * c);
			}
			out[i] = argb;
		}
	}

	private static void fillBox(float[] a, int bx0, int by0, int bx1, int by1, float alpha, int x0, int y0, int w, int h) {
		int xa = Math.max(bx0 - x0, 0), xb = Math.min(bx1 - x0, w);
		int ya = Math.max(by0 - y0, 0), yb = Math.min(by1 - y0, h);
		for (int y = ya; y < yb; y++) {
			int row = y * w;
			for (int x = xa; x < xb; x++) {
				a[row + x] = Math.max(a[row + x], alpha);
			}
		}
	}

	/** Circles' anti-aliasing: a smoothstep over 1 px at their edges (fitted on 5 captures: measure/xhair2_ringfit.py). */
	private static float edge(float d) {
		float x = clamp01(0.5f - d);
		return x * x * (3 - 2 * x);
	}

	/** A ring's anti-aliased coverage and its outline's: grown 1 px all round (full) or up and left (half). */
	private static void ringCoverage(Ring r, int outlineMode, float[] fill, float[] line, int x0, int y0, int w, int h) {
		int[] b = box(r);
		int xa = Math.max(b[0] - x0, 0), xb = Math.min(b[2] - x0, w);
		int ya = Math.max(b[1] - y0, 0), yb = Math.min(b[3] - y0, h);
		float inner = r.rin() - 2.5f;
		for (int y = ya; y < yb; y++) {
			float py = y + y0 + 0.5f;
			float dy = py - r.cy();
			for (int x = xa; x < xb; x++) {
				float px = x + x0 + 0.5f;
				float dx = px - r.cx();
				if (inner > 0 && dx * dx + dy * dy < inner * inner) {
					continue; // well inside the ring's hole
				}
				int i = y * w + x;
				float d = r.sd(px, py);
				fill[i] = Math.max(fill[i], edge(d) * r.alpha());
				if (outlineMode == 1) {
					line[i] = Math.max(line[i], edge(d - 1) * r.alpha());
				} else if (outlineMode == 2) {
					float s = Math.min(r.sd(px + 1, py), Math.min(r.sd(px, py + 1), r.sd(px + 1, py + 1)));
					line[i] = Math.max(line[i], edge(Math.min(d, s)) * r.alpha());
				}
			}
		}
	}

	/** An ARGB colour's channels in linear light. */
	static float[] linear(int argb) {
		return new float[] {toLinear((argb >> 16 & 255) / 255f), toLinear((argb >> 8 & 255) / 255f), toLinear((argb & 255) / 255f)};
	}

	static float toLinear(float c) {
		return c <= 0.04045f ? c / 12.92f : (float) Math.pow((c + 0.055) / 1.055, 2.4);
	}

	static int srgb8(float v) {
		v = clamp01(v);
		float s = v <= 0.0031308f ? v * 12.92f : (float) (1.055 * Math.pow(v, 1 / 2.4) - 0.055);
		return Math.round(s * 255);
	}

	/** A crosshair pixel (from {@link #raster}) laid over an opaque sRGB background in linear light: the result, opaque. */
	public static int over(int px, int bgRgb) {
		float a = (px >>> 24) / 255f;
		if (a <= 0) {
			return 0xFF000000 | bgRgb;
		}
		float[] c = linear(px);
		float[] b = linear(bgRgb);
		int out = 0xFF000000;
		for (int i = 0; i < 3; i++) {
			out |= srgb8(c[i] * a + b[i] * (1 - a)) << (16 - 8 * i);
		}
		return out;
	}

	static float clamp01(float v) {
		return v < 0 ? 0 : v > 1 ? 1 : v;
	}
}
