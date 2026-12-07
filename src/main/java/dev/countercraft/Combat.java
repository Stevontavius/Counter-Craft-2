package dev.countercraft;

import dev.countercraft.net.HitSoundPayload;
import dev.countercraft.net.KillFeedPayload;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.fabricmc.fabric.api.networking.v1.PlayerLookup;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;

/**
 * CS2 combat bookkeeping on the server:
 * <ul>
 * <li>Armor, for mobs only: a mob wearing an iron or diamond helmet counts as wearing CS2 kevlar + helmet (100 armor).
 * Damage then follows CS2: health takes damage x armorRatio / 2, armor takes half of the rest (if the armor can't
 * absorb that, the remainder goes to health); every hit group but the legs is armored.</li>
 * <li>Kevlar against Minecraft's damage (CS2's own goes around Minecraft armor): a player's kevlar is Minecraft armor
 * too ({@link #kevlarTick}), and is worn down by what it takes ({@link #wearKevlar}).</li>
 * <li>Hit / kill feedback sounds: who hit what, where, lethal or not, armored or not ({@link HitSoundPayload}).</li>
 * <li>The kill feed: the last CS weapon hit on each victim (with headshot / no-scope / through smoke / blind / in-air)
 * becomes a {@link KillFeedPayload} when it dies; other deaths of players, and anything a player kills, too.</li>
 * </ul>
 */
public final class Combat {
	/** CS2 ARMOR_BONUS / ARMOR_RATIO halving (CCSPlayerPawn damage code). */
	private static final float ARMOR_BONUS = 0.5f;
	private static final float START_ARMOR = 100f;
	/** A hit counts for the kill feed if the victim dies within this many ticks of it. */
	private static final long HIT_MEMORY = 100;
	/** CS2 knives' m_flArmorRatio (weapons.vdata). */
	public static final float KNIFE_ARMOR_RATIO = 1.7f;

	/** A hit for the death notice: who, with what, the flags, when, and from which grenade (its entity id; 0: none). */
	private record Hit(UUID attacker, String weapon, int flags, long tick, int source) {
	}

	private static final Map<UUID, Hit> LAST_HIT = new ConcurrentHashMap<>();
	private static final Map<UUID, Float> ARMOR = new ConcurrentHashMap<>();
	/** Players who bought a helmet (Kevlar + Helmet); mobs with armor always have one. */
	private static final java.util.Set<UUID> HELMET = ConcurrentHashMap.newKeySet();
	/**
	 * Carrying a defuse kit: saved with the player, so it stays until they die (kept through death too with
	 * keep_inventory: the death hook takes it otherwise).
	 */
	private static final net.fabricmc.fabric.api.attachment.v1.AttachmentType<Boolean> DEFUSE_KIT =
			net.fabricmc.fabric.api.attachment.v1.AttachmentRegistry.<Boolean>builder().persistent(com.mojang.serialization.Codec.BOOL).copyOnDeath()
					.buildAndRegister(CounterCraft.id("defuse_kit"));
	private static final Map<UUID, Long> BLIND_UNTIL = new ConcurrentHashMap<>();

	/** A player's CS2 armor as their own HUD shows it (armor 0-100, helmet). */
	public record Kevlar(int armor, boolean helmet) {
		static final net.minecraft.network.codec.StreamCodec<io.netty.buffer.ByteBuf, Kevlar> STREAM_CODEC =
				net.minecraft.network.codec.StreamCodec.composite(net.minecraft.network.codec.ByteBufCodecs.VAR_INT, Kevlar::armor,
						net.minecraft.network.codec.ByteBufCodecs.BOOL, Kevlar::helmet, Kevlar::new);
	}

	/** Synced to the player only (their health / armor HUD); the server's maps stay the source of truth. */
	public static final net.fabricmc.fabric.api.attachment.v1.AttachmentType<Kevlar> KEVLAR =
			net.fabricmc.fabric.api.attachment.v1.AttachmentRegistry.<Kevlar>builder()
					.syncWith(Kevlar.STREAM_CODEC, net.fabricmc.fabric.api.attachment.v1.AttachmentSyncPredicate.targetOnly())
					.buildAndRegister(CounterCraft.id("kevlar"));

