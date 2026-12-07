package dev.countercraft.client.steam;

import com.mojang.blaze3d.platform.NativeImage;
import dev.countercraft.CounterCraft;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

/**
 * CS2's CS Rating banner and FACEIT's skill level circle, drawn here (no art shipped): each look rasterised once, at the
 * screen's own pixels (anti-aliased), and kept.
 * <ul>
 * <li>CS Rating: CS2's banner (panorama premier_rating_bg: a slanted plate with two bright bars and faint stripes at its
 * left end), tinted by the rating's tier as CS2 washes it (styles/rating_emblem.css: a tier every 5,000, colours
 * color-csrating-tier-0..6); the number over it in the tier's colour brightened, the thousands bigger than the rest.</li>
 * <li>FACEIT: its level icon (support.faceit.com's, sampled): a dark disc and a 270 degree gauge round it, open at the
 * bottom, filled from the bottom left to the level in tenths, the level's number in its colour (1 grey, 2-3 green, 4-7
 * yellow, 8-9 orange, 10 red).</li>
 * </ul>
 */
public final class RankArt {
	/** CS2's tier colours (rating_emblem.css color-csrating-tier-0 .. 6). */
	private static final int[] TIERS = {0xB0C3D9, 0x8CC6FF, 0x6A7DFF, 0xC166FF, 0xF03CFF, 0xEB4B4B, 0xFFD700};
	/** The banner's shape (CS2's 178 x 64 artwork's units): its width over its height. */
	private static final float BANNER_ASPECT = 178f / 64f;
	private static final Map<String, Identifier> CACHE = new HashMap<>();

	private RankArt() {
	}

	static int tier(int rating) {
		return Math.max(0, Math.min(6, rating / 5000));
	}

	/** A CS Rating's colour: its tier's (opaque ARGB). */
	static int premierColor(int rating) {
		return 0xFF000000 | TIERS[tier(rating)];
	}

	/** A FACEIT level's colour (opaque ARGB). */
	static int faceitColor(int level) {
		return 0xFF000000 | (level <= 1 ? 0xDDDDDD : level <= 3 ? 0x47E36E : level <= 7 ? 0xFFCD25 : level <= 9 ? 0xFF6C20 : 0xE80128);
	}

	/** The banner's width for a height (GUI px). */
	static int bannerWidth(int h) {
		return Math.round(h * BANNER_ASPECT);
	}

	/** The CS Rating banner at (x, y), {@code h} GUI px tall; a rating of 0 or less: the grey banner with "---". */
	public static void premier(GuiGraphicsExtractor g, Font font, int x, int y, int h, int rating) {
		int tier = tier(Math.max(0, rating));
		double gs = Minecraft.getInstance().getWindow().getGuiScale();
		int ph = (int) Math.round(h * gs);
		int pw = (int) Math.round(bannerWidth(h) * gs);
		Identifier tex = CACHE.computeIfAbsent("premier_" + tier + "_" + pw + "x" + ph, k -> upload(k, banner(TIERS[tier], pw, ph)));
		blit(g, tex, x, y, pw, ph, gs);
		// the number: thousands (with their comma) big, the rest smaller, both in the tier colour x 1.7 (CS2's brightness)
		int c = TIERS[tier];
		int text = 0xFF000000 | Math.min(255, Math.round((c >> 16 & 255) * 1.7f)) << 16 | Math.min(255, Math.round((c >> 8 & 255) * 1.7f)) << 8
				| Math.min(255, Math.round((c & 255) * 1.7f));
		String major;
		String minor;
		if (rating <= 0) {
			major = "---";
			minor = "";
			text = 0xFFB0B8C2;
		} else if (rating < 1000) {
			major = "";
			minor = Integer.toString(rating);
		} else {
			String all = String.format(Locale.ROOT, "%,d", rating);
			major = all.substring(0, all.length() - 3);
			minor = all.substring(all.length() - 3);
		}
		float bigS = h * 0.62f / 9f;
		float smallS = h * 0.48f / 9f;
		Component mj = Component.literal(major).withStyle(ChatFormatting.BOLD, ChatFormatting.ITALIC);
		Component mn = Component.literal(minor).withStyle(ChatFormatting.BOLD, ChatFormatting.ITALIC);
		float wMajor = font.width(mj) * bigS;
		float wMinor = font.width(mn) * smallS;
		// centred on the plate, right of the bars (CS2's label sits there)
		float plate0 = x + bannerWidth(h) * 34f / 178f;
		float plate1 = x + bannerWidth(h) * 0.97f;
		float tx = (plate0 + plate1 - wMajor - wMinor) / 2;
		float baseline = y + h * 0.5f + 9 * bigS * 0.4f;
		draw(g, font, mj, tx, baseline - 9 * bigS * 0.8f, bigS, text);
		draw(g, font, mn, tx + wMajor, baseline - 9 * smallS * 0.8f, smallS, text);
	}

