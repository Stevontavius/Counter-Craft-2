package dev.countercraft.client.agent;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.countercraft.CounterCraft;
import dev.countercraft.ModComponents;
import dev.countercraft.client.movement.CsPlayerMovement;
import dev.countercraft.client.movement.MovementKeys;
import dev.countercraft.gun.CsWeapon;
import dev.countercraft.gun.GrenadeItem;
import dev.countercraft.gun.GunItem;
import dev.countercraft.gun.KnifeItem;
import dev.countercraft.net.AgentAnimPayload;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Players drawn as CS2 agents (the default T agent for now): loads the converted agent data, keeps one
 * {@link AgentAnimator} per player, feeds it each frame from the player's movement, view and held weapon, and takes
 * weapon actions from this client's guns and from the server (other players).
 */
public final class AgentClient {
	/** CS2's default agents (items_game customplayer_t_map_based / customplayer_ct_map_based). */
	public static final String AGENT = "tm_phoenix";
	public static final String AGENT_CT = "ctm_sas";
	private static final double UNITS = 39.37;
	/** First-person legs: the pelvis stays at least this far below the eye. */
	private static final float LEGS_EYE_CLEARANCE = 0.45f;
	/** First-person legs: how far above the bottom edge of the view their cut-off top is kept out of sight (degrees). */
	private static final double LEGS_EDGE_MARGIN = 4;
	/** First-person legs: at most this far back (blocks; see legsWarp). */
	private static final double LEGS_MAX_BACK = 1.2;

	private static AgentData data;
	private static boolean loadFailed;
	private static final Map<Integer, State> STATES = new HashMap<>();

	private static final class State {
		final AgentAnimator anim;
		long lastNanos;
		Vec3 lastPos;
		double vx;
		double vy;
		double vz;
		float crouch;
		boolean wasGround = true;
		/** Vanilla arm swing seen last frame (a new swing starts the third-person attack). */
		boolean wasSwinging;
		float lastSwing;
		final AgentRenderer renderer = new AgentRenderer();
		String gun;
		boolean heldBlock;
		/** Equipped gloves (null: the agent's own). */
		dev.countercraft.client.skins.Skins.Glove glove;
		String agent = AGENT;
		dev.countercraft.client.skins.Skins.Skin skin;
		boolean visible = true;
		Vec3 muzzle;
		long muzzleAt;
		String team = dev.countercraft.team.Teams.T;
		/** Minecraft's armor layer draws the helmet from a state of its own (unturned head, only the head slot). */
		net.minecraft.client.renderer.entity.state.HumanoidRenderState helmetState;
		/** Whether the off-hand item is drawn (not in CS mode: the CS hotbar has no off hand). */
		boolean offhand;
		/** A shield in the left hand: how far its arm is up into the block (0 at rest, 1 blocking). */
		float shieldBlock = -1f;
		/** Sitting (riding): 0 standing .. 1 seated, eased. */
		float sit;

		State(AgentData d) {
			anim = new AgentAnimator(d);
		}
	}

	private AgentClient() {
	}

	public static void reload(ResourceManager rm) {
		data = null;
		loadFailed = false;
		STATES.clear();
		try {
			data = AgentData.load(path -> {
				try (InputStream in = rm.open(CounterCraft.id("agents/" + path))) {
					return in.readAllBytes();
				}
			});
			if (data.model(AGENT) == null) {
				data = null;
			}
			CounterCraft.LOG.info("[countercraft] agents: {} ready", data == null ? "none" : AGENT);
			dev.countercraft.gun.Hitboxes.set(null, null);
			if (data != null) {
				try (InputStream in = rm.open(CounterCraft.id("agents/hitboxes.json"))) {
					int n = HitboxPoser.pose(data, in.readAllBytes());
					CounterCraft.LOG.info("[countercraft] CS2 hitboxes: {} capsules", n);
				} catch (Exception e) {
					CounterCraft.LOG.info("[countercraft] no CS2 hitboxes ({}): targets keep Minecraft's boxes", e.toString());
				}
			}
		} catch (Exception e) {
			loadFailed = true;
			CounterCraft.LOG.info("[countercraft] no agent data ({}): players keep the Minecraft model until converter/agent runs", e.toString());
		}
	}

	public static boolean enabled() {
		return data != null;
	}

	public static void clear() {
		STATES.clear();
	}

	/**
	 * Every client tick: drop the animation state of entities that are gone (a respawn is a new entity, a player who
	 * left or went out of range is removed), so dead bodies' animators and mesh buffers don't pile up.
	 */
	public static void prune(Minecraft mc) {
		if (mc.level == null) {
			STATES.clear();
			return;
		}
		if (mc.level.getGameTime() % 20 != 0) {
			return;
		}
		STATES.keySet().removeIf(id -> mc.level.getEntity(id) == null);
	}

	private static State state(int id) {
		return STATES.computeIfAbsent(id, k -> new State(data));
	}

	/** A weapon action of some player (from the server, or this client's own). */
	public static void action(int entity, String action, String attack, float seconds) {
		dev.countercraft.client.death.SpectateViewmodel.action(entity, action, attack); // their viewmodel, if watched
		if (data != null) {
			state(entity).anim.action(action, attack, seconds);
		}
	}