	/** Push a player's armor to their HUD. */
	private static void syncArmor(Entity e) {
		if (!(e instanceof net.minecraft.server.level.ServerPlayer p)) {
			return;
		}
		float a = ARMOR.getOrDefault(p.getUUID(), 0f);
		Kevlar k = new Kevlar((int) Math.ceil(a - 1e-3f), HELMET.contains(p.getUUID()));
		if (k.armor() <= 0) {
			p.removeAttached(KEVLAR);
		} else if (!k.equals(p.getAttached(KEVLAR))) {
			p.setAttached(KEVLAR, k);
		}
	}

	private Combat() {
	}

	/** Load the class at startup: {@link #KEVLAR} must be registered before anyone joins, or it never syncs. */
	/** Airborne Scout / AWP kill: no fall damage until this game time. */
	private static final Map<UUID, Long> NO_FALL_UNTIL = new java.util.concurrent.ConcurrentHashMap<>();
	private static final long NO_FALL_TICKS = 5 * 20;

	/**
	 * Kevlar as Minecraft armor (user, 2026-10-21): a little under iron's, the vest 5 to an iron chestplate's 6 and
	 * vest and helmet 7 to iron's 8 (Minecraft counts whole armor points, rounding the sum down); over a Minecraft
	 * chestplate / helmet worn there, that piece's armor and toughness +25% instead. Our numbers but the 25%.
	 */
	private static final double VEST_ARMOR = 5.5;
	private static final double HELMET_ARMOR = 1.5;
	private static final double BOOST = 0.25;
	private static final net.minecraft.resources.Identifier KEVLAR_ID = CounterCraft.id("kevlar");

	public static void init() {
		net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents.END_SERVER_TICK.register(Combat::kevlarTick);
		net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents.ALLOW_DAMAGE.register((entity, source, amount) -> {
			Long until = NO_FALL_UNTIL.get(entity.getUUID());
			return until == null || !source.is(net.minecraft.tags.DamageTypeTags.IS_FALL) || entity.level().getGameTime() >= until;
		});
	}

	/** Every tick: each player's kevlar and helmet as Minecraft armor points (none once the kevlar's armor is gone). */
	private static void kevlarTick(net.minecraft.server.MinecraftServer server) {
		for (ServerPlayer p : server.getPlayerList().getPlayers()) {
			boolean vest = ARMOR.getOrDefault(p.getUUID(), 0f) > 0f;
			double[] chest = vest ? piece(p, EquipmentSlot.CHEST, VEST_ARMOR) : new double[2];
			double[] head = vest && HELMET.contains(p.getUUID()) ? piece(p, EquipmentSlot.HEAD, HELMET_ARMOR) : new double[2];
			setKevlar(p, net.minecraft.world.entity.ai.attributes.Attributes.ARMOR, chest[0] + head[0]);
			setKevlar(p, net.minecraft.world.entity.ai.attributes.Attributes.ARMOR_TOUGHNESS, chest[1] + head[1]);
		}
	}

	/** Kevlar on this slot: armor and toughness of its own, or a quarter more of the Minecraft piece worn there. */
	private static double[] piece(ServerPlayer p, EquipmentSlot slot, double own) {
		var mods = p.getItemBySlot(slot).getOrDefault(net.minecraft.core.component.DataComponents.ATTRIBUTE_MODIFIERS,
				net.minecraft.world.item.component.ItemAttributeModifiers.EMPTY);
		double armor = mods.compute(net.minecraft.world.entity.ai.attributes.Attributes.ARMOR, 0, slot);
		return armor > 0 ? new double[] {armor * BOOST, mods.compute(net.minecraft.world.entity.ai.attributes.Attributes.ARMOR_TOUGHNESS, 0, slot) * BOOST}
				: new double[] {own, 0};
	}

	private static void setKevlar(ServerPlayer p, net.minecraft.core.Holder<net.minecraft.world.entity.ai.attributes.Attribute> attribute, double value) {
		var inst = p.getAttribute(attribute);
		if (inst == null) {
			return;
		}
		var have = inst.getModifier(KEVLAR_ID);
		if (value <= 0) {
			if (have != null) {
				inst.removeModifier(KEVLAR_ID);
			}
		} else if (have == null || have.amount() != value) {
			inst.addOrUpdateTransientModifier(new net.minecraft.world.entity.ai.attributes.AttributeModifier(KEVLAR_ID, value,
					net.minecraft.world.entity.ai.attributes.AttributeModifier.Operation.ADD_VALUE));
		}
	}

