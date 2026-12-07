package dev.countercraft.retakes;

import dev.countercraft.CounterCraft;
import dev.countercraft.net.RetakesPickupPayload;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.phys.Vec3;

/**
 * Minecraft Retakes' hostage rescue (the outpost, as Counter-Terrorists), CS2's way: two hostages (villagers, standing
 * still where they're held: the watchtower's top and bottom floors). Hold use (E) on one, on the ground, to pick it up:
 * 4 s, 1 s with a defuse kit (Valve's developer wiki), CS2's progress bar and sounds; then it's on your back (one at a
 * time) and you run at most CS2's 200 units/s (sv_cs_player_speed_has_hostage; the knife's 250). Carry it into the
 * rescue zone (at the team's spawn) and the round is won (one rescue wins, CS2's way). Die with it and it's dropped
 * where you fell. Hostages can't be killed (RetakesVillagerMixin: they flinch red, nothing more) and cost CS2's $30 a hit.
 *
 * <p>Not done: CS2 adds round time when the CTs first reach a hostage (mp_hostages_rescuetime; how much isn't in the
 * game's files).</p>
 */
public final class Hostages {
	static final String TAG = "cc2_hostage";
	/** Valve's developer wiki: 4 s to pick one up, 1 s with a kit. */
	private static final int PICKUP_TICKS = 4 * 20;
	private static final int KIT_PICKUP_TICKS = 20;
	/** How far you can pick one up from (blocks; by eye). */
	public static final double REACH = 2.5;
	/** sv_cs_player_speed_has_hostage 200 against CS2's run speed 250. */
	public static final float CARRY_SPEED = 200f / 250f;
	/** The rescue zone round the team's spawn (blocks sideways; up and down). */
	private static final double RESCUE_RADIUS = 6;
	private static final double RESCUE_HEIGHT = 4;
	/** A pick-up stops this long (ticks) after use stops coming. */
	private static final int HOLD_GRACE = 4;

	private record Pick(int hostage, int ticks, int last, boolean kit) {
	}

	private final ServerLevel level;
	final List<Villager> hostages = new ArrayList<>();
	private final Map<UUID, Pick> picking = new HashMap<>();
	/** Who's carrying which (player, hostage entity id), and where each carrier last stood on the ground. */
	private final Map<UUID, Integer> carrying = new HashMap<>();
	private final Map<UUID, Vec3> lastGround = new HashMap<>();
	/** Hostages someone has reached this round (CS2 pays the first time), and whether the team has. */
	private final java.util.Set<Integer> reached = new java.util.HashSet<>();
	private boolean teamReached;
	boolean rescued;
	private ServerPlayer rescuer;

	Hostages(ServerLevel level) {
		this.level = level;
	}

	void spawn(Poi poi, net.minecraft.util.RandomSource random) {
		hostages.clear();
		picking.clear();
		carrying.clear();
		reached.clear();
		teamReached = false;
		rescued = false;
		List<BlockPos> at = new ArrayList<>(poi.hostages);
		List<BlockPos> far = poi.floors.stream().filter(f -> f.distSqr(poi.spawn.feet()) > 20 * 20).toList();
		while (at.size() < 2 && !far.isEmpty()) {
			at.add(far.get(random.nextInt(far.size())));
		}
		for (BlockPos p : at) {
			Villager v = EntityTypes.VILLAGER.create(level, EntitySpawnReason.EVENT);
			if (v == null) {
				continue;
			}
			v.snapTo(p.getX() + 0.5, p.getY(), p.getZ() + 0.5, random.nextFloat() * 360f, 0f);
			v.setNoAi(true);
			v.setPersistenceRequired();
			v.addTag(TAG);
			if (level.addFreshEntity(v)) {
				hostages.add(v);
			}
		}
	}

	private boolean carried(Villager v) {
		return carrying.containsValue(v.getId());
	}

