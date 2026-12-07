package dev.countercraft.client.retakes;

import dev.countercraft.CounterCraft;
import dev.countercraft.client.death.DeathCam;
import dev.countercraft.client.loadout.CsUi;
import dev.countercraft.client.radio.Pings;
import dev.countercraft.gun.GunItem;
import dev.countercraft.gun.KnifeItem;
import dev.countercraft.net.RetakesIntroPayload;
import dev.countercraft.retakes.Retakes;
import dev.countercraft.team.Teams;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.PlayerFaceExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.sdl.SDLMouse;

/**
 * Minecraft Retakes' team intro, as CS2's (panorama teamintromenu, its layout, styles and timings): the screen goes
 * black, fades in on the team lined up (the camera closing in slowly), CS2's team intro sting plays, and each agent's
 * name comes up over them one a second; after {@link Retakes#INTRO_SECONDS} it fades to black, the view comes back to
 * you, and the black fades away. Over it, at the top, the team's tint, its logo, the dimension ("THE NETHER", where
 * CS2 has the half) and "Playing as Terrorists". Each agent plays one of CS2's team intro gestures for what they hold.
 * Nothing can be done meanwhile (no cursor, no HUD); Minecraft's font.
 *
 * <p>Approximated (flagged): the camera's path and FOV (CS2's comes from the map; ours is framed from CS2's team intro
 * editor models), the names' avatar box (CS2's is the team counter's tile with the Steam avatar; ours is the player's
 * face on the team colour).</p>
 */
public final class TeamIntroScreen extends Screen {
	private static final Identifier T_LOGO = CounterCraft.id("textures/gui/team/t_logo.png");
	private static final Identifier CT_LOGO = CounterCraft.id("textures/gui/team/ct_logo.png");
	private static final Identifier STING = CounterCraft.id("uipanorama.teamintro");
	/** CS2's timings (s): black at first, then the fade in (and the sting, which has its own 0.5 s delay). */
	private static final float BLACK = 0.5f;
	private static final float FADE = 0.5f;
	private static final float STING_AT = BLACK + 0.5f;
	/** A teammate's name every second, each fading in over 0.2 s. */
	private static final float NAME_EVERY = 1f;
	private static final float NAME_FADE = 0.2f;
	/** The top of an agent's head above its head bone (blocks, by eye). */
	private static final double HEAD_TOP = 0.25;
	/** The camera's FOV (degrees, vertical; not CS2's, which is unknown here). */
	public static final float FOV = 70f;
	/** CS2's team tints at the top (teamintro-root): rgba(92, 74, 33, 0.8) T, rgba(37, 75, 105, 0.8) CT. */
	private static final int T_TINT = 0x5C4A21;
	private static final int CT_TINT = 0x254B69;

	private static TeamIntroScreen playing;

	private final RetakesIntroPayload intro;
	private final long started = System.nanoTime();
	/** Each lined-up agent's gesture (entity id to clip). */
	private final Map<Integer, String> clips = new HashMap<>();
	private boolean stung;

	TeamIntroScreen(RetakesIntroPayload intro) {
		super(Component.literal("Team Intro"));
		this.intro = intro;
	}

	/** The intro's camera while it plays (null otherwise): see CameraMixin. */
	public static DeathCam.Pose camera() {
		TeamIntroScreen s = playing;
		if (s == null || s.seconds() >= Retakes.INTRO_SECONDS + FADE * 2) {
			return null;
		}
		float t = (float) Math.min(1.0, s.seconds() / Retakes.INTRO_SECONDS);
		float e = t * t * (3 - 2 * t);
		Vec3 pos = s.intro.from().lerp(s.intro.to(), e);
		Vec3 d = s.intro.look().subtract(pos);
		float yaw = (float) Math.toDegrees(Math.atan2(-d.x, d.z));
		float pitch = (float) -Math.toDegrees(Math.atan2(d.y, Math.hypot(d.x, d.z)));
		return new DeathCam.Pose(pos, yaw, pitch, 1f);
	}

	/** The intro is on (the HUD and name tags stay away). */
	public static boolean active() {
		return playing != null;
	}

	/** The gesture this player's agent plays now, or null (not in the lineup). */
	public static String clip(Player p) {
		TeamIntroScreen s = playing;
		return s == null || camera() == null ? null : s.clips.get(p.getId());
	}