	/**
	 * Minecraft damage that armor takes (Player.hurtArmor): kevlar loses what a worn armor piece loses in durability,
	 * Minecraft's max(1, damage / 4), from its 100.
	 */
	public static void wearKevlar(ServerPlayer p, float damage) {
		float armor = ARMOR.getOrDefault(p.getUUID(), 0f);
		if (damage <= 0f || armor <= 0f) {
			return;
		}
		float left = armor - Math.max(1f, (int) (damage / 4f));
		if (left > 0f) {
			ARMOR.put(p.getUUID(), left);
		} else {
			ARMOR.remove(p.getUUID());
		}
		syncArmor(p);
	}

	/** Buy menu: Kevlar (100 armor) or Kevlar + Helmet. False if it would change nothing (CS2 refuses the purchase). */
	public static boolean giveArmor(Player player, boolean helmet) {
		boolean full = ARMOR.getOrDefault(player.getUUID(), 0f) >= START_ARMOR;
		boolean hasHelmet = HELMET.contains(player.getUUID());
		if (full && (hasHelmet || !helmet)) {
			return false;
		}
		ARMOR.put(player.getUUID(), START_ARMOR);
		if (helmet) {
			HELMET.add(player.getUUID());
		}
		syncArmor(player);
		return true;
	}

	/** Full kevlar but no helmet: Kevlar + Helmet costs just the helmet. */
	public static boolean fullArmorNoHelmet(Player player) {
		return ARMOR.getOrDefault(player.getUUID(), 0f) >= START_ARMOR && !HELMET.contains(player.getUUID());
	}

	public static boolean giveDefuser(Player player) {
		if (hasDefuser(player)) {
			return false;
		}
		player.setAttached(DEFUSE_KIT, true);
		return true;
	}

	public static boolean hasDefuser(Player player) {
		return player.hasAttached(DEFUSE_KIT);
	}

	public static void takeDefuser(Player player) {
		player.removeAttached(DEFUSE_KIT);
	}

	/** A player's CS2 armor (0-100). */
	public static float armorOf(Player player) {
		return ARMOR.getOrDefault(player.getUUID(), 0f);
	}

	public static boolean hasHelmet(Player player) {
		return HELMET.contains(player.getUUID());
	}

	/** A player respawned: their HUD gets the armor they kept (keep_inventory), if any. */
	public static void respawned(net.minecraft.server.level.ServerPlayer p) {
		syncArmor(p);
	}

	/** Put a player's armor back (a refund: Refunds). */
	public static void setArmor(Player player, float armor, boolean helmet) {
		if (armor > 0f) {
			ARMOR.put(player.getUUID(), armor);
		} else {
			ARMOR.remove(player.getUUID());
		}
		if (helmet) {
			HELMET.add(player.getUUID());
		} else {
			HELMET.remove(player.getUUID());
		}
		syncArmor(player);
	}

	/**
	 * Armor applies: a mob with an iron / diamond helmet (CS2 kevlar + helmet) or a player who bought kevlar, with armor
	 * left.
	 */
	public static boolean armored(Entity e) {
		if (e instanceof Player) {
			return ARMOR.getOrDefault(e.getUUID(), 0f) > 0f;
		}
		if (!(e instanceof Mob mob)) {
			return false;
		}
		ItemStack head = mob.getItemBySlot(EquipmentSlot.HEAD);
		return (head.is(Items.IRON_HELMET) || head.is(Items.DIAMOND_HELMET)) && ARMOR.getOrDefault(e.getUUID(), START_ARMOR) > 0f;
	}

	/** CS2 damage after armor (CS HP), taking the armor's share off the mob's armor. */
	/** As {@link #afterArmor(Entity, float, float)} for a hit on a CS2 hit group: legs aren't armored. */
	public static float afterArmor(Entity victim, float csDamage, float armorRatio, int hitGroup) {
		return armorCovers(victim, hitGroup) ? afterArmor(victim, csDamage, armorRatio) : csDamage;
	}