	public static void onPayload(AgentAnimPayload p) {
		action(p.entity(), p.action(), p.attack(), p.seconds());
	}

	/** This client's player did something (third person and first-person legs show it at once). */
	public static void local(String action, String attack, float seconds) {
		LocalPlayer p = Minecraft.getInstance().player;
		if (p != null) {
			action(p.getId(), action, attack, seconds);
		}
	}

	/** Inspect is client-side in the mod: show it here and tell the server so others see it too. */
	public static void localInspect() {
		local("action_inspect", "", 5f);
		LocalPlayer p = Minecraft.getInstance().player;
		if (p != null && ClientPlayNetworking.canSend(AgentAnimPayload.TYPE)) {
			ClientPlayNetworking.send(new AgentAnimPayload(p.getId(), "action_inspect", "", 5f));
		}
	}

	/** Advance a player's animation for this frame (once per frame, however often it is asked). */
	public static AgentAnimator animate(AbstractClientPlayer p, float partialTick) {
		if (data == null) {
			return null;
		}
		State s = state(p.getId());
		long now = System.nanoTime();
		if (s.lastNanos != 0 && now - s.lastNanos < 2_000_000L) {
			return s.anim; // already advanced this frame
		}
		float dt = s.lastNanos == 0 ? 0f : (now - s.lastNanos) / 1e9f;
		s.lastNanos = now;
		String intro = dev.countercraft.client.retakes.TeamIntroScreen.clip(p);
		if (intro != null && s.anim.showClip(intro, dev.countercraft.client.retakes.TeamIntroScreen.clipTime())) {
			s.anim.bodyYaw = p.getYRot(); // Minecraft Retakes' team intro: CS2's gesture, facing the camera
			return s.anim;
		}
		s.anim.update(input(p, s, partialTick, dt));
		shield(p, s, dt);
		sit(p, s, dt);
		return s.anim;
	}

	/** How long sitting down or standing up takes (s; by eye). */
	private static final float SIT_TIME = 0.15f;
	/** Seated, the pelvis comes down to this height above the rider's position (blocks: Minecraft's sitting hips). */
	private static final float SEAT_HEIGHT = 0.72f;

	/** Riding anything (Minecraft sits every rider): the legs bent forward ({@link AgentAim#sitLegs}). */
	private static void sit(AbstractClientPlayer p, State s, float dt) {
		float target = seated(p) ? 1f : 0f;
		s.sit += Math.signum(target - s.sit) * Math.min(Math.abs(target - s.sit), dt / SIT_TIME);
		if (s.sit > 0f) {
			AgentAim.sitLegs(data.skeleton(), s.anim.model, s.sit);
		}
	}

	private static boolean seated(AbstractClientPlayer p) {
		return p.isPassenger(); // (as Minecraft's own model: every rider sits)
	}

	/** How far down a seated agent is drawn (blocks): its pelvis down to the seat. */
	private static float sitDrop(State s) {
		int pelvis = data.skeleton().index("pelvis");
		return pelvis < 0 ? 0f : Math.max(0f, s.anim.model[pelvis * 12 + 7] - SEAT_HEIGHT) * s.sit;
	}

	/** How long a shield's arm takes to come up into the block, or down out of it (s; set by eye). */
	private static final float SHIELD_RAISE = 0.15f;

	/** The off hand: its arm held at the side holding what's in it (a shield bent up in front while blocking). */
	private static void shield(AbstractClientPlayer p, State s, float dt) {
		s.offhand = !p.getOffhandItem().isEmpty() && (p == Minecraft.getInstance().player
				? !dev.countercraft.team.CsInventory.active(p)
				// others' CS mode isn't known here: a CS weapon in hand is taken as CS mode
				: !(p.getMainHandItem().getItem() instanceof CsWeapon));
		if (!s.offhand) {
			s.shieldBlock = -1f;
			return;
		}
		if (!(p.getOffhandItem().getItem() instanceof net.minecraft.world.item.ShieldItem)) {
			// anything else: the arm at rest at the side, holding it (AgentRenderer.submitOffhand)
			s.shieldBlock = -1f;
			AgentAim.shieldArm(data.skeleton(), s.anim.model, s.anim.aimYaw(), 0f);
			return;
		}
		float target = p.isUsingItem() && p.getUsedItemHand() == net.minecraft.world.InteractionHand.OFF_HAND ? 1f : 0f;
		s.shieldBlock = s.shieldBlock < 0f ? target : s.shieldBlock + Math.signum(target - s.shieldBlock)
				* Math.min(Math.abs(target - s.shieldBlock), dt / SHIELD_RAISE);
		AgentAim.shieldArm(data.skeleton(), s.anim.model, s.anim.aimYaw(), s.shieldBlock);
	}

	/** Gliding: the aim, relative to a body lying along the flight, that looks ahead (CS2's aim reaches about -89). */
	private static final float GLIDE_PITCH = -75f;

