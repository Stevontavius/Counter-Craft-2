package dev.countercraft.gun;

import dev.countercraft.CounterCraft;
import dev.countercraft.team.CsInventory;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.Item;

/**
 * CS2's C4: crafted in survival and hardcore (copper, redstone, slime, TNT, iron and a clock), from the creative tab, or
 * {@code /cc give c4}. It lives in the C4 slot of the CS hotbar (key 5). Holding attack (mouse 1) with it out,
 * starting on the ground ({@link #mayPlantHere}), plants it in {@link #PLANT_TICKS} ({@link PlantedC4}): CS2's plant clip
 * plays and the player can't move; letting go or switching away stops (being knocked about doesn't). The client asks ({@code C4ActionPayload}), the server times it.
 */
public class C4Item extends Item implements CsWeapon {
	/** How long planting takes: not measured in CS2 (its plant clip is 4 s; the bomb is down before it ends). */
	public static final int PLANT_TICKS = 60;
	/** CS2 weapon_c4 m_flDeployDuration (weapons.vdata). */
	private static final float DEPLOY_SECONDS = 1.233333f;
	/** CS2's notice (SFUI_Notice_C4_Plant_Must_Be_On_Ground). */
	private static final String ON_GROUND = "You must be standing on the ground to plant the C4";
	/** Planting holds the planter still (CS2 roots you while you plant). */
	private static final AttributeModifier ROOTED = new AttributeModifier(CounterCraft.id("planting_c4"), -1.0,
			AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL);
	/** Players planting: when they started (game time). */
	private static final Map<UUID, Long> PLANTING = new ConcurrentHashMap<>();
	/** A plant let go of (or switched away from) before the bomb is down: no new one for this long (no spamming it). */
	public static final int CANCEL_COOLDOWN_TICKS = 40;
	/** Players who cancelled a plant: the game time they may plant again (a little sooner than the client's own wait). */
	private static final Map<UUID, Long> COOLDOWN = new ConcurrentHashMap<>();

	public C4Item(Properties properties) {
		super(properties);
	}

	@Override
	public String weaponId() {
		return "c4";
	}

	@Override
	public float deploySeconds() {
		return DEPLOY_SECONDS;
	}

	/** Holding the C4 out of its CS slot. */
	private static boolean holding(ServerPlayer p) {
		return p.isAlive() && !p.isSpectator() && CsInventory.active(p) && CsInventory.heldSlot(p) == CsInventory.C4
				&& CsInventory.of(p).get(CsInventory.C4).getItem() instanceof C4Item;
	}

	/**
	 * Where a plant can start: on the ground, in water (a bomb planted there shorts out), or with ground just under
	 * the feet (walking over a slab, a little knockback). Once it's started only letting go stops it: knocked about by
	 * mobs, the planter keeps planting, and the bomb goes down on the ground under them.
	 */
	public static boolean mayPlantHere(net.minecraft.world.entity.Entity p) {
		if (p.onGround() || p.isInWater()) {
			return true;
		}
		var hit = p.level().clip(new net.minecraft.world.level.ClipContext(p.position(), p.position().add(0, -1.5, 0),
				net.minecraft.world.level.ClipContext.Block.COLLIDER, net.minecraft.world.level.ClipContext.Fluid.NONE, p));
		return hit.getType() != net.minecraft.world.phys.HitResult.Type.MISS;
	}

	/** Attack pressed with the C4 out: start planting (on the ground, or in water). */
	public static void startPlanting(ServerPlayer p) {
		if (!holding(p) || PLANTING.containsKey(p.getUUID()) || p.level().getGameTime() < COOLDOWN.getOrDefault(p.getUUID(), 0L)) {
			return;
		}
		COOLDOWN.remove(p.getUUID());
		if (!mayPlantHere(p)) {
			p.sendSystemMessage(Component.literal(ON_GROUND), true);
			return;
		}
		if (dev.countercraft.retakes.Match.mayNotPlantHere(p)) {
			return; // Minecraft Retakes: at the bomb site only (it says so)
		}
		PLANTING.put(p.getUUID(), p.level().getGameTime());
		p.getAttribute(Attributes.MOVEMENT_SPEED).addOrUpdateTransientModifier(ROOTED);
		dev.countercraft.Radio.planting(p); // a T says so; everyone sees it in chat
		// third person: CS2's agent graph's own plant action (its plant clip is 4 s)
		dev.countercraft.AgentAnims.broadcast(p, "action_c4_plant", "", 4f);
	}

	/** Attack let go (or anything else that stops it before the bomb is down): the cooldown starts. */
	public static void stopPlanting(ServerPlayer p) {
		if (release(p)) {
			COOLDOWN.put(p.getUUID(), p.level().getGameTime() + CANCEL_COOLDOWN_TICKS - 2);
		}
	}

	/** Planting over (cancelled or done): true if they were planting. */
	private static boolean release(ServerPlayer p) {
		if (PLANTING.remove(p.getUUID()) == null) {
			return false;
		}
		p.getAttribute(Attributes.MOVEMENT_SPEED).removeModifier(ROOTED.id());
		dev.countercraft.AgentAnims.broadcast(p, "action_reset", "", 0f);
		return true;
	}

	/** Every server tick: planting goes on while they hold it on the ground; done, the bomb is down. */
	public static void tick(MinecraftServer server) {
		for (var e : PLANTING.entrySet()) {
			ServerPlayer p = server.getPlayerList().getPlayer(e.getKey());
			if (p == null) {
				PLANTING.remove(e.getKey());
				continue;
			}
			if (!holding(p)) {
				stopPlanting(p);
				continue;
			}
			if (p.level().getGameTime() - e.getValue() >= PLANT_TICKS) {
				release(p);
				CsInventory.of(p).items.set(CsInventory.C4, net.minecraft.world.item.ItemStack.EMPTY);
				CsInventory.markDirty(p);
				PlantedC4.plant((ServerLevel) p.level(), p);
				CsInventory.selectBest(p);
			}
		}
	}
}