	/** Armor covers this hit group on this victim: not the legs, and the head only with a helmet. */
	public static boolean armorCovers(Entity victim, int hitGroup) {
		if (!dev.countercraft.gun.Hitboxes.armorCovers(hitGroup)) {
			return false;
		}
		return hitGroup != dev.countercraft.gun.Hitboxes.HEAD || !(victim instanceof Player) || HELMET.contains(victim.getUUID());
	}

	public static float afterArmor(Entity victim, float csDamage, float armorRatio) {
		if (!armored(victim)) {
			return csDamage;
		}
		float armor = ARMOR.getOrDefault(victim.getUUID(), START_ARMOR);
		float toHealth = csDamage * armorRatio * 0.5f;
		float toArmor = (csDamage - toHealth) * ARMOR_BONUS;
		if (toArmor > armor) {
			toHealth = csDamage - armor / ARMOR_BONUS;
			toArmor = armor;
		}
		ARMOR.put(victim.getUUID(), armor - toArmor);
		syncArmor(victim);
		return toHealth;
	}

	/** The player was flashed (for the kill feed's blind-kill icon); {@code strength} below 1: a teammate's, never fully white. */
	public static void flashed(ServerPlayer p, float seconds, float strength) {
		long now = p.level().getGameTime();
		BLIND_UNTIL.merge(p.getUUID(), now + (long) Math.ceil(seconds * 20f), Math::max);
		if (strength >= 1f) {
			// the white-out: the first 45 % of the flash (as the flash overlay draws it)
			long white = now + (long) Math.ceil(seconds * 0.45f * 20f);
			WHITE_UNTIL.merge(p.getUUID(), white, Math::max);
		}
	}

	private static final Map<UUID, Long> WHITE_UNTIL = new ConcurrentHashMap<>();

	/** Fully flashed: still in the flash's full white-out. */
	public static boolean fullyFlashed(LivingEntity e) {
		Long w = WHITE_UNTIL.get(e.getUUID());
		return w != null && e.level().getGameTime() < w;
	}

	/** Flags the attacker contributes to a kill notice: blind, in the air. */
	public static int attackerFlags(LivingEntity attacker) {
		int f = 0;
		Long blind = BLIND_UNTIL.get(attacker.getUUID());
		if (blind != null && attacker.level().getGameTime() < blind) {
			f |= KillFeedPayload.F_BLIND;
		}
		if (!attacker.onGround() && !attacker.isInWater() && !attacker.onClimbable()) {
			f |= KillFeedPayload.F_INAIR;
		}
		return f;
	}

	/** Remember a CS weapon hit on a victim (by kill feed icon name) for its death notice. */
	/** The weapon of the last hit marked on this entity (kill feed id), or null. */
	public static String lastWeapon(UUID victim) {
		Hit h = LAST_HIT.get(victim);
		return h == null ? null : h.weapon();
	}

	public static void markHit(Entity attacker, Entity victim, String weapon, int flags) {
		markHit(attacker, victim, weapon, flags, 0);
	}

	/** As above, from the grenade with this entity id (one grenade's kills count together: the multi-kill bonus). */
	public static void markHit(Entity attacker, Entity victim, String weapon, int flags, int source) {
		LAST_HIT.put(victim.getUUID(), new Hit(attacker == null ? null : attacker.getUUID(), weapon, flags, victim.level().getGameTime(), source));
	}

	/** Hit / kill feedback: to the attacker, the victim and everyone near the victim. */
	public static void hitSound(ServerLevel level, Entity attacker, Entity victim, boolean head, boolean lethal, boolean armored, boolean knife,
			Vec3 at) {
		int flags = (head ? HitSoundPayload.F_HEAD : 0) | (lethal ? HitSoundPayload.F_LETHAL : 0) | (armored ? HitSoundPayload.F_ARMOR : 0)
				| (knife ? HitSoundPayload.F_KNIFE : 0);
		HitSoundPayload p = new HitSoundPayload(attacker == null ? -1 : attacker.getId(), victim.getId(), flags, (float) at.x, (float) at.y,
				(float) at.z);
		java.util.Set<ServerPlayer> to = new java.util.HashSet<>(PlayerLookup.tracking(victim));
		if (attacker instanceof ServerPlayer sp) {
			to.add(sp);
		}
		if (victim instanceof ServerPlayer sp) {
			to.add(sp);
		}
		for (ServerPlayer sp : to) {
			if (ServerPlayNetworking.canSend(sp, HitSoundPayload.TYPE)) {
				ServerPlayNetworking.send(sp, p);
			}
		}
	}

