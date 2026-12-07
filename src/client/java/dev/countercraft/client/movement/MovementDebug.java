package dev.countercraft.client.movement;

import dev.countercraft.client.DebugPanels;
import dev.countercraft.client.GunKeys;
import dev.countercraft.movement.CsMove;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.Vec3;

/**
 * The movement debug view (its key, unbound by default: {@link GunKeys#MOVEMENT_DEBUG}), in the debug panels' stack
 * like the C4 and grenade debugs: the horizontal speed (big, and a graph of the last few seconds with the jumps and
 * landings marked), the vertical speed, what the movement is doing (on the ground or in the air, friction, air
 * acceleration), the speed cap and CS2's stamina, how each jump was timed against its landing and the last hop. CS
 * movement feeds it every 1/64 s step; vanilla movement (water, flying...) each tick.
 */
public final class MovementDebug {
	/** The graph's span (seconds) and size (GUI pixels). */
	private static final double WINDOW = 4.0;
	public static final int GRAPH_WIDTH = 220;
	private static final int GRAPH_HEIGHT = 56;
	/** The big numbers' row over the graph. */
	private static final int NUMBERS_HEIGHT = 26;
	/** The panel's extra height under its title: the numbers and the graph. */
	public static final int EXTRA_HEIGHT = NUMBERS_HEIGHT + GRAPH_HEIGHT + 12;
	private static final int SAMPLES = 512;
	private static final int GREEN = 0x55E07A;
	private static final int ORANGE = 0xFFB060;
	private static final int GREY = 0xA0A0A0;

	private static boolean on;
	/** The samples, a ring: when (this view's own clock: a CS step adds 1/64 s, a vanilla tick 1/20), speed, events. */
	private static final double[] TIME = new double[SAMPLES];
	private static final float[] SPEED = new float[SAMPLES];
	/** 1 jumped, 2 landed. */
	private static final byte[] EVENT = new byte[SAMPLES];
	private static int head;
	private static int count;
	private static double now;

	/** The latest step: vertical speed, on the ground (its friction ran), on a ladder, crouch, max speed and its cap now, stamina. */
	private static double vy;
	private static boolean ground;
	private static boolean ladder;
	private static boolean cs;
	private static double duck;
	private static double max;
	private static double cap;
	private static double stamina;
	private static boolean wasGround = true;
	/** The last jump: how long after its landing it was pressed (s; negative: held through it), whether it kept its speed. */
	private static double since = Double.NaN;
	private static boolean kept;
	private static double leftWith;
	/** The hop in progress (from its takeoff) and the last one done: height, seconds in the air, landing speed. */
	private static double hopFromY;
	/** Where the feet last stood (a hop's height is from there: the jump's own step has already risen a little). */
	private static double groundY;
	private static double hopPeak;
	private static double hopFrom = Double.NaN;
	private static double lastHeight = Double.NaN;
	private static double lastAir;
	private static double lastLand;

	private MovementDebug() {
	}

	public static boolean on() {
		return on;
	}

	public static void tick(Minecraft mc) {
		while (GunKeys.MOVEMENT_DEBUG.consumeClick()) {
			on = !on;
			count = 0;
			if (mc.player != null) {
				mc.player.sendOverlayMessage(Component.literal("Movement debug: " + (on ? "ON" : "OFF")));
			}
		}
		LocalPlayer p = mc.player;
		if (!on || p == null || mc.isPaused()) {
			return;
		}
		if (!CsPlayerMovement.active()) {
			// vanilla movement this tick (water, flying, riding, CS movement off): its motion per tick
			Vec3 d = p.getDeltaMovement().scale(20 * CsMove.UNITS_PER_BLOCK);
			cs = false;
			ladder = false;
			duck = 0;
			max = cap = Double.NaN;
			stamina = 0;
			sample(1 / 20.0, Math.hypot(d.x, d.z), d.y, p.getY(), p.onGround(), false, 0);
		}
	}