	private static AgentAnimator.Input input(AbstractClientPlayer p, State s, float partialTick, float dt) {
		AgentAnimator.Input in = new AgentAnimator.Input();
		in.dt = dt;
		boolean local = p instanceof LocalPlayer lp && CsPlayerMovement.handles(lp) && CsPlayerMovement.active();
		if (local) {
			Vec3 v = CsPlayerMovement.velocity();
			s.vx = v.x;
			s.vy = v.y;
			s.vz = v.z;
			in.onGround = CsPlayerMovement.onGround();
			in.crouch = CsPlayerMovement.duck(partialTick);
			in.walking = MovementKeys.WALK.isDown();
		} else {
			// other players: velocity from their tick-to-tick movement, lightly smoothed
			double k = Math.min(1.0, dt * 12.0);
			s.vx += ((p.getX() - p.xo) * 20 * UNITS - s.vx) * k;
			s.vy += ((p.getY() - p.yo) * 20 * UNITS - s.vy) * k;
			s.vz += ((p.getZ() - p.zo) * 20 * UNITS - s.vz) * k;
			in.onGround = p.onGround();
			float target = p.isCrouching() || p.hasPose(Pose.CROUCHING) ? 1f : 0f;
			s.crouch += Math.signum(target - s.crouch) * Math.min(Math.abs(target - s.crouch), dt / 0.2f);
			in.crouch = s.crouch;
			double sp = Math.hypot(s.vx, s.vz);
			in.walking = sp > 5 && sp < 150 && in.crouch < 0.5f;
		}
		if (seated(p)) {
			// carried, not walking: the legs sit (sit), the rest stands still
			s.vx = 0;
			s.vy = 0;
			s.vz = 0;
			in.onGround = true;
		}
		in.vx = s.vx;
		in.vy = s.vy;
		in.vz = s.vz;
		in.jumped = s.wasGround && !in.onGround && s.vy > 50;
		s.wasGround = in.onGround;
		in.onLadder = p.onClimbable() && !in.onGround;
		// a planted bomb says who's defusing it (synced to everyone)
		for (dev.countercraft.gun.PlantedC4 bomb : p.level().getEntitiesOfClass(dev.countercraft.gun.PlantedC4.class, p.getBoundingBox().inflate(4))) {
			in.defusing |= bomb.defuser() == p.getId();
		}
		in.yaw = p.getViewYRot(partialTick);
		// the third-person pose in first person too: a shader pack's shadow pass draws your agent (its shadow is CS2's
		// world model's, as in CS2), and your first-person legs are the same body below the waist (submitLegs)
		in.pitch = p.getViewXRot(partialTick);
		if (p.isFallFlying()) {
			// gliding, the body lies along the flight (see submit): the head and arms look ahead along it
			float t = p.getFallFlyingTicks() + partialTick;
			in.pitch += (GLIDE_PITCH - in.pitch) * Math.min(1f, t * t / 100f);
		} else {
			// swimming (and crawling) lies flat the same way: the same look ahead
			in.pitch += (GLIDE_PITCH - in.pitch) * p.getSwimAmount(partialTick);
		}
		if (!in.onGround) {
			Vec3 from = p.getPosition(partialTick);
			BlockHitResult hit = p.level().clip(new ClipContext(from, from.add(0, -6, 0), ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, p));
			in.heightAboveGround = (float) ((hit.getType() == HitResult.Type.MISS ? 6.0 : from.y - hit.getLocation().y) * UNITS);
		}
		weapon(wielded(p) ? p.getMainHandItem() : ItemStack.EMPTY, in);
		swing(p, s);
		return in;
	}

	/**
	 * Minecraft attacks (hitting or mining with the hand or a non-CS item) in third person: an item swings like CS2's
	 * knife slash (the agent holds Minecraft items in the knife pose); an empty hand throws a punch. CS2 no longer
	 * ships Danger Zone's fist animations, so the punch is procedural (the right hand jabs along the aim, see
	 * {@link AgentAnimator#punch}): an approximation.
	 */
	private static void swing(AbstractClientPlayer p, State s) {
		var current = p.getCurrentSwing();
		boolean swinging = p.isSwinging() && current != null && current.hand() == net.minecraft.world.InteractionHand.MAIN_HAND;
		float progress = p.getSwingAnimation(1f);
		// a new swing: one starts, or a running one restarts (its progress jumps back)
		boolean fresh = swinging && (!s.wasSwinging || progress < s.lastSwing - 0.05f);
		s.wasSwinging = swinging;
		s.lastSwing = progress;
		if (!fresh || p.getMainHandItem().getItem() instanceof dev.countercraft.gun.CsWeapon) {
			return;
		}
		if (p.getMainHandItem().isEmpty()) {
			s.anim.punch();
		} else if (current.animation().type() == net.minecraft.world.item.SwingAnimationType.STAB) {
			// a spear's jab: CS2's knife stab (a thrust), with Minecraft's own spear motion on the item (AgentRenderer.submitItem)
			s.anim.action("action_attack", "attack_knife_heavymiss", Math.max(0.4f, current.durationTicks() / 20f));
		} else {
			s.anim.action("action_attack", "attack_knife_lightmiss", 0.4f);
		}
	}

	/**
	 * Whether this player wields what's in their hand as a CS weapon: yours only in CS mode (a CS weapon in the
	 * Minecraft hotbar is just an item); other players' CS mode isn't known here, so theirs always.
	 */
	private static boolean wielded(AbstractClientPlayer p) {
		return p != Minecraft.getInstance().player || dev.countercraft.team.CsInventory.active(p);
	}