	/** A living thing died: post a death notice if a player was involved (as victim or killer), or something blew it up. */
	public static void onDeath(LivingEntity victim, DamageSource source) {
		if (!(victim.level() instanceof ServerLevel level)) {
			return;
		}
		Entity killer = source.getEntity();
		Hit hit = LAST_HIT.remove(victim.getUUID());
		if (!(victim instanceof net.minecraft.server.level.ServerPlayer vp0 && dev.countercraft.team.CsInventory.keepsInventory(vp0))) {
			// (keep_inventory: a player keeps their kevlar, helmet and defuse kit too, as Minecraft armor is kept)
			ARMOR.remove(victim.getUUID());
			HELMET.remove(victim.getUUID());
			syncArmor(victim);
			victim.removeAttached(DEFUSE_KIT);
		}
		if (hit != null && level.getGameTime() - hit.tick() > HIT_MEMORY) {
			hit = null;
		}
		if (hit != null && (hit.flags() & KillFeedPayload.GRENADE_DIRECT) != 0
				&& (source.getDirectEntity() == null || source.getDirectEntity().getId() != hit.source())) {
			// bonked / popped / hit through a window, then killed by something else: those don't count
			hit = new Hit(hit.attacker(), hit.weapon(), hit.flags() & ~KillFeedPayload.GRENADE_DIRECT, hit.tick(), hit.source());
		}
		if (killer == null && hit != null && hit.attacker() != null) {
			killer = level.getEntity(hit.attacker());
		}
		boolean victimPlayer = victim instanceof Player;
		boolean killerPlayer = killer instanceof Player;
		if (victimPlayer && killer instanceof net.minecraft.server.level.ServerPlayer tk && killer != victim) {
			dev.countercraft.team.FriendlyFire.teamKill(tk);
		}
		if (victim instanceof net.minecraft.server.level.ServerPlayer vp) {
			// CS2's death cam / panel and ragdoll (the weapon as the kill feed would name it)
			Entity k = killer;
			String w = k == null || k == victim ? "" : hit != null && (hit.attacker() == null || hit.attacker().equals(k.getUUID())) ? hit.weapon() : "";
			int fl = hit != null ? hit.flags() & KillFeedPayload.FEED_FLAGS : 0;
			DeathTracker.died(vp, source, k, w, fl);
		}
		// explosions (a creeper, TNT; not CS2's HE grenade, which has its own icon) show as "<who> [TNT] <victim>"
		boolean blast = source.is(net.minecraft.tags.DamageTypeTags.IS_EXPLOSION) && !source.is(CounterCraft.GRENADE);
		if (!victimPlayer && !killerPlayer && !(blast && killer != null && killer != victim)) {
			return;
		}
		int flags = 0;
		String weapon;
		if (hit != null && "planted_c4".equals(hit.weapon()) && hit.attacker() == null) {
			weapon = "planted_c4"; // the bomb got them: CS2's feed shows the bomb alone
		} else if (killer == null || killer == victim) {
			flags |= KillFeedPayload.F_SUICIDE;
			weapon = "";
		} else if (hit != null && (hit.attacker() == null || hit.attacker().equals(killer.getUUID()))) {
			weapon = hit.weapon();
			flags |= hit.flags();
		} else if (blast) {
			weapon = "item:minecraft:tnt";
		} else if (killer instanceof LivingEntity le && !le.getMainHandItem().isEmpty()) {
			weapon = "item:" + BuiltInRegistries.ITEM.getKey(le.getMainHandItem().getItem());
		} else {
			weapon = "";
		}
		if (killer instanceof net.minecraft.server.level.ServerPlayer sp && killer != victim) {
			dev.countercraft.team.Economy.onKill(sp, victim, weapon, hit != null ? hit.flags() : 0, hit != null ? hit.source() : 0);
			dev.countercraft.team.Assists.onKill(sp, victim);
			dev.countercraft.Achievements.onKill(sp, victim, weapon, hit != null ? hit.flags() : 0, hit != null ? hit.source() : 0);
			dev.countercraft.RunStats.onKill(sp, victim, weapon, hit != null ? hit.flags() : 0);
			// an airborne Scout / AWP kill: 5 s without fall damage
			if (hit != null && (hit.flags() & KillFeedPayload.F_INAIR) != 0 && (weapon.equals("ssg08") || weapon.equals("awp"))) {
				NO_FALL_UNTIL.put(sp.getUUID(), level.getGameTime() + NO_FALL_TICKS);
			}
		}
		String killerName = killer == null || killer == victim ? "" : killer.getDisplayName().getString();
		KillFeedPayload p = new KillFeedPayload(killerName, killerPlayer, killer == null ? -1 : killer.getId(), victim.getDisplayName().getString(),
				victimPlayer, victim.getId(), weapon, flags & KillFeedPayload.FEED_FLAGS, faction(killer == victim ? null : killer), faction(victim));
		for (ServerPlayer sp : level.getServer().getPlayerList().getPlayers()) {
			if (ServerPlayNetworking.canSend(sp, KillFeedPayload.TYPE)) {
				ServerPlayNetworking.send(sp, p);
			}
		}
	}