	/** One CS movement step done (CsPlayerMovement): its velocity (u/s) and state. */
	static void step(LocalPlayer p, Vec3 vel, boolean onGround, boolean jumped, boolean onLadder, double maxSpeed, double staminaNow,
			double duckAmount, double landSpeed) {
		cs = true;
		ladder = onLadder;
		duck = duckAmount;
		max = maxSpeed;
		stamina = staminaNow;
		cap = staminaNow > 0 ? maxSpeed * Math.max(CsMove.STAMINA_SPEED_MIN, 1 - CsMove.STAMINA_SPEED * staminaNow / 100) : maxSpeed;
		sample(CsMove.TICK, Math.hypot(vel.x, vel.z), vel.y, p.getY(), onGround, jumped, landSpeed);
	}

	/**
	 * A jump left the ground (CsPlayerMovement): pressed {@code seconds} after its landing (before it: negative; -1: auto
	 * bunny hopping, no fresh press), whether it kept the speed it landed with, and the speed it left with.
	 */
	static void jump(double seconds, boolean keptSpeed, double speed) {
		since = seconds;
		kept = keptSpeed;
		leftWith = speed;
	}

	private static void sample(double dt, double speed, double vertical, double y, boolean onGround, boolean jumped, double landSpeed) {
		now += dt;
		boolean landed = onGround && !wasGround;
		wasGround = onGround;
		vy = vertical;
		ground = onGround;
		if (jumped) {
			hopFrom = now;
			hopFromY = groundY;
			hopPeak = y;
		} else if (!Double.isNaN(hopFrom)) {
			hopPeak = Math.max(hopPeak, y);
			if (landed) {
				lastHeight = hopPeak - hopFromY;
				lastAir = now - hopFrom;
				lastLand = landSpeed;
				hopFrom = Double.NaN;
			}
		}
		if (onGround) {
			groundY = y;
		}
		TIME[head] = now;
		SPEED[head] = (float) speed;
		EVENT[head] = (byte) (jumped ? 1 : landed ? 2 : 0);
		head = (head + 1) % SAMPLES;
		count = Math.min(count + 1, SAMPLES);
	}

	private static float speedNow() {
		return count == 0 ? 0f : SPEED[(head - 1 + SAMPLES) % SAMPLES];
	}