	/** CS2's weapon_type / weapon_category ids for a held item ("" for anything that isn't a CS weapon). */
	static void weapon(ItemStack stack, AgentAnimator.Input in) {
		if (!(stack.getItem() instanceof CsWeapon w)) {
			// anything else (Minecraft items, empty hand): CS2's default knife animations, third person only
			in.weaponType = "weapon_knife";
			in.weaponCategory = "weapon_category_knife";
			return;
		}
		String id = w.weaponId();
		in.weaponType = weaponType(id);
		in.deploySeconds = w.deploySeconds();
		if (stack.getItem() instanceof GunItem gun) {
			in.weaponCategory = switch (gun.spec().type()) {
				case "rifle" -> "weapon_category_rifle";
				case "sniper_rifle" -> "weapon_category_sniper";
				case "submachinegun" -> "weapon_category_smg";
				case "shotgun" -> "weapon_category_shotgun";
				case "machinegun" -> "weapon_category_machinegun";
				default -> "weapon_category_pistol";
			};
			in.silenced = gun.silenced(stack);
			in.ammo = stack.getOrDefault(ModComponents.AMMO, 1);
		} else if (stack.getItem() instanceof KnifeItem) {
			in.weaponCategory = "weapon_category_knife";
		} else if (stack.getItem() instanceof GrenadeItem) {
			in.weaponCategory = "weapon_category_grenade";
		} else if (stack.getItem() instanceof dev.countercraft.gun.C4Item) {
			in.weaponCategory = "weapon_category_equipment"; // CS2's (weapon type weapon_c4)
		}
	}

	static String weaponType(String id) {
		return switch (id) {
			case "knife_ct" -> "weapon_knife";
			case "knife_navaja" -> "weapon_knife_gypsy_jackknife";
			case "knife_talon" -> "weapon_knife_widowmaker";
			case "knife_bowie" -> "weapon_knife_survival_bowie";
			default -> "weapon_" + id;
		};
	}

	/** Render-state extraction of a player (third person, other players): advance their animation, note the held gun. */
	public static void extract(AbstractClientPlayer p, net.minecraft.client.renderer.entity.state.AvatarRenderState state, float partialTick) {
		if (data == null || p.isSpectator()) {
			return;
		}
		State s = state(p.getId());
		animate(p, partialTick);
		ItemStack held = p.getMainHandItem();
		s.gun = wielded(p) && held.getItem() instanceof CsWeapon w ? w.weaponId() : null;
		s.heldBlock = held.getItem() instanceof net.minecraft.world.item.BlockItem;
		s.skin = s.gun == null ? null : dev.countercraft.client.skins.Skins.of(held);
		s.team = dev.countercraft.team.Teams.of(p);
		s.agent = agentFor(p);
		s.glove = gloveFor(p);
		s.visible = !p.isInvisible();
	}

	/** Draw a player as their agent; false to let Minecraft draw them (no agent data, invisible, spectator). */
	/** A player's agent as last animated: model name, bone matrices (model space) and body yaw; null if none. */
	public record Snapshot(String agent, float[] model, float bodyYaw) {
	}

	/** A hit on this player: their agent flinches (CS2's flinch for {@code group}, from {@code fromX, fromZ}: see AgentAnimator). */
	public static void flinch(int entityId, int group, double fromX, double fromZ) {
		State s = STATES.get(entityId);
		if (s != null && !Float.isNaN(s.anim.bodyYaw)) {
			s.anim.flinch(group, fromX, fromZ);
		}
	}

	public static Snapshot snapshot(int entityId) {
		State s = STATES.get(entityId);
		if (data == null || s == null || Float.isNaN(s.anim.bodyYaw)) {
			return null;
		}
		return new Snapshot(s.agent, s.anim.model.clone(), s.anim.bodyYaw);
	}

	/** Where bone {@code name} of this player's agent is, their feet at {@code feet} (as last animated), or null. */
	public static Vec3 boneAt(int entityId, Vec3 feet, String name) {
		State s = STATES.get(entityId);
		int b = data == null ? -1 : data.skeleton().index(name);
		return s == null || b < 0 || Float.isNaN(s.anim.bodyYaw) ? null : bone(s.anim, feet, b);
	}

	/** Where this player's agent drew its gun's muzzle in the last 0.2 s (world position), or null. */
	public static Vec3 muzzle(int entityId) {
		State s = STATES.get(entityId);
		return s == null || s.muzzle == null || System.nanoTime() - s.muzzleAt > 200_000_000L ? null : s.muzzle;
	}

