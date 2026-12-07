package dev.countercraft.retakes;

import dev.countercraft.gun.PlantedC4;
import dev.countercraft.team.Teams;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.WalkTarget;
import net.minecraft.world.entity.animal.golem.IronGolem;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.monster.Shulker;

/**
 * A Minecraft Retakes match's other side: the structure's own mobs as it was found, topped up with more of its kind to
 * {@link #count} that move about, more each round the team wins there (the outpost's raid: toughened pillagers and
 * vindicators, evokers, a ravager; the bastion's piglins and brutes; the end city's endermen; its shulkers stay where
 * they are and don't count). Frozen in freeze time (everything there with AI,
 * golems too); then each goes for the nearest player it can see or who's close (piglins and endermen too, who'd leave
 * you be in survival). Once the Terrorists' bomb is down they're CS2's CTs: the {@link #DEFUSERS} nearest go to it and
 * defuse it (10 s, no kit), whatever's shooting at them. Iron golems go for Terrorists (and never for
 * Counter-Terrorists: RetakesGolemMixin).
 */
final class Defenders {
	static final String TAG = "cc2_defender";
	/** Mobs that defuse the bomb at once. */
	private static final int DEFUSERS = 2;
	/** A mob sees players this far (blocks), and goes for one this close whether it sees them or not. */
	private static final double SIGHT = 24;
	private static final double NEAR = 8;
	/** How close to the bomb a retake's idle defenders stay (blocks; our choice: around the site). */
	private static final double GUARD = 6;
	/** How far from the team's spawn the added defenders stand (blocks; our choice: beyond a pillager's sight, 24). */
	private static final int AWAY = 32;
	/** A defuser that hasn't reached the bomb in this long (ticks) gives way to the next. */
	private static final int DEFUSE_PATIENCE = 30 * 20;

	private final ServerLevel level;
	final List<Mob> mobs = new ArrayList<>();
	/** Everything with AI the freeze holds (the defenders, golems, allays...). */
	private final List<Mob> frozen = new ArrayList<>();
	/** Defusers: when each was sent. */
	private final Map<Mob, Integer> defusers = new HashMap<>();
	/** Sent and didn't make it: not sent again this round. */
	private final List<Mob> tried = new ArrayList<>();

	Defenders(ServerLevel level) {
		this.level = level;
	}

	/**
	 * How many move about: CS2's five, two more for each player past the first, one more for each round the team has
	 * won in this dimension (it gets harder as you go), three more in a bastion (much the biggest: five were lost in
	 * it), fourteen at most. Our choice.
	 */
	static int count(Poi.Kind kind, int players, int wins) {
		int extra = kind == Poi.Kind.BASTION ? 3 : 0;
		return Math.min(14, 5 + extra + 2 * Math.max(0, players - 1) + Math.max(0, wins));
	}

	/**
	 * The outpost's defenders in turn (our choice): a raid's worth, not just pillagers. Its evokers (fangs, vexes) and its
	 * ravager are what make it hard; its pillagers and vindicators are toughened ({@link #toughen}).
	 */
	private static final List<EntityType<? extends Mob>> OUTPOST = List.of(EntityTypes.PILLAGER, EntityTypes.VINDICATOR, EntityTypes.EVOKER,
			EntityTypes.PILLAGER, EntityTypes.RAVAGER, EntityTypes.PILLAGER, EntityTypes.VINDICATOR, EntityTypes.PILLAGER, EntityTypes.PILLAGER,
			EntityTypes.VINDICATOR, EntityTypes.PILLAGER, EntityTypes.EVOKER, EntityTypes.PILLAGER, EntityTypes.VINDICATOR);
	/** Pillagers' and vindicators' extra health (x1.5: a CS2 body shot or two more; a headshot still kills). Our choice. */
	private static final double TOUGHER = 0.5;
	private static final net.minecraft.resources.Identifier TOUGH = dev.countercraft.CounterCraft.id("retakes_defender");

