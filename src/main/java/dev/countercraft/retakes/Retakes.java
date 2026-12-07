package dev.countercraft.retakes;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import dev.countercraft.CounterCraft;
import dev.countercraft.net.RetakesIntroPayload;
import dev.countercraft.net.RetakesSetupPayload;
import dev.countercraft.net.RetakesVotePayload;
import dev.countercraft.team.Teams;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.fabric.api.attachment.v1.AttachmentRegistry;
import net.fabricmc.fabric.api.attachment.v1.AttachmentType;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.gamerules.GameRule;
import net.minecraft.world.level.gamerules.GameRuleCategory;
import net.minecraft.world.phys.Vec3;

/**
 * Minecraft Retakes' run: its setup and its team intros; the rounds are {@link Match}'s.
 *
 * <p>Setup: when the world's first players come in, they pick (single player) or vote (multiplayer, {@link #VOTE_SECONDS}
 * at most; the majority wins, a tie goes to the choice voted first) the team for each of Minecraft's dimensions and the
 * one the run starts in. Everyone plays the same side in a dimension. Once the setup's over, teams can't be changed
 * (TeamLock refuses), and nobody joining later gets a say. After the run's last dimension, it's set up again.</p>
 *
 * <p>Team intro, as CS2's (teamintromenu): at the start of each dimension's match the team is lined up at its spawn and
 * the camera shows them for {@link #INTRO_SECONDS}: the team's logo, "The Nether", "Playing as Terrorists", each
 * agent's name. While held for the setup, the loading or the intro, a player can't move or be hurt ({@link #held}).</p>
 *
 * <p>The setup lives with the overworld's data, so it lasts with the world.</p>
 */
public final class Retakes {
	/** Whether a Minecraft Retakes world's End has its Ender Dragon (off by default: the fight starts won). */
	public static final GameRule<Boolean> DRAGON = net.fabricmc.fabric.api.gamerule.v1.GameRuleBuilder.forBoolean(false)
			.category(GameRuleCategory.MISC).buildAndRegister(CounterCraft.id("retakes_dragon"));
	/** Minecraft's dimensions, in the setup's order. */
	public static final List<ResourceKey<Level>> DIMENSIONS = List.of(Level.OVERWORLD, Level.NETHER, Level.END);

	/** The world's setup: each dimension's team (in {@link #DIMENSIONS}' order) and the one the run starts in. */
	public record Setup(List<String> teams, int start) {
		static final Codec<Setup> CODEC = RecordCodecBuilder.create(i -> i.group(
				Codec.STRING.listOf().fieldOf("teams").forGetter(Setup::teams),
				Codec.INT.fieldOf("start").forGetter(Setup::start)).apply(i, Setup::new));

		/** The team in this dimension (another mod's: the start's). */
		public String team(ResourceKey<Level> dim) {
			int i = DIMENSIONS.indexOf(dim);
			return teams.get(i < 0 ? start : i);
		}
	}

	public static final AttachmentType<Setup> SETUP = AttachmentRegistry.<Setup>builder().persistent(Setup.CODEC)
			.buildAndRegister(CounterCraft.id("retakes_setup"));

	/** The vote's time limit (multiplayer; our choice). */
	public static final int VOTE_SECONDS = 30;
	/** How long the camera shows the team: CS2's mp_team_intro_time (6.5 s, its default as we know it; not measured). */
	public static final float INTRO_SECONDS = 6.5f;
	/** Then CS2 fades to black (0.5 s) and holds it (0.5 s): the view comes back to the players meanwhile. */
	private static final int INTRO_TICKS = Math.round((INTRO_SECONDS + 1f) * 20);
	/**
	 * CS2's lineup (its CT team intro editor model, relative to the camera; metres = blocks): each agent's offset across
	 * the view and toward the camera from the lineup's middle, middle first, then left, right, far left, far right.
	 */
	private static final float[][] SLOTS = {{0.02f, 0.07f}, {-0.86f, -0.01f}, {0.66f, -0.31f}, {-1.75f, -0.01f}, {1.42f, 0.27f}};
	/** The camera: this far in front of the lineup's middle (closing in from the first to the second), this high. */
	private static final float CAMERA_FROM = 2.9f;
	private static final float CAMERA_TO = 2.45f;
	private static final float CAMERA_HEIGHT = 1.35f;
	/**
	 * It looks at the lineup's middle this high, a little above the camera (by eye): the agents stand in the lower part of
	 * the view, whole, with their names under the header.
	 */
	private static final float LOOK_HEIGHT = 1.5f;