	public static boolean submit(net.minecraft.client.renderer.entity.state.AvatarRenderState state, PoseStack ps,
			net.minecraft.client.renderer.SubmitNodeCollector collector, net.minecraft.client.renderer.entity.LivingEntityRenderer<?, ?, ?> renderer) {
		if (data == null || state.isSpectator) {
			return false;
		}
		if (Ragdolls.replaces(state.id)) {
			return true; // drawn as their ragdoll instead
		}
		State s = STATES.get(state.id);
		if (s == null || !s.visible || Float.isNaN(s.anim.bodyYaw)) {
			return false;
		}
		// a hit that flinches doesn't flash them red too (HitReactions)
		int overlay = dev.countercraft.client.HitReactions.flinching(state.id) ? net.minecraft.client.renderer.texture.OverlayTexture.NO_OVERLAY
				: net.minecraft.client.renderer.entity.LivingEntityRenderer.getOverlayCoords(state, 0f);
		ps.pushPose();
		if (state.isFallFlying && !state.isAutoSpinAttack) {
			// gliding: lying flat along the flight, head first, as Minecraft tips the player (the turn about the feet); the
			// head and arms keep animating (see input: they look ahead)
			float g = state.fallFlyingScale();
			ps.rotate(com.mojang.math.Axis.YP.rotationDegrees(-s.anim.bodyYaw)); // the agent's frame: facing +Z
			ps.rotate(com.mojang.math.Axis.XP.rotationDegrees(g * (90f + state.xRot)));
			if (state.shouldApplyFlyingYRot) {
				ps.rotate(com.mojang.math.Axis.YP.rotation(state.flyingYRot));
			}
			ps.rotate(com.mojang.math.Axis.YP.rotationDegrees(s.anim.bodyYaw)); // the renderer turns by the body yaw itself
		} else if (state.swimAmount > 0f) {
			// swimming (sprint-swimming, crawling): lying flat like gliding, as Minecraft tips a swimming player (along the
			// aim in water, level out of it), shifted into the swimming hitbox as Minecraft does
			ps.rotate(com.mojang.math.Axis.YP.rotationDegrees(-s.anim.bodyYaw));
			ps.rotate(com.mojang.math.Axis.XP.rotationDegrees(state.swimAmount * (state.isInWater ? 90f + state.xRot : 90f)));
			if (state.isVisuallySwimming) {
				ps.translate(0f, -1f, -0.3f);
			}
			ps.rotate(com.mojang.math.Axis.YP.rotationDegrees(s.anim.bodyYaw));
		} else if (s.sit > 0f) {
			ps.translate(0f, -sitDrop(s), 0f);
		}
		s.renderer.lastMuzzle = null;
		s.renderer.finish = s.skin;
		s.renderer.glove = s.glove;
		s.renderer.outline = state.outlineColor; // Minecraft's glow, in the agent's shape
		try {
			s.renderer.submit(data, data.model(s.agent), s.anim, s.gun, ps, collector, state.lightCoords, overlay, false);
		} finally {
			s.renderer.outline = 0;
		}
		// not in a shader pack's shadow pass: that pose is the sun's, not the camera's
		if (s.renderer.lastMuzzle != null && !dev.countercraft.client.shaders.CcShaders.shadowPass()) {
			org.joml.Vector3f m = s.renderer.lastMuzzle;
			s.muzzle = Minecraft.getInstance().gameRenderer.mainCamera().position().add(m.x(), m.y(), m.z());
			s.muzzleAt = System.nanoTime();
		}
		if (s.gun == null && !state.rightHandItemState.isEmpty()) {
			// Minecraft items are held like the team's default knife (blocks: upright in the hand)
			String knife = s.heldBlock ? null : dev.countercraft.team.Teams.CT.equals(s.team) ? "knife_ct" : "knife_t";
			s.renderer.submitItem(data, s.anim, state.rightHandItemState, state.rightHandItemStack, state, ps, collector, state.lightCoords, overlay,
					state.outlineColor, knife);
		}
		if (s.offhand && !state.leftHandItemState.isEmpty()) {
			s.renderer.submitOffhand(data, s.anim, state.leftHandItemState, s.shieldBlock, ps, collector, state.lightCoords, overlay, state.outlineColor);
		}
		if (renderer != null && !state.headEquipment.isEmpty()) {
			if (s.helmetState == null) {
				s.helmetState = helmetState(renderer);
			}
			helmet(state.headEquipment, s.helmetState, s.anim, ps, collector, state.lightCoords, state.outlineColor, renderer);
		}
		wings(state, ps, collector, s, renderer);
		ps.popPose();
		return true;
	}

	/**
	 * An elytra in the chest slot, worn on the agent's upper back: Minecraft's own wings layer (its model, texture, cape
	 * and the flapping from the render state), drawn in the vanilla body's space (Y down, facing -Z) at the agent's
	 * chest bone, behind it by about the vest's depth (an approximation).
	 */
	@SuppressWarnings({"unchecked", "rawtypes"})
	private static void wings(net.minecraft.client.renderer.entity.state.AvatarRenderState state, PoseStack ps,
			net.minecraft.client.renderer.SubmitNodeCollector collector, State s, net.minecraft.client.renderer.entity.LivingEntityRenderer<?, ?, ?> renderer) {
		if (renderer == null || state.chestEquipment.isEmpty() || !state.chestEquipment.has(net.minecraft.core.component.DataComponents.GLIDER)) {
			return;
		}
		int chest = data.skeleton().index("spine_3");
		if (chest < 0) {
			return;
		}
		for (var layer : ((dev.countercraft.client.mixin.LivingEntityRendererInvoker) renderer).countercraft$layers()) {
			if (layer instanceof net.minecraft.client.renderer.entity.layers.WingsLayer wl) {
				float[] m = s.anim.model;
				ps.pushPose();
				ps.rotate(com.mojang.math.Axis.YP.rotationDegrees(-s.anim.bodyYaw));
				ps.translate(m[chest * 12 + 3], m[chest * 12 + 7] + WINGS_LIFT, m[chest * 12 + 11] - WINGS_BACK);
				ps.rotate(com.mojang.math.Axis.XP.rotationDegrees(180f));
				wl.submit(ps, collector, state.lightCoords, state, state.yRot, state.xRot);
				ps.popPose();
				return;
			}
		}
	}