	/** FACEIT's level circle at (x, y), {@code size} GUI px across; level 0: an empty grey ring and "-". */
	public static void faceit(GuiGraphicsExtractor g, Font font, int x, int y, int size, int level) {
		int lv = Math.max(0, Math.min(10, level));
		double gs = Minecraft.getInstance().getWindow().getGuiScale();
		int ps = (int) Math.round(size * gs);
		int col = faceitColor(Math.max(1, lv)) & 0xFFFFFF;
		Identifier tex = CACHE.computeIfAbsent("faceit_" + lv + "_" + ps, k -> upload(k, circle(col, lv / 10f, ps)));
		blit(g, tex, x, y, ps, ps, gs);
		Component n = Component.literal(lv > 0 ? Integer.toString(lv) : "-").withStyle(ChatFormatting.BOLD);
		float s = size * (lv >= 10 ? 0.30f : 0.36f) / 9f;
		float w = font.width(n) * s;
		draw(g, font, n, x + size / 2f - w / 2 + s * 0.5f, y + size / 2f - 9 * s * 0.42f, s, lv > 0 ? 0xFF000000 | col : 0xFF6A6A6A);
	}

	private static void draw(GuiGraphicsExtractor g, Font font, Component c, float x, float y, float scale, int color) {
		var pose = g.pose();
		pose.pushMatrix();
		pose.translate(x, y);
		pose.scale(scale, scale);
		g.text(font, c, 0, 0, color, true);
		pose.popMatrix();
	}

	private static void blit(GuiGraphicsExtractor g, Identifier tex, int x, int y, int pw, int ph, double gs) {
		var pose = g.pose();
		pose.pushMatrix();
		pose.scale((float) (1 / gs), (float) (1 / gs)); // physical pixels
		int px = (int) Math.round(x * gs);
		int py = (int) Math.round(y * gs);
		g.blit(RenderPipelines.GUI_TEXTURED, tex, px, py, 0f, 0f, pw, ph, pw, ph);
		pose.popMatrix();
	}

	private static Identifier upload(String key, NativeImage image) {
		Identifier id = CounterCraft.id("dynamic/rank_" + key.toLowerCase(Locale.ROOT));
		Minecraft.getInstance().getTextureManager().register(id, new DynamicTexture(() -> "countercraft " + key, image));
		return id;
	}

	// ---------------------------------------------------------------- the banner

	/**
	 * One band of the banner: between x0..x1 at its top (y0) and x2..x3 at its bottom (y1), in the artwork's units,
	 * grey level and alpha (tinted by the tier as CS2's wash does: multiplied).
	 */
	private record Band(float y0, float y1, float x0, float x1, float x2, float x3, float grey, float alpha) {
		boolean contains(float x, float y) {
			if (y < y0 || y > y1) {
				return false;
			}
			float t = (y - y0) / (y1 - y0);
			return x >= x0 + (x2 - x0) * t && x <= x1 + (x3 - x1) * t;
		}
	}

	/** CS2's premier_rating_bg, as bands back to front (its own coordinates, 178 x 64). */
	private static final Band[] BANDS = {
			new Band(0, 64, 21, 25, 9, 13, 0x65 / 255f, 1f),            // the sliver between the bars
			new Band(0, 64, 34, 178, 22, 166, 0x69 / 255f, 1f),        // the plate
			new Band(1.5f, 62.5f, 33.24f, 176.25f, 21.66f, 164.67f, 0x44 / 255f, 0.44f), // its darker inside
			new Band(1.5f, 62.5f, 33.24f, 50f, 21.66f, 38.4f, 0x39 / 255f, 1f),         // ...darkest at its left end
			new Band(4, 61, 46.11f, 54, 33, 40.89f, 0x70 / 255f, 0.4f),  // faint stripes
			new Band(4, 61, 36.73f, 42, 25, 30.27f, 0x70 / 255f, 1f),
			new Band(4, 61, 56.87f, 72, 44, 59.13f, 0x70 / 255f, 0.4f),
			new Band(4, 61, 75.78f, 110, 63, 97.22f, 0x70 / 255f, 0.4f),
			new Band(0, 64, 18, 27, 3.25f, 18, 0x3A / 255f, 1f),       // the dark bar
			new Band(0, 64, 12, 21, 0, 9, 1f, 1f),                      // the bright bars (a lit edge, then their face)
			new Band(0, 64, 12, 20, 0, 8, 0xE2 / 255f, 1f),
			new Band(0, 64, 25, 34, 13, 22, 1f, 1f),
			new Band(0, 64, 25, 33, 13, 21, 0xE2 / 255f, 1f)};