	/** Use (E) held on {@code v} this tick (C4ActionPayload.HOSTAGE). */
	void hold(ServerPlayer p, Villager v, int now) {
		if (!hostages.contains(v) || !v.isAlive() || carried(v) || p.distanceTo(v) > REACH + 0.5) {
			return;
		}
		if (carrying.containsKey(p.getUUID())) {
			p.sendSystemMessage(Component.literal("You can only carry one hostage at a time"), true); // CS2's
			return;
		}
		if (!p.onGround()) {
			p.sendSystemMessage(Component.literal("You must be on the ground to pick up a hostage"), true); // CS2's
			return;
		}
		for (Map.Entry<UUID, Pick> e : picking.entrySet()) {
			if (!e.getKey().equals(p.getUUID()) && e.getValue().hostage() == v.getId()) {
				p.sendSystemMessage(Component.literal("Someone is already picking up that hostage"), true); // CS2's
				return;
			}
		}
		Pick was = picking.get(p.getUUID());
		if (was == null || was.hostage() != v.getId()) {
			boolean kit = dev.countercraft.Combat.hasDefuser(p);
			was = new Pick(v.getId(), 0, now, kit);
			sound(v.position(), kit ? "hostage.cutfreewithdefuser" : "hostage.cutfreewithoutdefuser");
		}
		picking.put(p.getUUID(), new Pick(was.hostage(), was.ticks(), now, was.kit()));
	}

	/** Every tick of the round: pick-ups going on, carriers (dropped if they fall), the rescue zone. */
	void tick(Match match, int now) {
		for (var it = picking.entrySet().iterator(); it.hasNext();) {
			var e = it.next();
			ServerPlayer p = level.getServer().getPlayerList().getPlayer(e.getKey());
			Pick pick = e.getValue();
			Villager v = level.getEntity(pick.hostage()) instanceof Villager h ? h : null;
			int total = pick.kit() ? KIT_PICKUP_TICKS : PICKUP_TICKS;
			if (p == null || v == null || !p.isAlive() || p.isSpectator() || now - pick.last() > HOLD_GRACE || p.distanceTo(v) > REACH + 1) {
				it.remove();
				send(p, -1f, total, pick.kit());
				continue;
			}
			int ticks = pick.ticks() + 1;
			if (ticks >= total) {
				it.remove();
				send(p, 1f, total, pick.kit());
				pickUp(match, p, v);
				continue;
			}
			e.setValue(new Pick(pick.hostage(), ticks, pick.last(), pick.kit()));
			send(p, (float) ticks / total, total, pick.kit());
		}
		for (var it = carrying.entrySet().iterator(); it.hasNext();) {
			var e = it.next();
			ServerPlayer p = level.getServer().getPlayerList().getPlayer(e.getKey());
			Villager v = level.getEntity(e.getValue()) instanceof Villager h ? h : null;
			if (v == null) {
				it.remove();
				continue;
			}
			if (p == null || !p.isAlive() || p.isSpectator() || p.level() != level || v.getVehicle() != p) {
				// dropped where they fell
				v.stopRiding();
				if (p != null) {
					tellCarrier(p);
				}
				Vec3 at = lastGround.getOrDefault(e.getKey(), v.position());
				v.snapTo(at.x, at.y, at.z, v.getYRot(), 0f);
				sound(at, "hostage.drop");
				if (p != null) {
					speed(p, false);
				}
				it.remove();
				continue;
			}
			if (p.onGround()) {
				lastGround.put(p.getUUID(), p.position());
			}
			speed(p, true);
			Vec3 zone = Vec3.atBottomCenterOf(match.poi.spawn.feet());
			if (Math.hypot(p.getX() - zone.x, p.getZ() - zone.z) <= RESCUE_RADIUS && Math.abs(p.getY() - zone.y) <= RESCUE_HEIGHT) {
				rescue(match, p, v);
				it.remove();
				break;
			}
		}
	}