	/** How far into the gestures (s). */
	public static float clipTime() {
		TeamIntroScreen s = playing;
		return s == null ? 0f : (float) s.seconds();
	}

	private double seconds() {
		return (System.nanoTime() - started) / 1e9;
	}

	@Override
	protected void init() {
		playing = this;
		SDLMouse.SDL_HideCursor();
		// (CS2's intro opens the round: the music kit's round start music is the round's, RetakesClient)
		if (clips.isEmpty() && minecraft.level != null) {
			for (int i = 0; i < intro.lineup().size(); i++) {
				Entity e = minecraft.level.getEntity(intro.lineup().get(i));
				if (e instanceof Player p) {
					clips.put(p.getId(), gesture(Teams.CT.equals(intro.team()), p.getMainHandItem(), i));
				}
			}
		}
	}

	@Override
	public void removed() {
		if (playing == this) {
			playing = null;
		}
		SDLMouse.SDL_ShowCursor();
		super.removed();
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}

	@Override
	public boolean shouldCloseOnEsc() {
		return false;
	}

	@Override
	public void tick() {
		if (!stung && seconds() >= STING_AT) {
			stung = true;
			minecraft.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvent.createVariableRangeEvent(STING), 1f, 1f));
		}
		if (seconds() >= Retakes.INTRO_SECONDS + FADE * 3) {
			onClose();
		}
	}

	@Override
	public void extractBackground(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
		// the world shows through
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
		double t = seconds();
		float end = Retakes.INTRO_SECONDS;
		float k = CsUi.k(height);
		boolean ct = Teams.CT.equals(intro.team());
		if (t < end + FADE * 2) {
			// the team's tint over the top quarter
			int tint = ct ? CT_TINT : T_TINT;
			g.fillGradient(0, 0, width, height / 4, 0xCC000000 | tint, tint);
			// the header: the logo (100 px box, 10 px padding, 30 px down), the dimension (50 px, upper case), the team (25 px)
			CsUi.image(g, ct ? CT_LOGO : T_LOGO, width / 2f - 40 * k, 40 * k, 80 * k, 80 * k, 256, 256, 0xFFFFFFFF);
			CsUi.text(g, Retakes.dimName(dimKey()).toUpperCase(java.util.Locale.ROOT), width / 2f, 138 * k, 50, height, 0xFFFFFFFF, 0);
			CsUi.text(g, "Playing as " + Retakes.teamName(intro.team()), width / 2f, 196 * k, 25, height, 0xFFFFFFFF, 0);
			names(g, t, k);
		}
		// the fade: black at first, in, out at the end and back to your view, then away
		float black;
		if (t < BLACK) {
			black = 1f;
		} else if (t < BLACK + FADE) {
			black = 1f - (float) (t - BLACK) / FADE;
		} else if (t < end) {
			black = 0f;
		} else if (t < end + FADE) {
			black = (float) (t - end) / FADE;
		} else if (t < end + FADE * 2) {
			black = 1f;
		} else {
			black = Math.max(0f, 1f - (float) (t - end - FADE * 2) / FADE);
		}
		if (black > 0f) {
			g.fill(0, 0, width, height, Math.round(255 * black) << 24);
		}
	}

	/** Each agent's name and avatar over them (bottom 10 px above the head), one more a second. */
	private void names(GuiGraphicsExtractor g, double t, float k) {
		if (minecraft.level == null) {
			return;
		}
		for (int i = 0; i < intro.lineup().size(); i++) {
			float a = (float) Math.min(1.0, Math.max(0.0, (t - NAME_EVERY * (i + 1)) / NAME_FADE));
			Entity e = minecraft.level.getEntity(intro.lineup().get(i));
			if (a <= 0f || !(e instanceof Player p)) {
				continue;
			}
			Vec3 feet = p.getPosition(minecraft.getDeltaTracker().getGameTimeDeltaPartialTick(true));
			// CS2 hangs it from the neck bone; with our closer camera that's over the face, so from the top of the head
			Vec3 head = dev.countercraft.client.agent.AgentClient.boneAt(p.getId(), feet, "head_0");
			float[] at = Pings.toScreen(head != null ? head.add(0, HEAD_TOP, 0) : feet.add(0, 1.95, 0), width, height);
			if (at == null) {
				continue;
			}
			int color = Pings.color(intro.colors().get(i));
			// CS2 cuts names at 160 px in its condensed font; Minecraft's is wider, so more room
			String name = CsUi.fit(p.getName().getString(), 260 * k, 30, height);
			float bottom = at[1] - 10 * k;
			float nameY = bottom - 30 * k;
			float box = 48 * k;
			float bx = at[0] - box / 2;
			float by = nameY - 4 * k - box;
			int alpha = Math.round(255 * a) << 24;
			g.fill(Math.round(bx), Math.round(by), Math.round(bx + box), Math.round(by + box), Math.round(0xF0 * a) << 24 | (Teams.CT.equals(intro.team())
					? CsUi.CT_COLOR : CsUi.T_COLOR) & 0xFFFFFF);
			PlayerInfo info = minecraft.getConnection() != null ? minecraft.getConnection().getPlayerInfo(p.getUUID()) : null;
			if (info != null && a >= 1f) {
				int inner = Math.round(40 * k);
				PlayerFaceExtractor.extractRenderState(g, info.getSkin(), Math.round(at[0] - inner / 2f), Math.round(by + (box - inner) / 2), inner);
			}
			CsUi.text(g, name, at[0], nameY, 30, height, alpha | brighter(color), 0);
		}
	}

	/** CS2 washes the name in the player colour at brightness 2. */
	private static int brighter(int rgb) {
		int r = Math.min(255, (rgb >> 16 & 0xFF) * 3 / 2 + 40);
		int gr = Math.min(255, (rgb >> 8 & 0xFF) * 3 / 2 + 40);
		int b = Math.min(255, (rgb & 0xFF) * 3 / 2 + 40);
		return r << 16 | gr << 8 | b;
	}

	private net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimKey() {
		Identifier id = Identifier.tryParse(intro.dim());
		return id == null ? net.minecraft.world.level.Level.OVERWORLD
				: net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.DIMENSION, id);
	}

	/**
	 * CS2's team intro gestures (animation/anims/ui_anims/intro_anims) for what an agent holds: the gun's own where CS2
	 * has one, else one for its kind of gun, else a knife's; two to pick from, they take turns down the line.
	 */
	static String gesture(boolean ct, ItemStack held, int slot) {
		String side = ct ? "ct" : "t";
		String[] pick;
		if (held.getItem() instanceof GunItem gun) {
			String id = gun.weaponId();
			String type = gun.spec().type();
			pick = ct ? switch (id) {
				case "awp" -> new String[] {"v2_awp"};
				case "deagle" -> new String[] {"v2_deagle", "v3_deagle"};
				case "m4a1" -> new String[] {"v2_m4a1"};
				case "m4a1_silencer" -> new String[] {"v3_m4a1s"};
				case "mp9" -> new String[] {"v2_mp9"};
				case "aug" -> new String[] {"v3_aug"};
				case "famas" -> new String[] {"v3_famas"};
				case "p90" -> new String[] {"v3_p90"};
				default -> switch (type) {
					case "pistol" -> new String[] {"v2_deagle", "v3_deagle"};
					case "submachinegun" -> new String[] {"v2_mp9", "v3_p90"};
					case "sniper_rifle" -> new String[] {"v2_awp"};
					default -> new String[] {"v2_m4a1", "v3_m4a1s"};
				};
			} : switch (id) {
				case "ak47" -> new String[] {"v2_ak", "v3_ak"};
				case "awp" -> new String[] {"v2_awp"};
				case "galilar" -> new String[] {"v2_galil"};
				case "tec9" -> new String[] {"v2_tec9"};
				case "elite" -> new String[] {"v3_elites"};
				case "sg556" -> new String[] {"v3_sg553"};
				case "ump45" -> new String[] {"v3_ump"};
				default -> switch (type) {
					case "pistol" -> new String[] {"v2_tec9"};
					case "submachinegun" -> new String[] {"v3_ump"};
					case "sniper_rifle" -> new String[] {"v2_awp"};
					default -> new String[] {"v2_ak", "v3_ak"};
				};
			};
		} else if (held.getItem() instanceof KnifeItem knife && knife.weaponId().equals("knife_push")) {
			pick = ct ? new String[] {"v2_pushknife"} : new String[] {"v2_pushknife", "v3_pushknife"};
		} else {
			pick = ct ? new String[] {"v2_knife"} : new String[] {"v2_knife", "v3_knife"};
		}
		return "intro/" + side + "/" + side + "_intro_" + pick[slot % pick.length];
	}
}