	/** Where a player is kept while held, and the intro they're in (null: the setup or the loading). */
	private static final class Hold {
		ServerLevel level;
		Vec3 at;
		float yRot;
		float xRot;
		Intro intro;
	}

	/** A match's team intro, playing. */
	private static final class Intro {
		final List<UUID> players = new ArrayList<>();
		int endsAt;
	}

	private static final class Vote {
		final String[] teams = new String[DIMENSIONS.size()];
		final int[] teamAt = new int[DIMENSIONS.size()];
		int start = -1;
		int startAt;
		boolean ready;
	}

	private static final Map<UUID, Hold> HELD = new HashMap<>();
	private static final List<Intro> RUNNING = new ArrayList<>();
	private static final Map<UUID, Vote> VOTES = new LinkedHashMap<>();
	private static int voteEnds = -1;
	private static boolean voteChanged;

	private Retakes() {
	}

	public static void init() {
		Match.init();
		net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents.END_SERVER_TICK.register(Retakes::tick);
		net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents.SERVER_STOPPED.register(s -> {
			HELD.clear();
			RUNNING.clear();
			VOTES.clear();
			voteEnds = -1;
			Match.stop();
		});
	}

	/** Held out of play (the setup, the loading, the intro): kept in place and unhurt. */
	public static boolean held(ServerPlayer p) {
		return HELD.containsKey(p.getUUID());
	}

	/** Teams are the setup's in a Minecraft Retakes world: nobody picks their own. */
	public static boolean teamsLocked(ServerPlayer p) {
		return CounterCraft.retakes(p.level().getServer().overworld());
	}

	public static void leave(ServerPlayer p) {
		HELD.remove(p.getUUID());
		VOTES.remove(p.getUUID());
		voteChanged = true;
		for (Intro in : RUNNING) {
			in.players.remove(p.getUUID());
		}
	}

	private static boolean voting(MinecraftServer server) {
		return server.isDedicatedServer() || server.isPublished();
	}

	private static void send(ServerPlayer p, CustomPacketPayload payload) {
		if (p != null && ServerPlayNetworking.canSend(p, payload.type())) {
			ServerPlayNetworking.send(p, payload);
		}
	}

	private static void tick(MinecraftServer server) {
		if (!CounterCraft.retakes(server.overworld())) {
			HELD.clear();
			RUNNING.clear();
			VOTES.clear();
			return;
		}
		Setup setup = server.overworld().getAttached(SETUP);
		int now = server.getTickCount();
		for (ServerPlayer p : server.getPlayerList().getPlayers()) {
			if (dev.countercraft.bot.TestBots.isBot(p)) {
				continue; // test bots stay out of it (no say, no intros)
			}
			Hold h = HELD.get(p.getUUID());
			if (h != null) {
				keep(p, h);
			} else if (setup == null && p.isAlive() && !p.isSpectator()) {
				hold(p);
				VOTES.put(p.getUUID(), new Vote());
				voteChanged = true;
			}
		}
		if (setup == null) {
			tickVote(server, now);
		} else {
			Match.tick(server, setup, now);
		}
		for (Intro in : new ArrayList<>(RUNNING)) {
			in.players.removeIf(id -> server.getPlayerList().getPlayer(id) == null);
			if (in.players.isEmpty() || now >= in.endsAt) {
				finish(server, in);
			}
		}
	}

	/** Hold {@code p} where they are (the setup, a match's loading). */
	static void hold(ServerPlayer p) {
		hold(p, null);
	}

	private static Hold hold(ServerPlayer p, Intro intro) {
		Hold h = HELD.computeIfAbsent(p.getUUID(), u -> new Hold());
		h.level = p.level();
		h.at = p.position();
		h.yRot = p.getYRot();
		h.xRot = p.getXRot();
		h.intro = intro;
		return h;
	}

	/** Let go of {@code p} (a match picked up after a restart starts without its intro). */
	static void release(ServerPlayer p) {
		HELD.remove(p.getUUID());
	}