	private void pickUp(Match match, ServerPlayer p, Villager v) {
		v.startRiding(p, true, true);
		tellCarrier(p);
		carrying.put(p.getUUID(), v.getId());
		lastGround.put(p.getUUID(), p.position());
		sound(v.position(), "hostage.pickup");
		p.sendSystemMessage(Component.literal("You're carrying a hostage, take them to the rescue zone"), true); // CS2's
		if (reached.add(v.getId())) {
			match.award(p, 300, "for reaching a hostage"); // cash_player_interact_with_hostage
		}
		if (!teamReached) {
			teamReached = true;
			match.teamAward(600, "team income for reaching a hostage"); // cash_team_hostage_interaction
		}
	}

	private void rescue(Match match, ServerPlayer p, Villager v) {
		v.stopRiding();
		tellCarrier(p);
		speed(p, false);
		level.sendParticles(net.minecraft.core.particles.ParticleTypes.HAPPY_VILLAGER, v.getX(), v.getY() + 1, v.getZ(), 12, 0.4, 0.6, 0.4, 0.1);
		v.discard();
		hostages.remove(v);
		match.award(p, 1000, "for extracting a hostage"); // cash_player_rescued_hostage
		match.teamAward(600, "team income for rescuing a hostage"); // cash_team_rescued_hostage
		rescued = true;
		rescuer = p;
	}

	/** Round over: whoever's carrying puts theirs down (it's cleared with the rest), back to full speed. */
	void end() {
		for (Villager v : hostages) {
			v.stopRiding();
		}
		for (UUID id : carrying.keySet()) {
			ServerPlayer p = level.getServer().getPlayerList().getPlayer(id);
			if (p != null) {
				speed(p, false);
				tellCarrier(p);
			}
		}
		carrying.clear();
		picking.clear();
	}

	/** A carrier's top speed (Minecraft movement: CS movement caps it itself, CsPlayerMovement). */
	private static final net.minecraft.resources.Identifier CARRY = CounterCraft.id("hostage_carry");

	private static void speed(ServerPlayer p, boolean carrying) {
		var a = p.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.MOVEMENT_SPEED);
		if (a == null) {
			return;
		}
		if (!carrying) {
			a.removeModifier(CARRY);
			return;
		}
		// the speed without it (it multiplies the total), against the player's base: the held weapon's and the rest
		var had = a.getModifier(CARRY);
		double rel = a.getBaseValue() > 0 ? a.getValue() / (had == null ? 1 : 1 + had.amount()) / a.getBaseValue() : 1;
		double amount = (rel > 0 ? Math.min(1, CARRY_SPEED / rel) : 1) - 1;
		if (had == null || Math.abs(had.amount() - amount) > 1e-4) {
			a.removeModifier(CARRY);
			a.addTransientModifier(new net.minecraft.world.entity.ai.attributes.AttributeModifier(CARRY, amount,
					net.minecraft.world.entity.ai.attributes.AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL));
		}
	}

	/**
	 * Minecraft only tells the players watching an entity about its passengers, never the entity itself (a player has
	 * none in vanilla): the carrier is told here, so their own client has the hostage on their back.
	 */
	private static void tellCarrier(ServerPlayer p) {
		p.connection.send(new net.minecraft.network.protocol.game.ClientboundSetPassengersPacket(p));
	}

	private void send(ServerPlayer p, float progress, int total, boolean kit) {
		if (p != null && ServerPlayNetworking.canSend(p, RetakesPickupPayload.TYPE)) {
			ServerPlayNetworking.send(p, new RetakesPickupPayload(progress, total / 20f, kit));
		}
	}

	private void sound(Vec3 at, String id) {
		level.playSound(null, at.x, at.y, at.z, SoundEvent.createVariableRangeEvent(CounterCraft.id(id)), SoundSource.NEUTRAL, 1f, 1f);
	}

	ServerPlayer rescuer() {
		return rescuer;
	}
}