	/** CS2's kill feed icon for a knife item id. */
	public static String knifeIcon(String knife) {
		return switch (knife) {
			case "knife_ct" -> "knife";
			case "knife_navaja" -> "knife_gypsy_jackknife";
			case "knife_talon" -> "knife_widowmaker";
			case "knife_bowie" -> "knife_survival_bowie";
			default -> knife;
		};
	}

	/** Did a bullet from {@code from} to {@code to} pass through an active smoke cloud (the cloud as drawn: SmokeFill)? */
	public static boolean throughSmoke(ServerLevel level, Vec3 from, Vec3 to) {
		return smokeDepth(level, from, to) > 0;
	}

	/** Steps along a line through smoke (blocks): finer than a cloud's cells. */
	private static final double SMOKE_STEP = 0.25;

	/** How far (blocks) the segment runs through active smoke clouds (summed over clouds; the clouds as drawn: SmokeFill). */
	public static double smokeDepth(ServerLevel level, Vec3 from, Vec3 to) {
		Vec3 d = to.subtract(from);
		double len = d.length();
		if (len < 1e-6) {
			return 0;
		}
		Vec3 u = d.scale(1 / len);
		double total = 0;
		for (dev.countercraft.gun.SmokeFill.Cloud c : dev.countercraft.gun.GrenadeEntity.clouds(level, new net.minecraft.world.phys.AABB(from, to))) {
			// the part of the line inside this cloud's grid, then step along it
			Vec3 lo = c.origin();
			Vec3 hi = lo.add(dev.countercraft.gun.SmokeFill.GX * dev.countercraft.gun.SmokeFill.CELL, dev.countercraft.gun.SmokeFill.GY
					* dev.countercraft.gun.SmokeFill.CELL, dev.countercraft.gun.SmokeFill.GZ * dev.countercraft.gun.SmokeFill.CELL);
			var hit = new net.minecraft.world.phys.AABB(lo, hi);
			double t0 = hit.contains(from) ? 0 : hit.clip(from, to).map(p -> p.distanceTo(from)).orElse(-1.0);
			if (t0 < 0) {
				continue;
			}
			double t1 = hit.contains(to) ? len : hit.clip(to, from).map(p -> len - p.distanceTo(to)).orElse(len);
			for (double t = t0 + SMOKE_STEP / 2; t < t1; t += SMOKE_STEP) {
				if (c.covers(from.add(u.scale(t)), 1.0)) {
					total += SMOKE_STEP;
				}
			}
		}
		return total;
	}

	public static void forget(UUID player) {
		BLIND_UNTIL.remove(player);
		WHITE_UNTIL.remove(player);
	}

	/** A player's faction for the kill feed ("t" / "ct"; "" without one, or for anything that isn't a player). */
	private static String faction(Entity e) {
		if (!(e instanceof Player p)) {
			return "";
		}
		String t = p.getAttached(dev.countercraft.team.Teams.TEAM);
		return t == null ? "" : t;
	}
}