	private static boolean mobile(Mob m) {
		return !(m instanceof Shulker);
	}

	/** This round's: the structure's {@code fixtures} (frozen) and as many more as it takes, at random places in it. */
	void spawn(Poi poi, List<Entity> fixtures, int players, int wins, RandomSource random) {
		mobs.clear();
		frozen.clear();
		defusers.clear();
		tried.clear();
		int want = count(poi.kind, players, wins);
		int moving = 0;
		for (Entity e : fixtures) {
			if (!(e instanceof Mob m)) {
				continue;
			}
			if (m instanceof Enemy) {
				if (mobile(m) && moving >= want) {
					m.discard(); // (the structure had more than we play against)
					continue;
				}
				moving += mobile(m) ? 1 : 0;
				enlist(m);
			}
			m.setNoAi(true);
			frozen.add(m);
		}
		List<BlockPos> spots = spots(poi, random, want - moving);
		for (int i = 0; moving < want && i < spots.size(); i++, moving++) {
			EntityType<? extends Mob> type = type(poi.kind, moving);
			BlockPos at = spots.get(i);
			if (!fits(type, at)) {
				// a big one (the ravager): somewhere in the structure with room for it, away from the spawn, else a vindicator
				EntityType<? extends Mob> big = type;
				BlockPos room = null;
				for (int tries = 0; tries < 60 && room == null && !poi.floors.isEmpty(); tries++) {
					BlockPos f = poi.floors.get(random.nextInt(poi.floors.size()));
					if (f.distSqr(poi.spawn.feet()) >= 16 * 16 && fits(big, f)) {
						room = f;
					}
				}
				if (room != null) {
					at = room;
				} else if (poi.kind == Poi.Kind.OUTPOST) {
					type = EntityTypes.VINDICATOR;
				}
			}
			// (as an event, not a structure: Minecraft only arms a piglin it spawns itself, outside a structure's generation)
			Mob m = type.spawn(level, at, EntitySpawnReason.EVENT);
			if (m != null) {
				if (m instanceof net.minecraft.world.entity.monster.piglin.Piglin piglin && piglin.isBaby()) {
					// (an event's piglin can come out a baby, unarmed: grown up, with what Minecraft gives an adult)
					piglin.setBaby(false);
					piglin.setItemSlot(net.minecraft.world.entity.EquipmentSlot.MAINHAND, new net.minecraft.world.item.ItemStack(
							random.nextBoolean() ? net.minecraft.world.item.Items.CROSSBOW : net.minecraft.world.item.Items.GOLDEN_SWORD));
				}
				toughen(m);
				enlist(m);
				m.setNoAi(true);
				frozen.add(m);
			}
		}
	}

	/** A {@code type} standing at {@code at} hits nothing. */
	private boolean fits(EntityType<? extends Mob> type, BlockPos at) {
		return level.noCollision(type.getSpawnAABB(at.getX() + 0.5, at.getY(), at.getZ() + 0.5));
	}

	private void enlist(Mob m) {
		m.addTag(TAG);
		m.setPersistenceRequired();
		mobs.add(m);
	}