	private static NativeImage banner(int tint, int pw, int ph) {
		NativeImage img = new NativeImage(pw, ph, true);
		float tr = (tint >> 16 & 255) / 255f, tg = (tint >> 8 & 255) / 255f, tb = (tint & 255) / 255f;
		int n = 4; // 4 x 4 samples a pixel
		for (int py = 0; py < ph; py++) {
			for (int px = 0; px < pw; px++) {
				float r = 0, g = 0, b = 0, a = 0;
				for (int sy = 0; sy < n; sy++) {
					for (int sx = 0; sx < n; sx++) {
						float x = (px + (sx + 0.5f) / n) * 178f / pw;
						float y = (py + (sy + 0.5f) / n) * 64f / ph;
						float cr = 0, ca = 0;
						for (Band band : BANDS) {
							if (band.contains(x, y)) {
								cr = band.grey() * band.alpha() + cr * (1 - band.alpha());
								ca = band.alpha() + ca * (1 - band.alpha());
							}
						}
						if (ca > 0) {
							float grey = cr / ca;
							r += grey * tr * ca;
							g += grey * tg * ca;
							b += grey * tb * ca;
							a += ca;
						}
					}
				}
				int samples = n * n;
				img.setPixel(px, py, a <= 0 ? 0 : argb(a / samples, r / a, g / a, b / a));
			}
		}
		return img;
	}

	// ---------------------------------------------------------------- the FACEIT circle

	/** FACEIT's disc and track (sampled from its icons), the gauge's radii (of the disc's) and sweep (from the bottom left). */
	private static final int DISC = 0x121212;
	private static final int TRACK = 0x1F1F1F;
	private static final float ARC_OUT = 0.816f;
	private static final float ARC_IN = 0.605f;
	private static final double SWEEP = Math.toRadians(270);

	private static NativeImage circle(int color, float fill, int ps) {
		NativeImage img = new NativeImage(ps, ps, true);
		float rad = ps / 2f;
		int n = 4;
		for (int py = 0; py < ps; py++) {
			for (int px = 0; px < ps; px++) {
				float r = 0, g = 0, b = 0, a = 0;
				for (int sy = 0; sy < n; sy++) {
					for (int sx = 0; sx < n; sx++) {
						float dx = px + (sx + 0.5f) / n - rad;
						float dy = py + (sy + 0.5f) / n - rad;
						float d = (float) Math.sqrt(dx * dx + dy * dy) / rad;
						if (d > 1) {
							continue;
						}
						int c = DISC;
						if (d >= ARC_IN && d <= ARC_OUT) {
							// the angle from straight down, clockwise (screen y down): the gauge runs 45 .. 315 degrees
							double ang = Math.atan2(-dx, dy);
							if (ang < 0) {
								ang += 2 * Math.PI;
							}
							double t = (ang - Math.toRadians(45)) / SWEEP;
							if (t >= 0 && t <= 1) {
								c = t <= fill ? color : TRACK;
							}
						}
						r += (c >> 16 & 255) / 255f;
						g += (c >> 8 & 255) / 255f;
						b += (c & 255) / 255f;
						a += 1;
					}
				}
				img.setPixel(px, py, a <= 0 ? 0 : argb(a / (n * n), r / a, g / a, b / a));
			}
		}
		return img;
	}

	private static int argb(float a, float r, float g, float b) {
		return Math.round(Math.min(1, a) * 255) << 24 | Math.round(Math.min(1, r) * 255) << 16 | Math.round(Math.min(1, g) * 255) << 8
				| Math.round(Math.min(1, b) * 255);
	}
}