	/** A render state for {@link #helmet} (one per agent: the armor layer reads it when the frame draws). */
	@SuppressWarnings({"unchecked", "rawtypes"})
	static net.minecraft.client.renderer.entity.state.HumanoidRenderState helmetState(net.minecraft.client.renderer.entity.LivingEntityRenderer<?, ?, ?> renderer) {
		var st = ((net.minecraft.client.renderer.entity.LivingEntityRenderer) renderer).createRenderState();
		return st instanceof net.minecraft.client.renderer.entity.state.HumanoidRenderState h ? h : null;
	}

	/**
	 * A Minecraft helmet (anything worn on the head with an equipment model: helmets, a turtle shell) on the agent's head:
	 * Minecraft's own armor layer drawing only the head piece, its head unturned, at the agent's head bone turned with
	 * its aim, scaled to the agent's real-world head (size and offset set by eye). A carved pumpkin or a mob head has no
	 * equipment model and isn't drawn. Also the menus' paperdolls (AgentPip).
	 */
	@SuppressWarnings({"unchecked", "rawtypes"})
	public static void helmet(net.minecraft.world.item.ItemStack head, net.minecraft.client.renderer.entity.state.HumanoidRenderState hs, AgentAnimator anim,
			PoseStack ps, net.minecraft.client.renderer.SubmitNodeCollector collector, int light, int outline,
			net.minecraft.client.renderer.entity.LivingEntityRenderer<?, ?, ?> renderer) {
		int bone = data == null ? -1 : data.skeleton().index("head_0");
		if (hs == null || bone < 0 || !net.minecraft.client.renderer.entity.layers.HumanoidArmorLayer.shouldRender(head, net.minecraft.world.entity.EquipmentSlot.HEAD)) {
			return;
		}
		float[] m = anim.model;
		ps.pushPose();
		ps.rotate(com.mojang.math.Axis.YP.rotationDegrees(-anim.bodyYaw));
		ps.translate(m[bone * 12 + 3], m[bone * 12 + 7], m[bone * 12 + 11]);
		ps.rotate(com.mojang.math.Axis.YP.rotationDegrees(anim.aimYaw()));
		ps.rotate(com.mojang.math.Axis.XP.rotationDegrees(-anim.aimPitch()));
		ps.translate(0f, HELMET_UP, HELMET_FORWARD);
		helmetAt(head, hs, ps, collector, light, outline, renderer, HELMET_SCALE);
		ps.popPose();
	}

	/**
	 * Minecraft's armor layer drawing only a helmet, {@code ps} at the neck of a head facing +Z with +Y up, {@code scale}
	 * x Minecraft's size (its pivot at the neck, as Minecraft's head's).
	 */
	@SuppressWarnings({"unchecked", "rawtypes"})
	static void helmetAt(net.minecraft.world.item.ItemStack head, net.minecraft.client.renderer.entity.state.HumanoidRenderState hs, PoseStack ps,
			net.minecraft.client.renderer.SubmitNodeCollector collector, int light, int outline,
			net.minecraft.client.renderer.entity.LivingEntityRenderer<?, ?, ?> renderer, float scale) {
		if (hs == null || !net.minecraft.client.renderer.entity.layers.HumanoidArmorLayer.shouldRender(head, net.minecraft.world.entity.EquipmentSlot.HEAD)) {
			return;
		}
		for (var layer : ((dev.countercraft.client.mixin.LivingEntityRendererInvoker) renderer).countercraft$layers()) {
			if (layer instanceof net.minecraft.client.renderer.entity.layers.HumanoidArmorLayer armor) {
				hs.headEquipment = head;
				hs.chestEquipment = net.minecraft.world.item.ItemStack.EMPTY;
				hs.legsEquipment = net.minecraft.world.item.ItemStack.EMPTY;
				hs.feetEquipment = net.minecraft.world.item.ItemStack.EMPTY;
				hs.isBaby = false;
				hs.yRot = 0f;
				hs.xRot = 0f;
				hs.lightCoords = light;
				hs.outlineColor = outline;
				ps.pushPose();
				ps.scale(scale, scale, scale);
				ps.rotate(com.mojang.math.Axis.XP.rotationDegrees(180f));
				armor.submit(ps, collector, light, hs, 0f, 0f);
				ps.popPose();
				return;
			}
		}
	}

	/**
	 * The helmet on an agent: its size (x Minecraft's: about 0.26 blocks across, round the agent's head and hair, not the
	 * head's own size, which clipped it) and how far its base sits above / ahead of the head bone (blocks). By eye.
	 */
	private static final float HELMET_SCALE = 0.42f;
	private static final float HELMET_UP = -0.012f;
	private static final float HELMET_FORWARD = 0.03f;

	/** Where the elytra hangs from on an agent: above the chest bone (blocks), behind it (the vest's depth). */
	private static final float WINGS_LIFT = 0.1f;
	private static final float WINGS_BACK = 0.12f;