	/** A held player stays where they're held. */
	private static void keep(ServerPlayer p, Hold h) {
		p.setDeltaMovement(Vec3.ZERO);
		p.resetFallDistance();
		if (p.level() != h.level || p.position().distanceToSqr(h.at) > 0.01) {
			p.teleportTo(h.level, h.at.x, h.at.y, h.at.z, Set.of(), h.yRot, h.xRot, false);
		}
	}

	// ------------------------------------------------------------------ setup

	/** A player's picks from the setup screen. */
	public static void vote(ServerPlayer p, RetakesVotePayload v) {
		Vote vote = VOTES.get(p.getUUID());
		if (vote == null || v.teams().size() != DIMENSIONS.size()) {
			return;
		}
		int now = p.level().getServer().getTickCount();
		for (int d = 0; d < DIMENSIONS.size(); d++) {
			String t = v.teams().get(d);
			String team = Teams.T.equals(t) || Teams.CT.equals(t) ? t : null;
			if (!java.util.Objects.equals(team, vote.teams[d])) {
				vote.teams[d] = team;
				vote.teamAt[d] = now;
			}
		}
		int start = v.start() >= 0 && v.start() < DIMENSIONS.size() ? v.start() : -1;
		if (start != vote.start) {
			vote.start = start;
			vote.startAt = now;
		}
		vote.ready = v.ready();
		voteChanged = true;
	}

	private static void tickVote(MinecraftServer server, int now) {
		VOTES.keySet().removeIf(id -> server.getPlayerList().getPlayer(id) == null);
		if (VOTES.isEmpty()) {
			voteEnds = -1;
			return;
		}
		boolean vote = voting(server);
		if (vote && voteEnds < 0) {
			voteEnds = now + VOTE_SECONDS * 20;
		}
		if (VOTES.values().stream().allMatch(v -> v.ready) || vote && now >= voteEnds) {
			finishSetup(server, now);
			return;
		}
		if (voteChanged || now % 20 == 0) {
			voteChanged = false;
			List<Integer> tally = new ArrayList<>();
			for (int d = 0; d < DIMENSIONS.size(); d++) {
				int dim = d;
				tally.add((int) VOTES.values().stream().filter(v -> Teams.T.equals(v.teams[dim])).count());
				tally.add((int) VOTES.values().stream().filter(v -> Teams.CT.equals(v.teams[dim])).count());
			}
			for (int d = 0; d < DIMENSIONS.size(); d++) {
				int dim = d;
				tally.add((int) VOTES.values().stream().filter(v -> v.start == dim).count());
			}
			int ready = (int) VOTES.values().stream().filter(v -> v.ready).count();
			var payload = new RetakesSetupPayload(vote, vote ? Math.max(0, (voteEnds - now + 19) / 20) : -1, tally, ready, VOTES.size());
			for (UUID id : VOTES.keySet()) {
				ServerPlayer p = server.getPlayerList().getPlayer(id);
				if (p != null) {
					send(p, payload);
				}
			}
		}
	}

	/** The most votes wins; a tie goes to whichever was voted for first; no votes: the first choice. */
	private static int winner(int choices, java.util.function.ToIntFunction<Vote> pick, java.util.function.ToIntFunction<Vote> at) {
		int[] count = new int[choices];
		int[] first = new int[choices];
		java.util.Arrays.fill(first, Integer.MAX_VALUE);
		for (Vote v : VOTES.values()) {
			int c = pick.applyAsInt(v);
			if (c >= 0) {
				count[c]++;
				first[c] = Math.min(first[c], at.applyAsInt(v));
			}
		}
		int best = 0;
		for (int c = 1; c < choices; c++) {
			if (count[c] > count[best] || count[c] == count[best] && first[c] < first[best]) {
				best = c;
			}
		}
		return best;
	}