	/**
	 * Pillagers and vindicators made harder (our choice): half as much health again, and better weapons that they keep
	 * (never dropped): a pillager's crossbow with Quick Charge II and Multishot, a vindicator's axe with Sharpness II.
	 */
	private void toughen(Mob m) {
		boolean pillager = m instanceof net.minecraft.world.entity.monster.illager.Pillager;
		boolean vindicator = m instanceof net.minecraft.world.entity.monster.illager.Vindicator;
		if (!pillager && !vindicator) {
			return;
		}
		var health = m.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.MAX_HEALTH);
		if (health != null) {
			health.addOrUpdateTransientModifier(new net.minecraft.world.entity.ai.attributes.AttributeModifier(TOUGH, TOUGHER,
					net.minecraft.world.entity.ai.attributes.AttributeModifier.Operation.ADD_MULTIPLIED_BASE));
			m.setHealth(m.getMaxHealth());
		}
		var enchantments = level.registryAccess().lookupOrThrow(net.minecraft.core.registries.Registries.ENCHANTMENT);
		var weapon = m.getMainHandItem();
		if (pillager) {
			weapon.enchant(enchantments.getOrThrow(net.minecraft.world.item.enchantment.Enchantments.QUICK_CHARGE), 2);
			weapon.enchant(enchantments.getOrThrow(net.minecraft.world.item.enchantment.Enchantments.MULTISHOT), 1);
		} else {
			weapon.enchant(enchantments.getOrThrow(net.minecraft.world.item.enchantment.Enchantments.SHARPNESS), 2);
		}
		m.setDropChance(net.minecraft.world.entity.EquipmentSlot.MAINHAND, 0f);
	}

	/** The structure's kind of defender, the {@code i}th. */
	private static EntityType<? extends Mob> type(Poi.Kind kind, int i) {
		return switch (kind) {
			case OUTPOST -> OUTPOST.get(i % OUTPOST.size());
			case BASTION -> i % 3 == 0 ? EntityTypes.PIGLIN_BRUTE : EntityTypes.PIGLIN;
			case END_CITY -> EntityTypes.ENDERMAN;
		};
	}

	/**
	 * Places for {@code n} more: well away from the team's spawn (out of a crossbow's reach of it, {@link #AWAY}, or 0.6
	 * of the way to the site if that's nearer; nearer still only if the structure has nowhere that far), most of them
	 * near the bomb site, a few blocks apart.
	 */
	private static List<BlockPos> spots(Poi poi, RandomSource random, int n) {
		List<BlockPos> far = new ArrayList<>();
		BlockPos spawn = poi.spawn.feet();
		// (a site close to the spawn, an end city's house, keeps them nearer: else none would be near the site)
		int keep = (int) Math.max(12, Math.min(AWAY, 0.6 * Math.sqrt(spawn.distSqr(poi.anchor))));
		for (int away = keep; far.isEmpty() && away >= 8; away -= 8) {
			for (BlockPos f : poi.floors) {
				if (f.distSqr(spawn) >= away * away) {
					far.add(f);
				}
			}
		}
		List<BlockPos> near = far.stream().filter(f -> f.distSqr(poi.anchor) <= 14 * 14).toList();
		List<BlockPos> out = new ArrayList<>();
		for (int tries = 0; out.size() < n && tries < n * 40 && !far.isEmpty(); tries++) {
			List<BlockPos> from = !near.isEmpty() && (out.size() * 10 < n * 6) ? near : far;
			BlockPos p = from.get(random.nextInt(from.size()));
			if (out.stream().allMatch(o -> o.distSqr(p) >= 9)) {
				out.add(p);
			}
		}
		return out;
	}

	/** The freeze holds them (on) or lets them go. */
	void freeze(boolean on) {
		for (Mob m : frozen) {
			if (m.isAlive()) {
				m.setNoAi(on);
			}
		}
	}

	/** After freeze time, every tick: going for players, golems for Terrorists, defusers to the bomb. */
	void tick(Match match, int now) {
		mobs.removeIf(m -> !m.isAlive());
		PlantedC4 bomb = match.objective == Match.BOMB ? match.bomb() : null;
		if (bomb != null && bomb.isAlive() && bomb.outcome() == 0) {
			defuse(bomb, now);
		} else {
			defusers.clear();
		}
		if (now % 10 != 0) {
			return;
		}
		List<ServerPlayer> alive = match.alive();
		for (Mob m : mobs) {
			if (defusers.containsKey(m)) {
				continue;
			}
			var t = m.getTarget();
			if (t instanceof ServerPlayer p && alive.contains(p) && p.distanceToSqr(m) < 40 * 40) {
				continue;
			}
			ServerPlayer best = null;
			double bestD = Double.MAX_VALUE;
			for (ServerPlayer p : alive) {
				double d = p.distanceToSqr(m);
				if (d < bestD && (d < NEAR * NEAR || d < SIGHT * SIGHT && m.hasLineOfSight(p))) {
					best = p;
					bestD = d;
				}
			}
			if (best != null) {
				aggro(m, best);
			} else {
				guard(m, match);
			}
		}
		if (Teams.T.equals(match.team)) {
			for (IronGolem g : level.getEntitiesOfClass(IronGolem.class, match.poi.area(), Entity::isAlive)) {
				if (g.getTarget() instanceof ServerPlayer p && alive.contains(p)) {
					continue;
				}
				alive.stream().filter(p -> p.distanceToSqr(g) < SIGHT * SIGHT).min(java.util.Comparator.comparingDouble(p -> p.distanceToSqr(g)))
						.ifPresent(g::setTarget);
			}
		}
	}

	/**
	 * A retake's defenders with no one to fight hold the site, as CS2's Terrorists do: they close in on the bomb, so the
	 * Counter-Terrorists meet them there as the Terrorists meet the defusers (user: endermen left CTs alone). Our numbers.
	 */
	private static void guard(Mob m, Match match) {
		PlantedC4 bomb = match.objective == Match.RETAKE ? match.bomb() : null;
		if (bomb == null || !bomb.isAlive() || !mobile(m) || m.getTarget() != null || m.distanceTo(bomb) <= GUARD) {
			return;
		}
		m.getNavigation().moveTo(bomb.getX(), bomb.getY(), bomb.getZ(), 1.0);
		m.getBrain().setMemory(MemoryModuleType.WALK_TARGET, new WalkTarget(bomb.blockPosition(), 1.0f, (int) GUARD));
	}

	/** Go for {@code p}: its target, and for the brain-run mobs (piglins, brutes) their anger too. */
	private static void aggro(Mob m, ServerPlayer p) {
		m.getBrain().setMemoryWithExpiry(MemoryModuleType.ANGRY_AT, p.getUUID(), 600L);
		m.getBrain().setMemory(MemoryModuleType.ATTACK_TARGET, p);
		m.setTarget(p);
	}

	/** The bomb is down: the nearest go to it (not those that couldn't get there) and defuse it once they're there. */
	private void defuse(PlantedC4 bomb, int now) {
		defusers.entrySet().removeIf(e -> {
			if (!e.getKey().isAlive()) {
				return true;
			}
			if (now - e.getValue() > DEFUSE_PATIENCE && e.getKey().distanceTo(bomb) > PlantedC4.DEFUSE_REACH) {
				tried.add(e.getKey());
				return true;
			}
			return false;
		});
		while (defusers.size() < DEFUSERS) {
			Mob next = mobs.stream().filter(m -> mobile(m) && !defusers.containsKey(m) && !tried.contains(m))
					.min(java.util.Comparator.comparingDouble(m -> m.distanceToSqr(bomb))).orElse(null);
			if (next == null) {
				break;
			}
			defusers.put(next, now);
		}
		for (Mob m : defusers.keySet()) {
			// nothing else on its mind: not the players, not where it was going
			m.setTarget(null);
			m.getBrain().eraseMemory(MemoryModuleType.ATTACK_TARGET);
			m.getBrain().eraseMemory(MemoryModuleType.ANGRY_AT);
			if (m.distanceTo(bomb) <= PlantedC4.DEFUSE_REACH - 0.5) {
				m.getNavigation().stop();
				m.getBrain().eraseMemory(MemoryModuleType.WALK_TARGET);
				m.getLookControl().setLookAt(bomb);
				bomb.hold(m);
			} else if (now % 10 == 0) {
				m.getNavigation().moveTo(bomb.getX(), bomb.getY(), bomb.getZ(), 1.0);
				m.getBrain().setMemory(MemoryModuleType.WALK_TARGET, new WalkTarget(bomb.blockPosition(), 1.0f, 1));
			}
		}
	}
}
