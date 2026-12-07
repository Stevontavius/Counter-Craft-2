package dev.countercraft.client.hud;

import dev.countercraft.client.agent.AgentClient;
import dev.countercraft.client.agent.AgentPip;
import dev.countercraft.client.loadout.CsUi;
import dev.countercraft.client.loadout.LoadoutConfig;
import dev.countercraft.client.options.CcOptions;
import dev.countercraft.gun.CsWeapon;
import dev.countercraft.team.Loadouts;
import dev.countercraft.team.Teams;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * A static 3D paperdoll above the health / armor / hunger readout (bottom left), in survival and adventure:
 * Counter-Craft 2 Options > HUD &amp; Gameplay > Paperdoll. "Minecraft Skin" draws your Minecraft player model (your
 * skin and armor, the Minecraft items in your hands; not CS2's weapons, the agent's) the way the inventory screen does;
 * "Minecraft Skin, Agent Pose" draws your skin as a Minecraft figure that bends at the elbows, knees and waist, standing
 * exactly as your agent does and holding what it holds ({@link dev.countercraft.client.agent.AgentPip}); "Equipped
 * Agent" draws your CS2 agent holding the weapon in your hand with its
 * finish, a Minecraft item in CS2's knife pose, or (empty-handed) your loadout's first rifle, and what's in your off
 * hand (with a Minecraft item in the main one: a weapon takes both). A fixed three-quarter view turned toward the screen's middle; it doesn't follow the mouse or animate. Drawn
 * under the chat, and not while you're typing in it.
 */
public final class PaperdollHud {
	/** Panorama px at 1080p: the doll's box and its gap above the vitals. */
	private static final float WIDTH = 150f;
	private static final float HEIGHT = 270f;
	private static final float LEFT = 12f;
	private static final float BOTTOM = 72f;
	/** The doll turned this many degrees from facing the camera. */
	private static final float TURN = 25f;
	/** Camera for the agent: 120 units in front at mid-body height, 40 degree vertical FOV; the agent turned {@link #TURN}. */
	private static final AgentPip.Scene SCENE = new AgentPip.Scene(-120f, 0f, 37f, 0f, 40f, 0f, 0f, 0f, -180f + TURN);

	private PaperdollHud() {
	}

	public static void draw(GuiGraphicsExtractor g) {
		Minecraft mc = Minecraft.getInstance();
		LocalPlayer p = mc.player;
		CcOptions.Paperdoll mode = CcOptions.paperdoll();
		if (mode == CcOptions.Paperdoll.DISABLED || p == null || mc.gameMode == null || !mc.gameMode.canHurtPlayer() || p.isSpectator()
				|| mc.gui.screen() instanceof net.minecraft.client.gui.screens.ChatScreen) {
			return;
		}
		int h = g.guiHeight();
		float k = CsUi.k(h);
		int x0 = Math.round(LEFT * k);
		int y1 = Math.round(h - BOTTOM * k);
		int x1 = x0 + Math.round(WIDTH * k);
		int y0 = y1 - Math.round(HEIGHT * k);
		HudSpace.mark(HudSpace.Panel.PAPERDOLL, y0, y1);
		if (mode != CcOptions.Paperdoll.MINECRAFT && AgentClient.data() != null) {
			agent(g, p, SCENE, x0, y0, x1, y1, mode == CcOptions.Paperdoll.MINECRAFT_AGENT ? p.getSkin() : null);
		} else {
			minecraft(g, mc, p, x0, y0, x1, y1);
		}
	}

	/**
	 * The inventory screen's player preview (InventoryScreenMixin; the creative inventory's too): your agent as here, turned
	 * toward the mouse as Minecraft turns your player there ({@code mouseX}), instead of Minecraft drawing your player with
	 * the agent in its world pose (whatever it was doing, facing wherever it faced). False: Minecraft's own (no CS2 assets,
	 * or invisible).
	 */
	public static boolean inventory(GuiGraphicsExtractor g, LocalPlayer p, int x0, int y0, int x1, int y1, float mouseX) {
		if (AgentClient.data() == null || p.isInvisible()) {
			return false;
		}
		// Minecraft: the body turns by atan(offset / 40) x 20 degrees toward the mouse
		float turn = (float) Math.atan(((x0 + x1) / 2f - mouseX) / 40f) * 20f;
		agent(g, p, new AgentPip.Scene(-120f, 0f, 37f, 0f, 40f, 0f, 0f, 0f, -180f - turn), x0, y0, x1, y1, null);
		return true;
	}