	private static void finishSetup(MinecraftServer server, int now) {
		List<String> teams = new ArrayList<>();
		for (int d = 0; d < DIMENSIONS.size(); d++) {
			int dim = d;
			teams.add(winner(2, v -> v.teams[dim] == null ? -1 : Teams.CT.equals(v.teams[dim]) ? 1 : 0, v -> v.teamAt[dim]) == 1 ? Teams.CT : Teams.T);
		}
		int start = winner(DIMENSIONS.size(), v -> v.start, v -> v.startAt);
		Setup setup = new Setup(teams, start);
		server.overworld().setAttached(SETUP, setup);
		StringBuilder said = new StringBuilder("Minecraft Retakes: ");
		for (int d = 0; d < DIMENSIONS.size(); d++) {
			said.append(d == 0 ? "" : ", ").append(dimName(DIMENSIONS.get(d))).append(" ").append(teamName(teams.get(d)));
		}
		said.append(". The run starts in ").append(dimName(DIMENSIONS.get(start))).append(".");
		CounterCraft.LOG.info("[countercraft] {}", said);
		List<ServerPlayer> group = new ArrayList<>();
		for (UUID id : VOTES.keySet()) {
			ServerPlayer p = server.getPlayerList().getPlayer(id);
			if (p != null) {
				p.sendSystemMessage(Component.literal(said.toString()).withColor(0xBFBFBF));
				group.add(p);
			}
		}
		VOTES.clear();
		voteEnds = -1;
		for (ServerPlayer p : group) {
			hold(p); // (the match's loading keeps them)
		}
	}

	public static String dimName(ResourceKey<Level> dim) {
		return dim == Level.NETHER ? "The Nether" : dim == Level.END ? "The End" : "The Overworld";
	}

	public static String teamName(String team) {
		return Teams.CT.equals(team) ? "Counter-Terrorists" : "Terrorists";
	}

	// ------------------------------------------------------------------ intros

	/**
	 * Where the {@code i}th player stands at a team's spawn: CS2's lineup's places, then rows behind it. The intro shows
	 * them there; each round starts there.
	 */
	static Vec3 slot(LineupSpot.Spot spot, int i) {
		Vec3 middle = Vec3.atBottomCenterOf(spot.feet());
		Vec3 toward = new Vec3(spot.fx(), 0, spot.fz());
		Vec3 across = new Vec3(-spot.fz(), 0, spot.fx());
		float[] s = SLOTS[i % SLOTS.length];
		return middle.add(across.scale(s[0])).add(toward.scale(s[1] - 1.5 * (i / SLOTS.length)));
	}

	/** The team intro, at the start of a dimension's match: the players (already at their places, facing the camera) and the camera. */
	static void intro(ServerLevel level, LineupSpot.Spot spot, List<ServerPlayer> players, int now) {
		Intro in = new Intro();
		Vec3 middle = Vec3.atBottomCenterOf(spot.feet());
		Vec3 toward = new Vec3(spot.fx(), 0, spot.fz());
		Vec3 across = new Vec3(-spot.fz(), 0, spot.fx());
		Vec3 up = new Vec3(0, CAMERA_HEIGHT, 0);
		Vec3 from = middle.add(toward.scale(CAMERA_FROM)).add(across.scale(0.3)).add(up);
		Vec3 to = middle.add(toward.scale(CAMERA_TO)).add(up);
		Vec3 look = middle.add(0, LOOK_HEIGHT, 0);
		List<Integer> lineup = new ArrayList<>();
		List<Integer> colors = new ArrayList<>();
		List<ServerPlayer> everyone = level.getServer().getPlayerList().getPlayers();
		for (int i = 0; i < players.size(); i++) {
			ServerPlayer p = players.get(i);
			// where the match put them (its places, checked to be safe to stand in: Match.safe); the first five are named
			Vec3 at = p.position();
			if (i < SLOTS.length) {
				lineup.add(p.getId());
				colors.add(Math.max(0, everyone.indexOf(p)) % 5); // the pings' colour slot
			}
			Vec3 face = to.subtract(at);
			float yaw = (float) Math.toDegrees(Math.atan2(-face.x, face.z));
			p.teleportTo(level, at.x, at.y, at.z, Set.of(), yaw, 0f, true);
			in.players.add(p.getUUID());
			Hold h = hold(p, in);
			h.yRot = yaw;
			h.xRot = 0f;
		}
		String team = players.isEmpty() ? Teams.T : Teams.of(players.getFirst());
		var payload = new RetakesIntroPayload(level.dimension().identifier().toString(), team, from, to, look, lineup, colors);
		players.forEach(p -> send(p, payload));
		in.endsAt = now + INTRO_TICKS;
		RUNNING.add(in);
	}

	private static void finish(MinecraftServer server, Intro in) {
		List<ServerPlayer> back = new ArrayList<>();
		for (UUID id : in.players) {
			HELD.remove(id);
			ServerPlayer p = server.getPlayerList().getPlayer(id);
			if (p != null) {
				back.add(p);
			}
		}
		RUNNING.remove(in);
		Match.introDone(back);
	}
}
