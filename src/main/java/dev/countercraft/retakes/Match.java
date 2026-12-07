package dev.countercraft.retakes;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import dev.countercraft.CounterCraft;
import dev.countercraft.gun.PlantedC4;
import dev.countercraft.net.RetakesLoadingPayload;
import dev.countercraft.net.RetakesRoundEndPayload;
import dev.countercraft.net.RetakesRoundPayload;
import dev.countercraft.team.AnotherChance;
import dev.countercraft.team.CsInventory;
import dev.countercraft.team.Economy;
import dev.countercraft.team.Teams;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.fabric.api.attachment.v1.AttachmentRegistry;
import net.fabricmc.fabric.api.attachment.v1.AttachmentType;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * A Minecraft Retakes match: one dimension's rounds at its point of interest ({@link Poi}), until the players have won
 * {@link #TO_WIN} (a lost round is just played again); then the next dimension, and after the third the setup again.
 * Everyone plays the dimension's team; the structure's mobs are the other side ({@link Defenders}).
 * <ul>
 * <li>{@link #BOMB} (Terrorists, anywhere): plant at the bomb site and let it blow. Everyone dead before it's down, or
 * the clock running out, loses; once it's down the mobs have to defuse it.</li>
 * <li>{@link #RETAKE} (Counter-Terrorists, Nether and End): the bomb is down at the site when the round goes live; defuse
 * it before it blows, and don't all die.</li>
 * <li>{@link #HOSTAGE} (Counter-Terrorists, Overworld): carry a hostage to the rescue zone ({@link Hostages}) before
 * the clock runs out, and don't all die.</li>
 * </ul>
 * A round: the structure is put back as it was and its mobs come back, everyone's at the team's spawn (healed; the dead
 * come back with their starting pistol and knife, the living keep what they have, every gun full again), then CS2's
 * freeze time (no one moves, mobs included, nothing hurts the team; buying goes on {@link #BUY_TICKS} from the start),
 * {@link #GRACE_TICKS} when the world can't hurt them yet (lava, fire, falls), the round, and {@link #RESTART_TICKS}
 * after it's decided, the next. Dying with a teammate still in it, you watch them (Another Chance's spectating). The stage's first
 * round opens with the team intro. CS2 competitive's money (gamemode_competitive.cfg): $800 at the start of each
 * dimension (a new match: armor and weapons too go, but the knife and starting pistol), the round's team income (win or
 * loss bonus), $300 for planting or defusing, the kill awards of the weapon.
 * Progress (dimension, score) lives with the overworld's data.
 */
public final class Match {
	/** Round wins that take a dimension (the user's: first to 3). */
	public static final int TO_WIN = 3;
	/** CS2 competitive's mp_freezetime 15 (gamemode_competitive.cfg). */
	public static final int FREEZE_TICKS = 15 * 20;
	/** The buy period from the round's start: 30 s (the user's; CS2 competitive's mp_buytime is 20). */
	public static final int BUY_TICKS = 30 * 20;
	/** mp_roundtime_defuse / mp_roundtime_hostage 1.92 minutes (competitive). */
	public static final int ROUND_TICKS = Math.round(1.92f * 60 * 20);
	/** mp_round_restart_delay: not in the competitive cfg; 7 s, its default as we know it (not measured). */
	public static final int RESTART_TICKS = 7 * 20;
	/** After freeze time (when nothing hurts the team), this long that nothing from the world does (the user's: 5 s). */
	public static final int GRACE_TICKS = 5 * 20;

	public static final int BOMB = 0;
	public static final int RETAKE = 1;
	public static final int HOSTAGE = 2;

	public static final int LOADING = 0;
	public static final int FREEZE = 2;
	public static final int LIVE = 3;
	public static final int PLANTED = 4;
	public static final int OVER = 5;

	public static final int BOMBED = 0;
	public static final int DEFUSED = 1;
	public static final int ELIMINATED = 2;
	public static final int TIME = 3;
	public static final int RESCUED = 4;

	/** CS2 competitive's team income (cash_team_*) and its loss bonus steps (mp_starting_losses 1, $1400 + $500 a loss, up to $3400). */
	private static final int CASH_BOMB_WIN = 3500;
	private static final int CASH_DEFUSE_WIN = 3500;
	private static final int CASH_RESCUE_WIN = 2900;
	private static final int CASH_LOSER = 1400;
	private static final int CASH_LOSER_STEP = 500;
	private static final int STARTING_LOSSES = 1;
	private static final int MAX_LOSSES = 5;
	private static final int CASH_PLANTED_LOST = 600;
	/** cash_player_bomb_planted / _defused. */
	private static final int CASH_PLANT = 300;
	private static final int CASH_DEFUSE = 300;

	/** The run's way through: the stage (0..2, from the start's dimension on), the score, the loss bonus's count, the stage's structure. */
	record Progress(int stage, int wins, int losses, int streak, int poiX, int poiZ, boolean poi) {
		static final Codec<Progress> CODEC = RecordCodecBuilder.create(i -> i.group(
				Codec.INT.fieldOf("stage").forGetter(Progress::stage),
				Codec.INT.fieldOf("wins").forGetter(Progress::wins),
				Codec.INT.fieldOf("losses").forGetter(Progress::losses),
				Codec.INT.fieldOf("streak").forGetter(Progress::streak),
				Codec.INT.fieldOf("poi_x").forGetter(Progress::poiX),
				Codec.INT.fieldOf("poi_z").forGetter(Progress::poiZ),
				Codec.BOOL.fieldOf("poi").forGetter(Progress::poi)).apply(i, Progress::new));
		static final Progress START = new Progress(0, 0, 0, STARTING_LOSSES, 0, 0, false);
	}

	static final AttachmentType<Progress> PROGRESS = AttachmentRegistry.<Progress>builder().persistent(Progress.CODEC)
			.buildAndRegister(CounterCraft.id("retakes_progress"));

	private static final Identifier FROZEN = CounterCraft.id("retakes_freeze");

	private static Match current;

	final ServerLevel level;
	final String team;
	final int objective;
	final Poi poi;
	private final Defenders defenders;
	private final Hostages hostages;
	private final int stage;
	private int phase = LOADING;
	private int phaseEnds;
	private int buyEnds;
	private int roundEnds;
	/** When the round went live (server ticks): the world's grace runs from it. */
	private int liveAt = -1;
	private boolean restoring;
	private PlantedC4 bomb;
	private boolean plantedByPlayers;
	private final Set<UUID> playing = new LinkedHashSet<>();
	private int wins;
	private int losses;
	private int streak;
	/** Where each player out of the round fell, and those to take back there (respawned at the world's spawn). */
	private final java.util.Map<UUID, Vec3> fell = new java.util.HashMap<>();
	private final Set<UUID> toWatch = new java.util.HashSet<>();
	/** The stage's first round (fresh, not picked up after a restart): the team intro, $800 for everyone. */
	private boolean fresh;
	private boolean changed;

	private Match(ServerLevel level, Retakes.Setup setup, Progress p) {
		this.level = level;
		this.team = setup.team(level.dimension());
		this.poi = new Poi(level, from(level), p.poi() ? new ChunkPos(p.poiX(), p.poiZ()) : null);
		this.objective = Teams.T.equals(team) ? BOMB : poi.kind == Poi.Kind.OUTPOST ? HOSTAGE : RETAKE;
		this.defenders = new Defenders(level);
		this.hostages = new Hostages(level);
		this.stage = p.stage();
		this.wins = p.wins();
		this.losses = p.losses();
		this.streak = p.streak();
		this.fresh = !p.poi();
	}

	/** The bomb site round its anchor (a chest, or an end city house's floor): 3 blocks each way sideways, 1 down, 3 up. */
	public static AABB siteBox(BlockPos anchor) {
		return new AABB(anchor.getX() - 3, anchor.getY() - 1, anchor.getZ() - 3, anchor.getX() + 4, anchor.getY() + 3, anchor.getZ() + 4);
	}

	/** Loads the class at mod init ({@link #PROGRESS} must be registered before the world loads). */
	static void init() {
	}

	static void stop() {
		current = null;
	}

	/** The dimension of the run's {@code stage}: the start's, then on through Minecraft's order. */
	static ResourceKey<Level> stageDim(Retakes.Setup setup, int stage) {
		return Retakes.DIMENSIONS.get((setup.start() + stage) % Retakes.DIMENSIONS.size());
	}

	/** Where a dimension's structure is looked for from: the world's spawn, the Nether under it, the End's middle. */
	private static BlockPos from(ServerLevel level) {
		BlockPos spawn = level.getServer().overworld().getRespawnData().pos();
		if (level.dimension() == Level.NETHER) {
			return new BlockPos(spawn.getX() / 8, 64, spawn.getZ() / 8);
		}
		return level.dimension() == Level.END ? new BlockPos(0, 64, 0) : spawn;
	}

	/** Every server tick of a Retakes world once its setup's done. */
	static void tick(MinecraftServer server, Retakes.Setup setup, int now) {
		Progress p = server.overworld().getAttachedOrElse(PROGRESS, Progress.START);
		ResourceKey<Level> dim = stageDim(setup, p.stage());
		if (current == null || current.level.dimension() != dim) {
			ServerLevel level = server.getLevel(dim);
			current = new Match(level != null ? level : server.overworld(), setup, p);
			world(server);
		}
		current.tick(server, now);
	}

	/** A Retakes world's own rules: no mobs but the match's, Minecraft items kept on death (CS2's weapons drop). */
	private static void world(MinecraftServer server) {
		GameRules rules = server.overworld().getGameRules();
		rules.set(GameRules.SPAWN_MOBS, false, server);
		rules.set(GameRules.SPAWN_MONSTERS, false, server);
		rules.set(GameRules.SPAWN_PATROLS, false, server);
		rules.set(GameRules.SPAWN_PHANTOMS, false, server);
		rules.set(GameRules.SPAWN_WANDERING_TRADERS, false, server);
		rules.set(GameRules.KEEP_INVENTORY, true, server);
	}

	private static List<ServerPlayer> players(MinecraftServer server) {
		List<ServerPlayer> out = new ArrayList<>();
		for (ServerPlayer p : server.getPlayerList().getPlayers()) {
			if (!dev.countercraft.bot.TestBots.isBot(p)) {
				out.add(p);
			}
		}
		return out;
	}

	private void tick(MinecraftServer server, int now) {
		List<ServerPlayer> players = players(server);
		playing.removeIf(id -> server.getPlayerList().getPlayer(id) == null);
		if (now % 100 == 0) {
			poi.keepLoaded();
		}
		if (phase == LOADING) {
			load(server, players, now);
			return;
		}
		for (ServerPlayer p : players) {
			if (!playing.contains(p.getUUID())) {
				join(p);
			}
			if (toWatch.remove(p.getUUID())) {
				if (phase == FREEZE) {
					place(p, new ArrayList<>(playing).indexOf(p.getUUID())); // freeze time: they're in this round
				} else if (p.isSpectator()) {
					Vec3 at = fell.getOrDefault(p.getUUID(), Retakes.slot(poi.spawn, 0));
					p.teleportTo(level, at.x, at.y + 1, at.z, Set.of(), p.getYRot(), p.getXRot(), true);
				}
			}
		}
		if (phase == FREEZE || protectedFromWorld(now)) {
			rescue();
		}
		switch (phase) {
			case FREEZE -> {
				if (restoring && poi.restoreStep()) {
					restoring = false;
					spawnMobs();
				}
				if (!restoring && now >= phaseEnds) {
					goLive(now);
				}
			}
			case LIVE, PLANTED -> {
				defenders.tick(this, now);
				if (objective == HOSTAGE) {
					hostages.tick(this, now);
				}
				decide(now);
			}
			case OVER -> {
				defenders.tick(this, now);
				if (now >= phaseEnds) {
					next(server, now);
					return;
				}
			}
			default -> {
			}
		}
		if (changed || now % 20 == 0) {
			changed = false;
			broadcast(now);
		}
	}

	// ---------------------------------------------------------------- the stage's start

	private void load(MinecraftServer server, List<ServerPlayer> players, int now) {
		for (ServerPlayer p : players) {
			if (!Retakes.held(p)) {
				Retakes.hold(p);
			}
			if (now % 5 == 0) {
				send(p, new RetakesLoadingPayload(level.dimension().identifier().toString(), team, poi.progress()));
			}
		}
		if (!poi.step()) {
			return;
		}
		if (poi.failed()) {
			say(server, "Minecraft Retakes: there's no " + poi.kind.title + " to play at in " + Retakes.dimName(level.dimension()) + ". On to the next.");
			stageDone(server);
			return;
		}
		save(server);
		startRound(players, now);
	}

	private void save(MinecraftServer server) {
		ChunkPos c = poi.startChunk();
		server.overworld().setAttached(PROGRESS, new Progress(stage, wins, losses, streak, c.x(), c.z(), true));
	}

	// ---------------------------------------------------------------- rounds

	private void startRound(List<ServerPlayer> players, int now) {
		phase = FREEZE;
		phaseEnds = now + FREEZE_TICKS;
		buyEnds = now + BUY_TICKS;
		roundEnds = phaseEnds + ROUND_TICKS;
		bomb = null;
		plantedByPlayers = false;
		hostages.end();
		clearArea();
		poi.beginRestore();
		restoring = true;
		playing.clear();
		List<ServerPlayer> lined = new ArrayList<>();
		for (ServerPlayer p : players) {
			playing.add(p.getUUID());
			if (place(p, lined.size())) {
				lined.add(p);
			}
		}
		if (objective == BOMB && !lined.isEmpty()) {
			// CS2 gives the bomb to a Terrorist at random
			CsInventory.give(lined.get(level.getRandom().nextInt(lined.size())), new ItemStack(CounterCraft.C4));
		}
		for (ServerPlayer p : players) {
			Retakes.release(p); // (the loading's hold; the intro holds those it shows)
		}
		if (fresh && !lined.isEmpty()) {
			Retakes.intro(level, poi.spawn, lined, now);
		}
		fresh = false;
		changed = true;
		CounterCraft.LOG.info("[countercraft] Minecraft Retakes: {} round {} ({} - {}), {} players", Retakes.dimName(level.dimension()),
				wins + losses + 1, wins, losses, lined.size());
	}

	/** Everything left from the last round in the structure: its mobs, hostages, items, bombs. */
	private void clearArea() {
		for (Entity e : level.getEntities((Entity) null, poi.area(), e -> Poi.fixture(e) || Poi.clutter(e))) {
			e.discard();
		}
	}

	private void spawnMobs() {
		List<Entity> fixtures = poi.spawnFixtures();
		defenders.spawn(poi, fixtures, Math.max(1, playing.size()), wins, level.getRandom());
		if (objective == HOSTAGE) {
			hostages.spawn(poi, level.getRandom());
		}
	}

	/** {@code p} into the round at the spawn's {@code slot}: on the team, healed, armed as CS2 has it, frozen. */
	private boolean place(ServerPlayer p, int slot) {
		if (!p.isAlive()) {
			return false; // (dead: they're placed when they respawn)
		}
		if (AnotherChance.waiting(p) || p.isSpectator()) {
			AnotherChance.revive(p);
		}
		Teams.set(p, team);
		CsInventory.refreshKnife(p);
		Vec3 at = safe(Retakes.slot(poi.spawn, slot));
		p.teleportTo(level, at.x, at.y, at.z, Set.of(), yawToSite(at), 0f, true);
		p.setDeltaMovement(Vec3.ZERO);
		p.resetFallDistance();
		p.clearFire();
		p.removeAllEffects();
		p.setHealth(p.getMaxHealth());
		p.getFoodData().setFoodLevel(20);
		p.getFoodData().setSaturation(5f);
		p.setAirSupply(p.getMaxAirSupply());
		takeC4(p);
		if (fresh) {
			// a new dimension is a new match, as CS2's: $800, no armor, only the knife (the starting pistol below)
			Economy.set(p, dev.countercraft.ServerCvars.get("mp_startmoney"));
			var cs = CsInventory.of(p);
			for (int i = 0; i < CsInventory.SIZE; i++) {
				if (i != CsInventory.KNIFE) {
					cs.items.set(i, ItemStack.EMPTY);
				}
			}
			CsInventory.markDirty(p);
			dev.countercraft.Combat.setArmor(p, 0f, false);
			dev.countercraft.Combat.takeDefuser(p);
			McItems.strip(p);
		}
		dev.countercraft.team.Loadouts.giveStartingPistol(p);
		refill(p);
		CsInventory.csModeOn(p); // (no Minecraft hotbar in Retakes)
		freeze(p, true);
		return true;
	}

	/** CS2 tops up the guns you kept at the round's start: a full magazine and reserve each, any reload called off. */
	private static void refill(ServerPlayer p) {
		var cs = CsInventory.of(p);
		for (ItemStack stack : cs.items) {
			if (stack.getItem() instanceof dev.countercraft.gun.GunItem gun) {
				stack.set(dev.countercraft.ModComponents.AMMO, gun.spec().magSize());
				stack.set(dev.countercraft.ModComponents.RESERVE, gun.spec().reserve());
				stack.remove(dev.countercraft.ModComponents.RELOAD_END);
				stack.remove(dev.countercraft.ModComponents.RELOAD_START);
				stack.remove(dev.countercraft.ModComponents.RELOAD_SHELLS);
				stack.remove(dev.countercraft.ModComponents.RELOAD_AMMO_AT);
			}
		}
		CsInventory.markDirty(p);
	}

	private float yawToSite(Vec3 from) {
		Vec3 site = Vec3.atBottomCenterOf(poi.anchor);
		return (float) Math.toDegrees(Math.atan2(-(site.x - from.x), site.z - from.z));
	}

	/** The team intro is over: everyone turns to the site. */
	static void introDone(List<ServerPlayer> players) {
		Match m = current;
		if (m == null) {
			return;
		}
		for (ServerPlayer p : players) {
			if (p.level() == m.level) {
				p.teleportTo(m.level, p.getX(), p.getY(), p.getZ(), Set.of(), m.yawToSite(p.position()), 0f, true);
			}
		}
	}

	/** No bomb but this round's (CS2 takes it off everyone; one Terrorist gets it). */
	private static void takeC4(ServerPlayer p) {
		var cs = CsInventory.of(p);
		if (cs.get(CsInventory.C4).getItem() instanceof dev.countercraft.gun.C4Item) {
			cs.items.set(CsInventory.C4, ItemStack.EMPTY);
			CsInventory.markDirty(p);
		}
		var inv = p.getInventory();
		for (int i = 0; i < inv.getContainerSize(); i++) {
			if (inv.getItem(i).getItem() instanceof dev.countercraft.gun.C4Item) {
				inv.setItem(i, ItemStack.EMPTY);
			}
		}
	}

	/** Freeze time holds them still (Minecraft movement; CS movement checks the round itself), or lets them go. */
	private static void freeze(ServerPlayer p, boolean on) {
		for (var attribute : List.of(Attributes.MOVEMENT_SPEED, Attributes.JUMP_STRENGTH)) {
			var a = p.getAttribute(attribute);
			if (a == null) {
				continue;
			}
			if (on) {
				a.addOrUpdateTransientModifier(new AttributeModifier(FROZEN, -1.0, AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL));
			} else {
				a.removeModifier(FROZEN);
			}
		}
	}

	/** A player who wasn't here when the round started: in it during freeze time, else watching until the next. */
	private void join(ServerPlayer p) {
		playing.add(p.getUUID());
		Teams.set(p, team);
		CsInventory.refreshKnife(p);
		if (phase == FREEZE) {
			place(p, playing.size() - 1);
		} else if (p.isAlive()) {
			takeC4(p);
			AnotherChance.down(p);
			Vec3 at = Retakes.slot(poi.spawn, 0);
			p.teleportTo(level, at.x, at.y + 2, at.z, Set.of(), yawToSite(at), 0f, true);
		}
		changed = true;
	}

	private void goLive(int now) {
		phase = LIVE;
		liveAt = now;
		for (UUID id : playing) {
			ServerPlayer p = level.getServer().getPlayerList().getPlayer(id);
			if (p != null) {
				freeze(p, false);
			}
		}
		defenders.freeze(false);
		if (objective == RETAKE) {
			bomb = PlantedC4.plantAt(level, Vec3.atBottomCenterOf(poi.bombSpot), level.getRandom().nextFloat() * 360f);
			phase = PLANTED;
		}
		changed = true;
	}

	/** The round's first seconds after freeze time: the world (lava, fire, falls, walls) can't hurt the team yet. */
	private boolean protectedFromWorld(int now) {
		return (phase == LIVE || phase == PLANTED) && liveAt >= 0 && now - liveAt < GRACE_TICKS;
	}

	/**
	 * While the team is protected: anyone in lava or fire is taken to the nearest safe floor and put out (they'd burn on
	 * after it, or stand in it as soon as it's over).
	 */
	private void rescue() {
		for (UUID id : playing) {
			ServerPlayer p = level.getServer().getPlayerList().getPlayer(id);
			if (p == null || p.level() != level || !p.isAlive() || p.isSpectator() || Retakes.held(p)) {
				continue;
			}
			boolean burning = p.isInLava() || hazard(level.getBlockState(p.blockPosition())) || hazard(level.getBlockState(p.blockPosition().below()));
			if (burning) {
				Vec3 at = safe(p.position());
				p.teleportTo(level, at.x, at.y, at.z, Set.of(), p.getYRot(), p.getXRot(), true);
				p.setDeltaMovement(Vec3.ZERO);
				p.resetFallDistance();
				CounterCraft.LOG.info("[countercraft] Minecraft Retakes: {} was in lava or fire at the spawn: moved to {}", p.getGameProfile().name(),
						BlockPos.containing(at).toShortString());
			}
			if (burning || p.isOnFire()) {
				p.clearFire();
			}
		}
	}

	/**
	 * {@code want}, if a player can stand there safely; else the nearest place near it that's safe (nothing hot or wet
	 * next to it first), else near the team's spawn. Spawns are checked as players are put there, every round: the
	 * spot search only looked at the lineup's row, and lava flows.
	 */
	private Vec3 safe(Vec3 want) {
		BlockPos c = BlockPos.containing(want);
		if (standable(c) && !nearHot(c)) {
			return want;
		}
		BlockPos best = nearestSafe(c, 4);
		if (best == null) {
			best = nearestSafe(poi.spawn.feet(), 12);
		}
		return best == null ? want : Vec3.atBottomCenterOf(best);
	}

	private BlockPos nearestSafe(BlockPos c, int r) {
		BlockPos best = null;
		double bestScore = Double.MAX_VALUE;
		BlockPos.MutableBlockPos q = new BlockPos.MutableBlockPos();
		for (int dy = -3; dy <= 3; dy++) {
			for (int dx = -r; dx <= r; dx++) {
				for (int dz = -r; dz <= r; dz++) {
					q.set(c.getX() + dx, c.getY() + dy, c.getZ() + dz);
					if (!standable(q)) {
						continue;
					}
					double score = dx * dx + dz * dz + 2 * dy * dy + (nearHot(q) ? 64 : 0);
					if (score < bestScore) {
						bestScore = score;
						best = q.immutable();
					}
				}
			}
		}
		return best;
	}

	/** Feet and head in the open (nothing hot or wet), on something solid that isn't hot. */
	private boolean standable(BlockPos p) {
		BlockState below = level.getBlockState(p.below());
		return open(p) && open(p.above()) && below.getFluidState().isEmpty() && !hazard(below)
				&& below.isFaceSturdy(level, p.below(), net.minecraft.core.Direction.UP);
	}

	private boolean open(BlockPos p) {
		BlockState s = level.getBlockState(p);
		return s.getFluidState().isEmpty() && s.getCollisionShape(level, p).isEmpty() && !hazard(s);
	}

	/** Lava (or fire) beside it, at the feet or just under them. */
	private boolean nearHot(BlockPos p) {
		for (int dx = -1; dx <= 1; dx++) {
			for (int dz = -1; dz <= 1; dz++) {
				for (int dy = -1; dy <= 0; dy++) {
					BlockState s = level.getBlockState(p.offset(dx, dy, dz));
					if (s.getFluidState().is(net.minecraft.tags.FluidTags.LAVA) || hazard(s)) {
						return true;
					}
				}
			}
		}
		return false;
	}

	private static boolean hazard(BlockState s) {
		return s.is(net.minecraft.world.level.block.Blocks.LAVA) || s.is(net.minecraft.world.level.block.Blocks.FIRE)
				|| s.is(net.minecraft.world.level.block.Blocks.SOUL_FIRE) || s.is(net.minecraft.world.level.block.Blocks.MAGMA_BLOCK)
				|| s.is(net.minecraft.world.level.block.Blocks.CAMPFIRE) || s.is(net.minecraft.world.level.block.Blocks.SOUL_CAMPFIRE)
				|| s.is(net.minecraft.world.level.block.Blocks.CACTUS) || s.is(net.minecraft.world.level.block.Blocks.SWEET_BERRY_BUSH)
				|| s.is(net.minecraft.world.level.block.Blocks.POWDER_SNOW) || s.is(net.minecraft.world.level.block.Blocks.WITHER_ROSE)
				|| s.is(net.minecraft.world.level.block.Blocks.POINTED_DRIPSTONE);
	}

	/** The players still in the round. */
	List<ServerPlayer> alive() {
		List<ServerPlayer> out = new ArrayList<>();
		for (UUID id : playing) {
			ServerPlayer p = level.getServer().getPlayerList().getPlayer(id);
			if (p != null && p.level() == level && p.isAlive() && !p.isSpectator() && !AnotherChance.waiting(p)) {
				out.add(p);
			}
		}
		return out;
	}

	PlantedC4 bomb() {
		return bomb;
	}

	/** Has the round been won or lost? */
	private void decide(int now) {
		boolean none = alive().isEmpty();
		switch (objective) {
			case BOMB -> {
				if (phase == LIVE) {
					if (none) {
						end(false, ELIMINATED, now);
					} else if (now >= roundEnds) {
						end(false, TIME, now);
					}
				} else if (bomb != null) {
					if (bomb.outcome() == PlantedC4.EXPLODED) {
						end(true, BOMBED, now);
					} else if (bomb.outcome() == PlantedC4.DEFUSED || !bomb.isAlive()) {
						end(false, DEFUSED, now);
					}
				}
			}
			case RETAKE -> {
				if (bomb != null && bomb.outcome() == PlantedC4.DEFUSED) {
					end(true, DEFUSED, now);
				} else if (bomb == null || bomb.outcome() == PlantedC4.EXPLODED || !bomb.isAlive()) {
					end(false, BOMBED, now);
				} else if (none) {
					end(false, ELIMINATED, now);
				}
			}
			default -> {
				if (hostages.rescued) {
					end(true, RESCUED, now);
				} else if (none) {
					end(false, ELIMINATED, now);
				} else if (now >= roundEnds) {
					end(false, TIME, now);
				}
			}
		}
	}

	private void end(boolean won, int reason, int now) {
		phase = OVER;
		phaseEnds = now + RESTART_TICKS;
		hostages.end();
		if (won) {
			wins++;
			streak = Math.max(0, streak - 1);
		} else {
			losses++;
			streak = Math.min(MAX_LOSSES, streak + 1);
		}
		List<ServerPlayer> alive = alive();
		for (UUID id : playing) {
			ServerPlayer p = level.getServer().getPlayerList().getPlayer(id);
			if (p == null) {
				continue;
			}
			freeze(p, false);
			if (won) {
				switch (reason) {
					case BOMBED -> award(p, CASH_BOMB_WIN, "team income for detonating bomb");
					case DEFUSED -> award(p, CASH_DEFUSE_WIN, "team income for defusing the C4");
					default -> award(p, CASH_RESCUE_WIN, "team income for rescuing a hostage");
				}
			} else if (objective == BOMB && reason == TIME && alive.contains(p)) {
				award(p, 0, "penalty for running out of time"); // CS2: Terrorists alive when the clock runs out get nothing
			} else {
				award(p, CASH_LOSER + CASH_LOSER_STEP * (Math.max(1, streak) - 1), "team income for losing");
				if (objective == BOMB && plantedByPlayers) {
					award(p, CASH_PLANTED_LOST, "team income for planting the bomb");
				}
			}
		}
		save(level.getServer());
		boolean over = wins >= TO_WIN;
		var payload = new RetakesRoundEndPayload(won, won ? team : Teams.CT.equals(team) ? Teams.T : Teams.CT, reason, over);
		for (ServerPlayer p : players(level.getServer())) {
			send(p, payload);
		}
		CounterCraft.LOG.info("[countercraft] Minecraft Retakes: round {} {} (reason {}), {} - {}", wins + losses, won ? "won" : "lost", reason, wins, losses);
		changed = true;
	}

	private void next(MinecraftServer server, int now) {
		if (wins >= TO_WIN) {
			stageDone(server);
			return;
		}
		startRound(players(server), now);
	}

	/** The dimension's done: on to the next (from the loading screen), or after the last, the setup again. */
	private void stageDone(MinecraftServer server) {
		clearArea();
		for (ServerPlayer p : players(server)) {
			freeze(p, false);
			// (the dead come back when they respawn, respawned: reviving a dead player left them neither)
			if (p.isAlive() && (AnotherChance.waiting(p) || p.isSpectator())) {
				AnotherChance.revive(p);
			}
		}
		Retakes.Setup setup = server.overworld().getAttached(Retakes.SETUP);
		String score = wins + " - " + losses;
		if (stage + 1 >= Retakes.DIMENSIONS.size() || setup == null) {
			server.overworld().removeAttached(PROGRESS);
			server.overworld().removeAttached(Retakes.SETUP);
			say(server, "Minecraft Retakes: " + Retakes.dimName(level.dimension()) + " taken, " + score + ". The run is complete: pick the next one.");
		} else {
			server.overworld().setAttached(PROGRESS, new Progress(stage + 1, 0, 0, STARTING_LOSSES, 0, 0, false));
			say(server, "Minecraft Retakes: " + Retakes.dimName(level.dimension()) + " taken, " + score + ". Next: "
					+ Retakes.dimName(stageDim(setup, stage + 1)) + ".");
		}
		current = null;
	}

	private static void say(MinecraftServer server, String line) {
		CounterCraft.LOG.info("[countercraft] {}", line);
		for (ServerPlayer p : server.getPlayerList().getPlayers()) {
			p.sendSystemMessage(Component.literal(line).withColor(0xBFBFBF));
		}
	}

	private void broadcast(int now) {
		int left = switch (phase) {
			case FREEZE, OVER -> Math.max(0, phaseEnds - now);
			case LIVE -> Math.max(0, roundEnds - now);
			default -> -1;
		};
		var payload = new RetakesRoundPayload(List.of(phase, left, Math.max(0, buyEnds - now), wins + losses + (phase == OVER ? 0 : 1),
				wins, losses, TO_WIN, objective), team, level.dimension().identifier().toString(), poi.anchor, poi.spawn.feet());
		for (UUID id : playing) {
			ServerPlayer p = level.getServer().getPlayerList().getPlayer(id);
			if (p != null) {
				send(p, payload);
			}
		}
	}

	/** Money for {@code p}, in chat as CS2 puts it ("+$3500 team income for detonating bomb"). */
	void award(ServerPlayer p, int amount, String why) {
		if (amount != 0) {
			Economy.add(p, amount);
		}
		p.sendSystemMessage(Component.literal((amount < 0 ? "-$" + -amount : "+$" + amount) + " " + why).withColor(amount > 0 ? 0x6FB86F : 0xBFBFBF));
	}

	/** Team income: to everyone in the match. */
	void teamAward(int amount, String why) {
		for (UUID id : playing) {
			ServerPlayer p = level.getServer().getPlayerList().getPlayer(id);
			if (p != null) {
				award(p, amount, why);
			}
		}
	}

	private static void send(ServerPlayer p, CustomPacketPayload payload) {
		if (ServerPlayNetworking.canSend(p, payload.type())) {
			ServerPlayNetworking.send(p, payload);
		}
	}

	// ---------------------------------------------------------------- from the rest of the mod

	private static Match of(ServerPlayer p) {
		Match m = current;
		return m != null && m.playing.contains(p.getUUID()) ? m : null;
	}

	/** A player planted the bomb (PlantedC4.plant): the round's bomb now, $300 to them. */
	public static void planted(PlantedC4 bomb, ServerPlayer p) {
		Match m = of(p);
		if (m != null && m.phase == LIVE && m.objective == BOMB) {
			m.bomb = bomb;
			m.phase = PLANTED;
			m.plantedByPlayers = true;
			m.award(p, CASH_PLANT, "for planting the C4");
			m.changed = true;
		}
	}

	/** The bomb was defused by {@code by} (a player: $300; a mob: the round's lost, as {@link #decide} sees). */
	public static void defused(PlantedC4 bomb, Entity by) {
		if (by instanceof ServerPlayer p) {
			Match m = of(p);
			if (m != null && m.bomb == bomb) {
				m.award(p, CASH_DEFUSE, "for defusing the C4");
			}
		}
	}

	/** Terrorists don't defuse their own bomb (CS2). */
	public static boolean mayNotDefuse(ServerPlayer p) {
		return CounterCraft.retakes(p.level()) && Teams.T.equals(Teams.of(p));
	}

	/** In a Retakes world the C4 goes down at the bomb site only (CS2's notice otherwise). */
	public static boolean mayNotPlantHere(ServerPlayer p) {
		if (!CounterCraft.retakes(p.level())) {
			return false;
		}
		Match m = of(p);
		if (m != null && m.phase == LIVE && m.poi.inSite(p.position())) {
			return false;
		}
		p.sendSystemMessage(Component.literal("C4 must be planted at a bomb site"), true); // SFUI_Notice_C4_Plant_At_Bomb_Spot
		return true;
	}

	/** Buying in a Retakes world: only in the round's buy period (CS2's notice otherwise). */
	public static boolean refuseBuy(ServerPlayer p) {
		if (!CounterCraft.retakes(p.level()) || p.isCreative()) {
			return false;
		}
		Match m = of(p);
		int now = p.level().getServer().getTickCount();
		if (m != null && m.phase != OVER && m.phase != LOADING && now < m.buyEnds) {
			return false;
		}
		p.sendSystemMessage(Component.literal("The buy time has expired.").withColor(0xE05050), true);
		return true;
	}

	/** Counter-Terrorists can't pick up the bomb (CS2). */
	public static boolean mayNotTake(ServerPlayer p, ItemStack stack) {
		return stack.getItem() instanceof dev.countercraft.gun.C4Item && CounterCraft.retakes(p.level()) && Teams.CT.equals(Teams.of(p));
	}

	/** Terrorists can't buy a defuse kit (CS2). */
	public static boolean mayNotBuy(net.minecraft.world.entity.player.Player p, String team, String item) {
		return "item_defuser".equals(item) && Teams.T.equals(team) && p.level() instanceof ServerLevel l && CounterCraft.retakes(l);
	}

	/** One of a match's defenders: its kill awards are a player's (the weapon's), not a mob's bounty. */
	public static boolean defender(Entity e) {
		return e.entityTags().contains(Defenders.TAG);
	}

	/** {@code p} died in a match: they're out of the round (Another Chance's spectating), whoever's left. */
	public static boolean downOnDeath(ServerPlayer p) {
		Match m = of(p);
		if (m != null) {
			m.fell.put(p.getUUID(), p.position());
		}
		return m != null;
	}

	/**
	 * Back from a death: in freeze time, into the round; else out of it, spectating where they fell; when no match has
	 * them any more, back in play.
	 */
	public static void respawned(ServerPlayer p, ServerPlayer old) {
		Match m = of(p);
		if (m == null) {
			// the match they died in is over (the dimension's done, or the run): back in play, for what comes next
			AnotherChance.revive(p);
			return;
		}
		p.setGameMode(net.minecraft.world.level.GameType.SPECTATOR);
		// next tick (Minecraft's respawn has just put them at the world's spawn, maybe in another dimension)
		m.toWatch.add(p.getUUID());
	}

	/** Use (E) held on a hostage (C4ActionPayload.HOSTAGE). */
	public static void holdHostage(ServerPlayer p, int entity) {
		Match m = of(p);
		if (m != null && m.objective == HOSTAGE && (m.phase == LIVE) && m.level.getEntity(entity) instanceof Villager v) {
			m.hostages.hold(p, v, p.level().getServer().getTickCount());
		}
	}

	/**
	 * {@code p} takes no {@code source} damage now (HardcorePvpMixin): in freeze time, nothing; in the round's first
	 * {@link #GRACE_TICKS}, nothing from the world (lava, fire, falls, walls: no one did it). The void still kills.
	 */
	/** {@code p}'s match is in freeze time. */
	static boolean inFreeze(ServerPlayer p) {
		Match m = of(p);
		return m != null && m.phase == FREEZE;
	}

	public static boolean spared(ServerPlayer p, net.minecraft.world.damagesource.DamageSource source) {
		Match m = of(p);
		if (m == null || source.is(net.minecraft.tags.DamageTypeTags.BYPASSES_INVULNERABILITY)) {
			return false;
		}
		int now = p.level().getServer().getTickCount();
		return m.phase == FREEZE || m.protectedFromWorld(now) && source.getEntity() == null;
	}

	/** A hostage was hit by {@code p}: CS2's $30 (cash_player_damage_hostage). */
	public static void hostageHurt(ServerPlayer p) {
		Match m = of(p);
		if (m != null && m.phase != OVER) {
			m.award(p, -30, "penalty for wounding a hostage");
		}
	}
}