	/** The agent preview ({@code minecraftSkin}: your Minecraft skin in the agent's pose instead; null: the agent). */
	private static void agent(GuiGraphicsExtractor g, LocalPlayer p, AgentPip.Scene scene, int x0, int y0, int x1, int y1,
			net.minecraft.world.entity.player.PlayerSkin minecraftSkin) {
		String team = Teams.of(p);
		net.minecraft.world.item.ItemStack held = p.getMainHandItem();
		if (!held.isEmpty() && !(held.getItem() instanceof CsWeapon)) {
			// a Minecraft item: held as agents hold them in the world (like the team's default knife; blocks upright), in
			// CS2's knife pose
			String knife = Teams.CT.equals(team) ? "knife_ct" : "knife_t";
			var item = new net.minecraft.client.renderer.item.ItemStackRenderState();
			Minecraft.getInstance().getItemModelResolver().updateForLiving(item, held, net.minecraft.world.item.ItemDisplayContext.THIRD_PERSON_RIGHT_HAND, p);
			AgentPip.draw(g, AgentClient.agentFor(p), null, null, AgentPip.clipFor(team, knife), 30f, scene, x0, y0, x1, y1, item, held,
					held.getItem() instanceof net.minecraft.world.item.BlockItem ? null : knife, AgentClient.gloveFor(team),
					p.getItemBySlot(net.minecraft.world.entity.EquipmentSlot.HEAD), offhand(p), minecraftSkin);
			return;
		}
		String gun = gun(p, team);
		var finish = p.getMainHandItem().getItem() instanceof CsWeapon w && w.weaponId().equals(gun)
				? dev.countercraft.client.skins.Skins.of(p.getMainHandItem())
				: dev.countercraft.client.skins.Skins.get(gun, LoadoutConfig.skin(team, gun));
		// the end of the buy menu clip: a still standing pose with the weapon
		AgentPip.draw(g, AgentClient.agentFor(p), gun, finish, AgentPip.clipFor(team, gun), 30f, scene, x0, y0, x1, y1, null,
				net.minecraft.world.item.ItemStack.EMPTY, null, AgentClient.gloveFor(team), p.getItemBySlot(net.minecraft.world.entity.EquipmentSlot.HEAD), null,
				minecraftSkin);
	}

	/** What's in the off hand, as Minecraft draws it there (null: nothing, or a CS2 weapon). */
	private static net.minecraft.client.renderer.item.ItemStackRenderState offhand(LocalPlayer p) {
		net.minecraft.world.item.ItemStack off = p.getOffhandItem();
		if (off.isEmpty() || off.getItem() instanceof CsWeapon) {
			return null;
		}
		var item = new net.minecraft.client.renderer.item.ItemStackRenderState();
		Minecraft.getInstance().getItemModelResolver().updateForLiving(item, off, net.minecraft.world.item.ItemDisplayContext.THIRD_PERSON_LEFT_HAND, p);
		return item;
	}

	/** The rifle the agent paperdoll shows empty-handed: the weapon in your hand, or your loadout's first rifle. */
	private static String gun(LocalPlayer p, String team) {
		net.minecraft.world.item.ItemStack held = p.getMainHandItem();
		String gun = held.getItem() instanceof CsWeapon w ? w.weaponId() : null;
		if (gun == null || AgentPip.clipFor(team, gun) == null) {
			String rifle = LoadoutConfig.get(team, "rifle0");
			gun = rifle == null ? "ak47" : Loadouts.modId(rifle);
		}
		return gun;
	}

	/** As InventoryScreen.extractEntityInInventoryFollowsMouse, with a fixed angle and the vanilla model. */
	private static void minecraft(GuiGraphicsExtractor g, Minecraft mc, LocalPlayer p, int x0, int y0, int x1, int y1) {
		var renderer = mc.getEntityRenderDispatcher().getRenderer(p);
		EntityRenderState state = renderer.createRenderState(p, 1f);
		state.shadowPieces.clear();
		state.outlineColor = 0;
		state.nameTag = null;
		// not a tracked id: the agent renderer leaves it to Minecraft's own player model
		if (state instanceof net.minecraft.client.renderer.entity.state.AvatarRenderState avatar) {
			avatar.id = Integer.MIN_VALUE;
		}
		// CS2's weapons are the agent's: only Minecraft items in its hands
		if (state instanceof net.minecraft.client.renderer.entity.state.ArmedEntityRenderState armed) {
			if (armed.rightHandItemStack.getItem() instanceof CsWeapon) {
				armed.rightHandItemState.clear();
				armed.rightArmPose = net.minecraft.client.model.HumanoidModel.ArmPose.EMPTY;
			}
			if (armed.leftHandItemStack.getItem() instanceof CsWeapon) {
				armed.leftHandItemState.clear();
				armed.leftArmPose = net.minecraft.client.model.HumanoidModel.ArmPose.EMPTY;
			}
		}
		if (state instanceof LivingEntityRenderState ls) {
			// (turned toward the screen's middle, as the agent is)
			ls.bodyRot = 180f - TURN;
			ls.yRot = 0f;
			ls.xRot = 0f;
			ls.walkAnimationSpeed = 0f;
			ls.boundingBoxWidth /= ls.scale;
			ls.boundingBoxHeight /= ls.scale;
			ls.scale = 1f;
		}
		float size = (y1 - y0) / 2.3f;
		Quaternionf rot = new Quaternionf().rotateZ((float) Math.PI);
		Quaternionf cam = new Quaternionf();
		g.entity(state, size, new Vector3f(0f, state.boundingBoxHeight / 2f + 0.0625f, 0f), rot, cam, x0, y0, x1, y1);
	}
}