	/** The panel's lines (null when off): the title, then (under it, EXTRA_HEIGHT) the numbers and the graph, then the rest. */
	public static List<Component> panel() {
		Minecraft mc = Minecraft.getInstance();
		if (!on || mc.player == null) {
			return null;
		}
		LocalPlayer p = mc.player;
		List<Component> lines = new ArrayList<>();
		lines.add(DebugPanels.uni("MOVEMENT DEBUG  (" + (GunKeys.MOVEMENT_DEBUG.isUnbound() ? "its key in Controls"
				: GunKeys.MOVEMENT_DEBUG.getTranslatedKeyMessage().getString()) + " to close)"));
		String state;
		if (!cs) {
			state = !MovementSettings.enabled ? "VANILLA MOVEMENT (CS movement off)" : p.getAbilities().flying ? "FLYING (vanilla)"
					: p.isFallFlying() ? "GLIDING (vanilla)" : p.isPassenger() ? "RIDING (vanilla)"
					: p.isInWater() || p.isSwimming() ? "IN WATER (vanilla)" : p.isInLava() ? "IN LAVA (vanilla)" : "VANILLA";
		} else {
			state = ladder ? "ON LADDER" : ground ? (duck > 0.5 ? "ON GROUND, CROUCHED" : "ON GROUND") : duck > 0.5 ? "AIRBORNE, CROUCHED" : "AIRBORNE";
		}
		lines.add(DebugPanels.uni("state            ").append(DebugPanels.uni(state).withColor(0xFFFFFF)));
		boolean air = cs && !ground && !ladder;
		boolean friction = cs && ground && !ladder;
		lines.add(DebugPanels.uni("air acceleration ").append(onOff(air))
				.append(DebugPanels.uni("    ground friction ")).append(onOff(friction)));
		if (cs) {
			String crouch = duck > 0 ? String.format("   crouch %.0f%%", duck * 100) : "";
			lines.add(DebugPanels.uni(String.format("max speed        %.0f u/s (%s)%s", max, p.getMainHandItem().isEmpty() ? "empty hands"
					: p.getMainHandItem().getHoverName().getString(), crouch)));
			lines.add(DebugPanels.uni(String.format("stamina          %.1f / %.0f", stamina, CsMove.staminaMax))
					.append(DebugPanels.uni(stamina <= 0 ? "   no slow-down" : ground ? String.format("   speed held to %.0f u/s (%.0f%%)", cap, cap / max * 100)
							: String.format("   recovering (on the ground now: held to %.0f u/s)", cap)).withColor(stamina > 0 && ground ? ORANGE : GREY)));
		}
		if (Double.isNaN(since)) {
			lines.add(DebugPanels.uni("jump timing      no jump yet").withColor(GREY));
		} else {
			String when = since == -1 ? "auto bunny hop" : since < 0 ? String.format("pressed %.1f ms before landing", -since * 1000)
					: since >= 1 ? String.format("pressed %.1f s after landing", since) : String.format("pressed %.1f ms after landing", since * 1000);
			lines.add(DebugPanels.uni("jump timing      " + when + ": ")
					.append(DebugPanels.uni(kept ? String.format("kept %.0f u/s", leftWith) : String.format("slowed to %.0f u/s", leftWith))
							.withColor(kept ? GREEN : ORANGE)));
			lines.add(DebugPanels.uni(String.format("                 (a jump from %.0f ms before to %.0f ms after landing keeps its speed%s)",
					CsMove.BHOP_EARLY * 1000, CsMove.BHOP_LATE * 1000, CsMove.autoBhop ? "; auto bunny hop on" : "")).withColor(GREY));
		}
		if (!Double.isNaN(lastHeight)) {
			lines.add(DebugPanels.uni(String.format("last hop         %.2f blocks up, %.2f s in the air, landed at %.0f u/s",
					lastHeight, lastAir, lastLand)));
		}
		lines.add(DebugPanels.uni(String.format("sv_gravity %s  sv_jump_impulse %s  sv_airaccelerate %s  sv_maxvelocity %s%s",
				fmt(CsMove.gravity), fmt(CsMove.jumpImpulse), fmt(CsMove.airAccelerate), fmt(CsMove.maxVelocity),
				CsMove.enableBhop ? "  sv_enablebunnyhopping 1" : "")).withColor(GREY));
		return lines;
	}

	private static Component onOff(boolean active) {
		return DebugPanels.uni(active ? "ACTIVE" : "INACTIVE").withColor(active ? GREEN : GREY);
	}

	private static String fmt(double v) {
		return v == Math.rint(v) ? Long.toString(Math.round(v)) : String.format("%.2f", v);
	}