	/** A player's equipped gloves: yours from the loadout, others' from their synced cosmetics; null for none. */
	public static dev.countercraft.client.skins.Skins.Glove gloveFor(net.minecraft.world.entity.player.Player p) {
		var side = p == Minecraft.getInstance().player ? dev.countercraft.client.loadout.LoadoutConfig.side(dev.countercraft.team.Teams.of(p))
				: dev.countercraft.team.Cosmetics.of(p);
		return side.gloves().isEmpty() ? null : dev.countercraft.client.skins.Skins.glove(side.gloves(), side.gloveSkin());
	}

	/** Your gloves for a team (the loadout's), for the menus' previews; null for none. */
	public static dev.countercraft.client.skins.Skins.Glove gloveFor(String team) {
		var side = dev.countercraft.client.loadout.LoadoutConfig.side(team);
		return side.gloves().isEmpty() ? null : dev.countercraft.client.skins.Skins.glove(side.gloves(), side.gloveSkin());
	}

	/** Your agent model for a team: the loadout's agent if the pack has its model, else the team's default agent. */
	public static String agentFor(String team) {
		String chosen = dev.countercraft.client.loadout.LoadoutConfig.side(team).agent();
		if (!chosen.isEmpty() && data != null && data.model(chosen) != null) {
			return chosen;
		}
		String a = dev.countercraft.team.Teams.CT.equals(team) ? AGENT_CT : AGENT;
		return data != null && data.model(a) == null ? AGENT : a;
	}

	/** A player's agent model: yours from the loadout, others' from their synced cosmetics; the team default otherwise. */
	public static String agentFor(net.minecraft.world.entity.player.Player p) {
		String team = dev.countercraft.team.Teams.of(p);
		if (p == Minecraft.getInstance().player) {
			return agentFor(team);
		}
		String chosen = dev.countercraft.team.Cosmetics.of(p).agent();
		if (!chosen.isEmpty() && !chosen.startsWith("?") && data != null && data.model(chosen) != null) {
			return chosen;
		}
		if (!chosen.isEmpty() && data != null) {
			// a bot's: "?seed" (or a name this pack hasn't got): one of the team's agents, the same on every client
			var agents = dev.countercraft.client.skins.Agents.forTeam(team).stream().map(dev.countercraft.client.skins.Agents.Agent::model)
					.filter(m -> data.model(m) != null).toList();
			if (!agents.isEmpty()) {
				return agents.get(Math.floorMod(chosen.hashCode(), agents.size()));
			}
		}
		String a = dev.countercraft.team.Teams.CT.equals(team) ? AGENT_CT : AGENT;
		return data != null && data.model(a) == null ? AGENT : a;
	}

	public static AgentData data() {
		return data;
	}

	static AgentRenderer renderer(int id) {
		return state(id).renderer;
	}

	/**
	 * First person: CS2 shows your own legs when you look down. Your agent below the waist (the viewmodel stands in for
	 * the rest), from the same third-person pose that casts your shadow, its feet where they are and its legs leaning
	 * back (on the GPU) just enough that the top where it's cut off never comes into view (legsWarp). CS2's own trick, a
	 * near plane for its legs layer, cut the body open and showed its inside when looking down.
	 */
	public static void submitLegs(LevelRenderContext ctx) {
		Minecraft mc = Minecraft.getInstance();
		LocalPlayer p = mc.player;
		if (data == null || p == null || !mc.options.getCameraType().isFirstPerson() || p.isSpectator() || p.isSleeping() || p.isDeadOrDying()
				|| !dev.countercraft.client.options.CcOptions.firstPersonLegs() || dev.countercraft.client.shaders.CcShaders.shadowPass()
				|| mc.gameRenderer.mainCamera().isDetached()) {
			return; // (a shader pack's shadow pass draws your whole agent for the shadow instead; a camera away from you, e.g.
			// the team intro's, sees your whole agent already)
		}
		float partial = mc.getDeltaTracker().getGameTimeDeltaPartialTick(false);
		AgentAnimator a = animate(p, partial);
		AgentModel model = data.model(agentFor(dev.countercraft.team.Teams.of(p)));
		if (a == null || model == null) {
			return;
		}
		Camera cam = mc.gameRenderer.mainCamera();
		Vec3 pos = p.getPosition(partial).subtract(cam.position());
		State st = state(p.getId());
		// lying along a glide or a swim, as third person draws it (see submit): no lean, the legs are behind you
		float swim = p.getSwimAmount(partial);
		boolean lying = p.isFallFlying() || swim > 0f;
		if (st.sit > 0f) {
			pos = pos.add(0, -sitDrop(st), 0);
		}
		// never let the body reach the camera (crouch-jumps tuck the legs up): keep the pelvis well below the eye
		int pelvis = data.skeleton().index("pelvis");
		if (pelvis >= 0 && !lying) {
			double drop = pos.y + a.model[pelvis * 12 + 7] + LEGS_EYE_CLEARANCE;
			if (drop > 0) {
				pos = pos.add(0, -drop, 0);
			}
		}
		AgentRenderer r = renderer(p.getId());
		float[] warp = lying ? null : legsWarp(r.legsTop(data, model), a, pos, cam);
		boolean gpu = dev.countercraft.client.gpu.GpuAgents.active();
		if (warp != null && !gpu) {
			pos = pos.add(warp[0], 0, warp[1]); // the CPU path can't lean them: the legs just stand that far back
		}
		PoseStack ps = ctx.poseStack();
		ps.pushPose();
		ps.translate(pos.x, pos.y, pos.z);
		if (p.isFallFlying()) {
			ps.rotate(com.mojang.math.Axis.YP.rotationDegrees(-a.bodyYaw));
			ps.rotate(com.mojang.math.Axis.XP.rotationDegrees(90f + p.getViewXRot(partial)));
			ps.rotate(com.mojang.math.Axis.YP.rotationDegrees(a.bodyYaw));
		} else if (swim > 0f) {
			ps.rotate(com.mojang.math.Axis.YP.rotationDegrees(-a.bodyYaw));
			ps.rotate(com.mojang.math.Axis.XP.rotationDegrees(swim * (p.isInWater() ? 90f + p.getViewXRot(partial) : 90f)));
			if (p.isVisuallySwimming()) {
				ps.translate(0f, -1f, -0.3f);
			}
			ps.rotate(com.mojang.math.Axis.YP.rotationDegrees(a.bodyYaw));
		}
		int light = net.minecraft.util.LightCoordsUtil.getLightCoords(p.level(), BlockPos.containing(p.getEyePosition(partial)));
		dev.countercraft.client.gpu.GpuAgents.legsWarp = gpu ? warp : null;
		try {
			r.submit(data, model, a, null, ps, ctx.submitNodeCollector(), light, OverlayTexture.NO_OVERLAY, true);
		} finally {
			dev.countercraft.client.gpu.GpuAgents.legsWarp = null;
		}
		ps.popPose();
	}