	/** The numbers and the graph, at (x, y), {@code w} wide (DebugPanels, under the title). */
	public static void drawExtra(GuiGraphicsExtractor g, int x, int y, int w) {
		var font = Minecraft.getInstance().font;
		float speed = speedNow();
		// green over the max speed (gained in the air), orange while the landing slow-down holds it
		int color = cs && speed > max + 0.5 ? GREEN : cs && ground && stamina > 0 ? ORANGE : 0xFFFFFF;
		String h = String.format("%.1f", speed);
		big(g, h, x, y + 4, color);
		g.text(font, DebugPanels.uni("u/s horizontal"), x + font.width(DebugPanels.uni(h)) * 2 + 4, y + 13, GREY | 0xFF000000, true);
		int half = x + w / 2 + 10;
		String v = String.format("%+.2f", vy);
		big(g, v, half, y + 4, 0xFFFFFF);
		g.text(font, DebugPanels.uni("u/s vertical"), half + font.width(DebugPanels.uni(v)) * 2 + 4, y + 13, GREY | 0xFF000000, true);

		int gx = x;
		int gy = y + NUMBERS_HEIGHT;
		int gw = w;
		int gh = GRAPH_HEIGHT;
		g.fill(gx, gy, gx + gw, gy + gh, 0x80000000);
		// the scale: past the fastest speed shown, in steps of 50 (at least 300)
		float peak = 0f;
		for (int i = 0; i < count; i++) {
			int k = (head - 1 - i + SAMPLES) % SAMPLES;
			if (now - TIME[k] > WINDOW) {
				break;
			}
			peak = Math.max(peak, SPEED[k]);
		}
		double top = Math.max(300, Math.ceil(peak * 1.15 / 50) * 50);
		for (int line = 100; line < top; line += 100) {
			g.horizontalLine(gx, gx + gw - 1, gy + gh - 1 - (int) (line / top * (gh - 1)), 0x30FFFFFF);
		}
		if (cs && max > 0) {
			int my = gy + gh - 1 - (int) (max / top * (gh - 1));
			for (int px = gx; px < gx + gw; px += 4) {
				g.horizontalLine(px, Math.min(px + 1, gx + gw - 1), my, 0x90FFFFFF);
			}
			g.text(font, DebugPanels.uni(String.format("%.0f max", max)), gx + gw - 2 - font.width(DebugPanels.uni(String.format("%.0f max", max))),
					my - 10, GREY | 0xFF000000, true);
		}
		g.text(font, DebugPanels.uni(fmt(top)), gx + 2, gy + 1, 0xFF808080, false);
		// the speed: a line from sample to sample, newest at the right; jumps (blue) and landings (orange) along the bottom
		int prevX = Integer.MIN_VALUE;
		int prevY = 0;
		for (int i = count - 1; i >= 0; i--) {
			int k = (head - 1 - i + SAMPLES) % SAMPLES;
			double age = now - TIME[k];
			if (age > WINDOW) {
				continue;
			}
			int px = gx + (int) ((1 - age / WINDOW) * (gw - 1));
			int py = gy + gh - 1 - (int) (Math.min(SPEED[k], top) / top * (gh - 1));
			if (EVENT[k] == 1) {
				g.verticalLine(px, gy + gh - 7, gy + gh - 1, 0xFF60A0FF);
			} else if (EVENT[k] == 2) {
				g.verticalLine(px, gy + gh - 7, gy + gh - 1, 0xFF000000 | ORANGE);
			}
			if (prevX != Integer.MIN_VALUE) {
				if (px > prevX + 1) {
					g.horizontalLine(prevX, px, prevY, 0xFF000000 | GREEN);
				}
				g.fill(px, Math.min(prevY, py), px + 1, Math.max(prevY, py) + 1, 0xFF000000 | GREEN);
			}
			prevX = px;
			prevY = py;
		}
		g.text(font, DebugPanels.uni(String.format("horizontal speed, last %.0f s   ", WINDOW)), gx, gy + gh + 2, GREY | 0xFF000000, true);
		int lx = gx + font.width(DebugPanels.uni(String.format("horizontal speed, last %.0f s   ", WINDOW)));
		g.text(font, DebugPanels.uni("| jump  "), lx, gy + gh + 2, 0xFF60A0FF, true);
		g.text(font, DebugPanels.uni("| landing"), lx + font.width(DebugPanels.uni("| jump  ")), gy + gh + 2, 0xFF000000 | ORANGE, true);
	}

	/** Text at twice the size. */
	private static void big(GuiGraphicsExtractor g, String s, int x, int y, int color) {
		g.pose().pushMatrix();
		g.pose().translate(x, y);
		g.pose().scale(2f, 2f);
		g.text(Minecraft.getInstance().font, DebugPanels.uni(s), 0, 0, 0xFF000000 | color, true);
		g.pose().popMatrix();
	}
}