	/**
	 * Your first-person legs (drawn at {@code pos}, camera-relative), leaning back: the feet stay where they are (over
	 * their shadow) and the legs lean back up to their cut-off top ({@code top}: AgentRenderer.legsTop), along the view's
	 * heading, by the least that keeps that top below the bottom of the view even looking straight down. The same lean
	 * at every pitch (a lean worked out per pitch stretched the legs as you looked down; the user asked for one steady
	 * stretch), eased to stance changes and the walk's bob. {the lean at the top x, z (camera-relative, blocks), the
	 * feet's height, the top's height (camera-relative)}; null without a pelvis.
	 */
	private static float[] legsWarp(float[] top, AgentAnimator a, Vec3 pos, Camera cam) {
		AgentSkeleton skel = data.skeleton();
		int pelvis = skel.index("pelvis");
		if (top == null || pelvis < 0) {
			return null;
		}
		double yaw = Math.toRadians(cam.yRot());
		double fx = -Math.sin(yaw), fz = Math.cos(yaw); // the view's heading on the ground
		Vec3 hip = bone(a, pos, pelvis);
		// how far the top reaches ahead along the view's heading: its reach that way round the body (model space; the
		// two directions either side of the heading, the further)
		double by = Math.toRadians(a.bodyYaw);
		double mx = fx * Math.cos(by) + fz * Math.sin(by), mz = -fx * Math.sin(by) + fz * Math.cos(by);
		double turn = (Math.atan2(mx, mz) / (2 * Math.PI) + 1) * AgentRenderer.LEGS_DIRECTIONS;
		int d0 = (int) Math.floor(turn) % AgentRenderer.LEGS_DIRECTIONS;
		double reach = Math.max(top[1 + d0], top[1 + (d0 + 1) % AgentRenderer.LEGS_DIRECTIONS]);
		double ahead = hip.x * fx + hip.z * fz + reach; // the top's front, ahead of the eye
		double cut = hip.y + top[0]; // and its height (camera-relative: below the eye)
		double below = -cut;
		// straight down, the view's bottom edge is this far past the vertical, back under you
		double past = Math.toRadians(cam.getFov() / 2 + LEGS_EDGE_MARGIN);
		double need = below <= 0.05 ? LEGS_MAX_BACK : Math.min(LEGS_MAX_BACK, Math.max(0, ahead + below * Math.tan(past)));
		long now = System.nanoTime();
		double dt = legsAt == 0 ? 1 : (now - legsAt) / 1e9;
		legsAt = now;
		legsBack = legsBack < 0 ? need : legsBack + (need - legsBack) * Math.min(1, dt * LEGS_EASE);
		return new float[] {(float) (-fx * legsBack), (float) (-fz * legsBack), (float) pos.y, (float) cut};
	}

	/** The legs' lean back (blocks, eased: see legsWarp) and when it was last worked out. */
	private static double legsBack = -1;
	private static long legsAt;
	/** How quickly the lean follows a stance change (per second). */
	private static final double LEGS_EASE = 6;

	/** Bone {@code b} of the agent drawn at {@code pos} (camera-relative), turned to its body yaw. */
	private static Vec3 bone(AgentAnimator a, Vec3 pos, int b) {
		double r = Math.toRadians(-a.bodyYaw); // as AgentRenderer turns it (about +Y)
		double x = a.model[b * 12 + 3], y = a.model[b * 12 + 7], z = a.model[b * 12 + 11];
		return pos.add(x * Math.cos(r) + z * Math.sin(r), y, -x * Math.sin(r) + z * Math.cos(r));
	}

}
