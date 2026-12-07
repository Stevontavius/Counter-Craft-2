package dev.countercraft.bot;

import com.mojang.authlib.GameProfile;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import dev.countercraft.CounterCraft;
import dev.countercraft.gun.GunItem;
import dev.countercraft.team.CsInventory;
import dev.countercraft.team.Loadouts;
import dev.countercraft.team.TeamLock;
import dev.countercraft.team.Teams;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSetHeldSlotPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;

/**
 * Stationary test bots ({@code /bot}, operators): a T or CT player standing still, holding a weapon, as one of its
 * team's CS2 agents: the team's default, a random one or the one named (each client picks from its own asset pack, so
 * the server needn't know the agents; an unknown name falls back to a random one), with the team's default knife and
 * gloves. A dead bot
 * comes back at the same spot 3 s later (after its ragdoll fell), as the same agent.
 * <ul>
 * <li>{@code /bot add t|ct [agent] [weapon]}: a bot here, as the agent: its CS2 name, lower case with {@code _} for the
 * spaces ({@code number_k}, {@code lt_commander_ricksaw}; with its faction when two agents share a name:
 * {@code dragomir_sabre_footsoldier}; a near miss is taken as the closest one), or its model name (tm_professional_vari);
 * {@code default} or left out: the team's default agent; {@code random}: one of the team's at random. Holding the weapon:
 * a gun by its id or its CS2 name the same way ({@code ak47}, {@code m4a1-s}, {@code usp-s}, {@code desert_eagle}), or
 * knife (default: the team's starting pistol), or any Minecraft item (totem_of_undying, minecraft:shield...: held in the
 * Minecraft hotbar, CS mode off). A lone word that isn't an agent is the weapon. It's put 2 blocks in front of you,
 * facing you. Tab completes the agents and weapons. Leave out t / ct and it joins your team.</li>
 * <li>Its name: {@code [BOT] } and a first name from CS2's bot names (its botprofile.db), or one you give it after the
 * agent: {@code /bot add default[name="John Wick"] ak47} ({@code [BOT] John Wick}; quotes for a name with spaces).
 * Player names are 16 characters at most, so a longer one is cut; a name already taken gets a number.</li>
 * <li>{@code /bot remove}: all bots go. {@code /bot list}.</li>
 * </ul>
 * Bots leave nothing behind in the world's player data.
 */
public final class TestBots {
	private static final List<BotPlayer> BOTS = new ArrayList<>();
	private static final int RESPAWN_TICKS = 60;
	private static int counter;

	private TestBots() {
	}

	public static void register(CommandDispatcher<CommandSourceStack> d) {
		d.register(Commands.literal("bot")
				.requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
				.then(Commands.literal("add").executes(c -> add(c, null, ""))
						.then(Commands.argument("agent_and_weapon", StringArgumentType.greedyString()).suggests((c, b) -> suggest(b))
								.executes(c -> add(c, null, StringArgumentType.getString(c, "agent_and_weapon"))))
						.then(Commands.literal(Teams.T).executes(c -> add(c, Teams.T, ""))
								.then(Commands.argument("agent_and_weapon", StringArgumentType.greedyString()).suggests((c, b) -> suggest(b))
										.executes(c -> add(c, Teams.T, StringArgumentType.getString(c, "agent_and_weapon")))))
						.then(Commands.literal(Teams.CT).executes(c -> add(c, Teams.CT, ""))
								.then(Commands.argument("agent_and_weapon", StringArgumentType.greedyString()).suggests((c, b) -> suggest(b))
										.executes(c -> add(c, Teams.CT, StringArgumentType.getString(c, "agent_and_weapon"))))))
				.then(Commands.literal("remove").executes(c -> {
					int n = removeAll(c.getSource().getServer());
					c.getSource().sendSuccess(() -> Component.literal("Removed " + n + (n == 1 ? " bot" : " bots")), true);
					return n;
				}))
				.then(Commands.literal("list").executes(c -> {
					StringBuilder sb = new StringBuilder(BOTS.isEmpty() ? "No bots" : "Bots:");
					for (BotPlayer b : BOTS) {
						sb.append("\n  ").append(b.getGameProfile().name()).append(" (").append(b.team.toUpperCase()).append(", ")
								.append(b.weapon.isEmpty() ? "pistol" : b.weapon).append(b.isAlive() ? ")" : ", dead)");
					}
					c.getSource().sendSuccess(() -> Component.literal(sb.toString()), false);
					return BOTS.size();
				})));
	}

	/** The first word: an agent (default, random, a CS2 agent's name) or a weapon; after an agent, a weapon. */
	private static java.util.concurrent.CompletableFuture<com.mojang.brigadier.suggestion.Suggestions> suggest(
			com.mojang.brigadier.suggestion.SuggestionsBuilder b) {
		String r = b.getRemaining();
		int sp = r.indexOf(' ');
		if (sp >= 0) {
			return agentWord(r.substring(0, sp)) ? SharedSuggestionProvider.suggest(weapons(), b.createOffset(b.getStart() + sp + 1)) : b.buildFuture();
		}
		List<String> first = new ArrayList<>(List.of("default", "random"));
		first.addAll(agents().keySet());
		first.addAll(weapons());
		return SharedSuggestionProvider.suggest(first, b);
	}

	/** A CS2 agent: its name in CS2 ("Number K | The Professionals"), its model and its voice (vo/agents folder). */
	private record Agent(String name, String model, String voice) {
	}

	private static java.util.Map<String, Agent> agentAliases;

	/**
	 * CS2's agents by alias (assets/countercraft/bots/agents.json: every agent's name and model, from CS2's item list): the
	 * name before the faction ("number_k"), and the whole name with it ("number_k_the_professionals"); two agents with the
	 * same name ('Two Times' McCoy, Dragomir) only by the whole name.
	 */
	private static java.util.Map<String, Agent> agents() {
		if (agentAliases != null) {
			return agentAliases;
		}
		java.util.Map<String, Agent> out = new java.util.TreeMap<>();
		List<Agent> all = new ArrayList<>();
		try (var in = TestBots.class.getResourceAsStream("/assets/countercraft/bots/agents.json")) {
			for (var e : com.google.gson.JsonParser.parseReader(new java.io.InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8)).getAsJsonArray()) {
				var o = e.getAsJsonObject();
				all.add(new Agent(o.get("name").getAsString(), o.get("model").getAsString(), o.has("voice") ? o.get("voice").getAsString() : ""));
			}
		} catch (Exception e) {
			CounterCraft.LOG.warn("[countercraft] no agent names for /bot: {}", e.toString());
		}
		java.util.Map<String, Long> shared = all.stream().collect(java.util.stream.Collectors.groupingBy(a -> slug(shortName(a.name())),
				java.util.stream.Collectors.counting()));
		for (Agent a : all) {
			String s = slug(shortName(a.name()));
			if (shared.get(s) == 1) {
				out.put(s, a);
			}
			out.putIfAbsent(slug(a.name()), a);
		}
		agentAliases = out;
		return out;
	}

	/**
	 * The voice an agent model speaks with (everyone hears a bot's radio, yelps and falls in its agent's voice), or ""
	 * for the team's default agent's.
	 */
	private static String voiceOf(String model) {
		for (Agent a : agents().values()) {
			if (a.model().equals(model)) {
				return a.voice();
			}
		}
		return "";
	}

	/** One of the team's agents at random (the same for every client, voice and all), or "?" if the list isn't there. */
	private static String randomAgent(String team, UUID seed) {
		String prefix = Teams.CT.equals(team) ? "ctm_" : "tm_";
		List<String> models = agents().values().stream().map(Agent::model).filter(m -> m.startsWith(prefix)).distinct().sorted().toList();
		return models.isEmpty() ? "?" : models.get(new java.util.Random(seed.getMostSignificantBits() ^ seed.getLeastSignificantBits()).nextInt(models.size()));
	}

	private static String shortName(String name) {
		int bar = name.indexOf('|');
		return bar < 0 ? name : name.substring(0, bar);
	}

	/** A name as a command word: lower case, no apostrophes or dots, anything else between words a {@code _}. */
	private static String slug(String name) {
		return name.toLowerCase(java.util.Locale.ROOT).replaceAll("['.]", "").replaceAll("[^a-z0-9-]+", "_").replaceAll("^_+|_+$", "");
	}

	/**
	 * The agent an alias names: exactly, or (a typo) the one nearest it, within 2 letters, when only one is that near.
	 * Null if none.
	 */
	private static java.util.Map.Entry<String, Agent> findAgent(String word) {
		String w = word.toLowerCase(java.util.Locale.ROOT);
		Agent exact = agents().get(w);
		if (exact != null) {
			return java.util.Map.entry(w, exact);
		}
		java.util.Map.Entry<String, Agent> best = null;
		int bestD = 3;
		boolean tie = false;
		for (var e : agents().entrySet()) {
			int d = distance(w, e.getKey());
			if (d < bestD) {
				best = e;
				bestD = d;
				tie = false;
			} else if (d == bestD && best != null && !best.getValue().equals(e.getValue())) {
				tie = true;
			}
		}
		return tie ? null : best;
	}

	/** Edits (insert, delete, change a letter) from one word to another. */
	private static int distance(String a, String b) {
		int[] prev = new int[b.length() + 1];
		int[] cur = new int[b.length() + 1];
		for (int j = 0; j <= b.length(); j++) {
			prev[j] = j;
		}
		for (int i = 1; i <= a.length(); i++) {
			cur[0] = i;
			for (int j = 1; j <= b.length(); j++) {
				cur[j] = Math.min(Math.min(cur[j - 1], prev[j]) + 1, prev[j - 1] + (a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1));
			}
			int[] t = prev;
			prev = cur;
			cur = t;
		}
		return prev[b.length()];
	}

	/** Guns by their CS2 names ("m4a1-s", "m4a1_s", "m4a1s", "desert_eagle", "m4a4"), where that isn't another gun's id. */
	private static java.util.Map<String, String> gunAliases() {
		java.util.Map<String, String> out = new java.util.LinkedHashMap<>();
		for (var e : CounterCraft.GUNS.entrySet()) {
			String n = slug(e.getValue().spec().name());
			for (String v : List.of(n, n.replace('-', '_'), n.replace("-", ""))) {
				if (!CounterCraft.GUNS.containsKey(v)) {
					out.putIfAbsent(v, e.getKey());
				}
			}
		}
		return out;
	}

	private static List<String> weapons() {
		List<String> out = new ArrayList<>(CounterCraft.GUNS.keySet());
		out.addAll(gunAliases().keySet());
		out.add("knife");
		for (net.minecraft.resources.Identifier id : net.minecraft.core.registries.BuiltInRegistries.ITEM.keySet()) {
			if (!id.getNamespace().equals(CounterCraft.MOD_ID)) {
				out.add(id.toString());
			}
		}
		return out;
	}

	/** A CS weapon ("" the team's pistol, knife, a gun id; countercraft:ak47 counts as ak47). */
	private static boolean csWeapon(String weapon) {
		return weapon.isEmpty() || weapon.equals("knife") || CounterCraft.GUNS.containsKey(weapon);
	}

	/** A Minecraft item by its id (totem_of_undying or minecraft:totem_of_undying), or null. */
	private static net.minecraft.world.item.Item mcItem(String id) {
		net.minecraft.resources.Identifier key = net.minecraft.resources.Identifier.tryParse(id);
		return key == null ? null : net.minecraft.core.registries.BuiltInRegistries.ITEM.getOptional(key)
				.filter(i -> i != net.minecraft.world.item.Items.AIR).orElse(null);
	}

	/** A word naming an agent: a CS2 agent model (tm_..., ctm_...), "default" or "random". */
	private static boolean agentWord(String w) {
		String l = w.toLowerCase(java.util.Locale.ROOT);
		if (l.startsWith("tm_") || l.startsWith("ctm_") || l.equals("default") || l.equals("random") || agents().containsKey(l)) {
			return true;
		}
		// a near miss of an agent's name, unless it's a weapon or item ("/bot add t awp")
		boolean weapon = csWeapon(l) || gunAliases().containsKey(l) || mcItem(l) != null;
		return !weapon && findAgent(l) != null;
	}

	/** {@code <agent>[name="John Wick"]} (or {@code [name=John]}): the agent word, its name, and the rest. */
	private static final java.util.regex.Pattern NAMED = java.util.regex.Pattern.compile("^(\\S*?)\\[name=(?:\"([^\"]*)\"|([^\\]\\s]*))\\](.*)$");

	private static int add(CommandContext<CommandSourceStack> c, String team, String weapon) throws CommandSyntaxException {
		ServerPlayer me = c.getSource().getPlayerOrException();
		if (team == null) {
			team = Teams.CT.equals(Teams.of(me)) ? Teams.CT : Teams.T; // your team (T if you've none)
		}
		String named = null;
		if (weapon.contains("[name=")) {
			java.util.regex.Matcher m = NAMED.matcher(weapon.trim());
			if (!m.matches()) {
				c.getSource().sendFailure(Component.literal("Name a bot like: /bot add default[name=\"John Wick\"] ak47"));
				return 0;
			}
			named = m.group(2) != null ? m.group(2) : m.group(3);
			String agentWord = m.group(1).isEmpty() ? "default" : m.group(1);
			weapon = agentWord + m.group(4);
		}
		// "[agent] [weapon]": an agent is its CS2 name (number_k), a model name (tm_..., ctm_...), "default" or "random"; a
		// lone other word is the weapon
		String[] words = weapon.trim().isEmpty() ? new String[0] : weapon.trim().split("\\s+", 2);
		String agent = "";
		String agentName = null;
		String corrected = null;
		if (words.length > 0 && agentWord(words[0])) {
			String w = words[0].toLowerCase(java.util.Locale.ROOT);
			weapon = words.length > 1 ? words[1].trim() : "";
			if (w.equals("random")) {
				agent = "?";
			} else if (w.startsWith("tm_") || w.startsWith("ctm_")) {
				agent = w;
			} else if (!w.equals("default")) {
				var found = findAgent(w);
				agent = found.getValue().model();
				agentName = shortName(found.getValue().name()).trim();
				corrected = found.getKey().equals(w) ? null : found.getKey();
			}
		} else if (words.length > 1) {
			String w = words[0].toLowerCase(java.util.Locale.ROOT);
			List<String> could = agents().keySet().stream().filter(k -> k.startsWith(w + "_")).toList();
			c.getSource().sendFailure(Component.literal(could.isEmpty() ? "Unknown agent " + words[0] + " (Tab lists them)"
					: words[0] + " could be " + String.join(" or ", could)));
			return 0;
		} else {
			weapon = words.length > 0 ? words[0] : "";
		}
		weapon = weapon.toLowerCase(java.util.Locale.ROOT);
		weapon = weapon.startsWith(CounterCraft.MOD_ID + ":") ? weapon.substring(CounterCraft.MOD_ID.length() + 1) : weapon;
		weapon = gunAliases().getOrDefault(weapon, weapon);
		if (!csWeapon(weapon) && mcItem(weapon) == null) {
			c.getSource().sendFailure(Component.literal("Unknown weapon or item " + weapon));
			return 0;
		}
		// 2 blocks ahead on the ground plane, turned to face you
		Vec3 look = Vec3.directionFromRotation(0f, me.getYRot());
		Vec3 at = me.position().add(look.scale(2.0));
		float yaw = me.getYRot() + 180f;
		String name = botName(c.getSource().getServer(), named);
		UUID id = UUID.randomUUID();
		if (agent.equals("?")) {
			agent = randomAgent(team, id);
			String picked = agent;
			agentName = agents().values().stream().filter(x -> x.model().equals(picked)).findFirst().map(x -> shortName(x.name()).trim() + " (random)")
					.orElse(null);
		}
		BotPlayer bot = spawn(c.getSource().getServer(), me.level(), team, weapon, at, yaw, name, id, agent);
		String shownAs = agentName;
		String as = shownAs != null ? " as " + shownAs : agent.startsWith("?") ? " as a random agent" : "";
		String holding = weapon.isEmpty() ? "" : " holding the " + (CounterCraft.GUNS.containsKey(weapon) ? CounterCraft.GUNS.get(weapon).spec().name()
				: weapon.equals("knife") ? "knife" : mcItem(weapon).getName(new ItemStack(mcItem(weapon))).getString());
		String note = corrected != null ? " (" + words[0] + " taken as " + corrected + ")" : "";
		String wanted = named == null ? null : BOT_TAG + named.trim();
		String cut = wanted == null ? "" : wanted.length() > NAME_MAX ? " (names are 16 characters at most)"
				: !name.equals(wanted) ? " (" + wanted + " was taken)" : "";
		String side = Teams.CT.equals(team) ? "CT" : "T";
		c.getSource().sendSuccess(() -> Component.literal("Added " + bot.getGameProfile().name() + " (" + side + ")" + as + holding + note + cut), true);
		return 1;
	}

	/** First names from CS2's bot profiles (botprofile.db), the people's names among them (not the callsigns). */
	private static final List<String> FIRST_NAMES = List.of("Adonis", "Akani", "Arno", "Ava", "Azul", "Bassey", "Clarence", "Colin", "Conleth", "Darryl",
			"Dashen", "Dayo", "Efe", "Feliz", "Ferris", "Francis", "Frank", "Gustov", "Han", "Harvey", "Hastings", "Hau", "Hobart", "Hogarth", "Imaru",
			"Irwin", "Jaques", "Kadeem", "Kao", "Kev", "Larry", "Luiro", "Mae", "Marlin", "Maru", "Maximus", "Mayer", "Miguel", "Niles", "Oli", "Opie",
			"Orin", "Orlo", "Rex", "Rezan", "Sal", "Sam", "Severn", "Telsen", "Tom", "Tony", "Ulric", "Ulysses", "Uri", "Waldo", "Walt", "Wesley",
			"Yanni", "York", "Yuri");
	private static final String BOT_TAG = "[BOT] ";
	/** Player names (what everyone's client gets) are 16 characters at most. */
	private static final int NAME_MAX = 16;

	/** "[BOT] " and the name given (cleaned, cut to fit), or a CS2 bot first name no one has; a number if it's taken. */
	private static String botName(MinecraftServer server, String given) {
		String base;
		if (given != null && !given.isBlank()) {
			String clean = given.replaceAll("[\\p{Cntrl}§\"]", "").trim().replaceAll("\\s+", " ");
			base = (BOT_TAG + clean).substring(0, Math.min(NAME_MAX, BOT_TAG.length() + clean.length())).trim();
		} else {
			List<String> names = new ArrayList<>(FIRST_NAMES);
			java.util.Collections.shuffle(names);
			base = BOT_TAG + names.get(0);
			for (String n : names) {
				if (server.getPlayerList().getPlayerByName(BOT_TAG + n) == null) {
					base = BOT_TAG + n;
					break;
				}
			}
		}
		String name = base;
		for (int i = 2; server.getPlayerList().getPlayerByName(name) != null; i++) {
			String num = " " + i;
			name = base.substring(0, Math.min(base.length(), NAME_MAX - num.length())).trim() + num;
		}
		return name;
	}

	private static BotPlayer spawn(MinecraftServer server, net.minecraft.server.level.ServerLevel level, String team, String weapon, Vec3 at, float yaw, String name, UUID id,
			String agent) {
		if (name == null) {
			name = (Teams.CT.equals(team) ? "Bot_CT" : "Bot_T") + (++counter);
		}
		GameProfile profile = new GameProfile(id, name);
		BotPlayer bot = new BotPlayer(server, level, profile, team, weapon, at, yaw, agent);
		bot.snapTo(at.x, at.y, at.z, yaw, 0f);
		server.getPlayerList().placeNewPlayer(new BotConnection(), bot, new CommonListenerCookie(profile, 0, ClientInformation.createDefault(), false));
		bot.snapTo(at.x, at.y, at.z, yaw, 0f);
		bot.setGameMode(net.minecraft.world.level.GameType.SURVIVAL);
		TeamLock.choose(bot, team); // also releases a Counter-Craft first-spawn hold
		// its agent, for clients to resolve (empty: the team's default; "?" + a seed: one of the team's at random, the same
		// on every client)
		var side = new dev.countercraft.team.Cosmetics.Side(java.util.Map.of(), "", 0, "", 0,
				agent.equals("?") ? "?" + Integer.toHexString(id.hashCode()) : agent, voiceOf(agent));
		bot.setAttached(dev.countercraft.team.Cosmetics.LOADOUT, new dev.countercraft.team.Cosmetics.Loadout(side, side));
		equip(bot, weapon);
		BOTS.add(bot);
		return bot;
	}

	/** CS mode, holding the weapon (default: the team's starting pistol); a Minecraft item: in the hotbar, CS mode off. */
	private static void equip(BotPlayer bot, String weapon) {
		if (!csWeapon(weapon)) {
			if (CsInventory.active(bot)) {
				CsInventory.toggle(bot);
			}
			net.minecraft.world.item.Item item = mcItem(weapon);
			bot.getInventory().setItem(0, item == null ? ItemStack.EMPTY : new ItemStack(item));
			bot.getInventory().setSelectedSlot(0);
			bot.connection.send(new ClientboundSetHeldSlotPacket(0));
			return;
		}
		if (!CsInventory.active(bot)) {
			CsInventory.toggle(bot);
		}
		int slot = CsInventory.KNIFE;
		if (!weapon.equals("knife")) {
			GunItem gun = weapon.isEmpty() ? CounterCraft.GUNS.get(Loadouts.modId(Loadouts.defaults(bot.team).get("secondary0"))) : CounterCraft.GUNS.get(weapon);
			if (gun != null) {
				ItemStack stack = new ItemStack(gun);
				CsInventory.give(bot, stack);
				slot = CsInventory.slotFor(stack);
			}
		}
		bot.getInventory().setSelectedSlot(slot);
		bot.connection.send(new ClientboundSetHeldSlotPacket(slot));
	}

	/** Every server tick: dead bots come back after their ragdoll fell; in hardcore they're gone for good. */
	public static void tick(MinecraftServer server) {
		for (BotPlayer b : new ArrayList<>(BOTS)) {
			if (b.isRemoved() && !b.isDeadOrDying()) {
				BOTS.remove(b); // kicked some other way
			} else if (b.isDeadOrDying() && ++b.deathWait >= RESPAWN_TICKS) {
				BOTS.remove(b);
				remove(server, b);
				if (!b.level().getLevelData().isHardcore()) {
					// the same player id: clients clear its ragdoll once that player is alive again
					spawn(server, b.level(), b.team, b.weapon, b.home, b.yaw, b.getGameProfile().name(), b.getUUID(), b.agent);
				}
			}
		}
	}

	private static void remove(MinecraftServer server, BotPlayer b) {
		// the normal disconnect: every per-player state on the server is dropped, as for a player who leaves
		b.connection.onDisconnect(new net.minecraft.network.DisconnectionDetails(Component.literal("Bot removed")));
		UUID id = b.getUUID();
		// nothing of the bot stays in the world's player files
		for (Path p : new Path[] {
				server.getWorldPath(LevelResource.PLAYER_DATA_DIR).resolve(id + ".dat"),
				server.getWorldPath(LevelResource.PLAYER_DATA_DIR).resolve(id + ".dat_old"),
				server.getWorldPath(LevelResource.PLAYER_ADVANCEMENTS_DIR).resolve(id + ".json"),
				server.getWorldPath(LevelResource.PLAYER_STATS_DIR).resolve(id + ".json")}) {
			try {
				Files.deleteIfExists(p);
			} catch (Exception e) {
				CounterCraft.LOG.debug("[countercraft] bot file {} not removed: {}", p, e.toString());
			}
		}
	}

	public static int removeAll(MinecraftServer server) {
		int n = BOTS.size();
		for (BotPlayer b : new ArrayList<>(BOTS)) {
			remove(server, b);
		}
		BOTS.clear();
		return n;
	}

	public static boolean isBot(ServerPlayer p) {
		return p instanceof BotPlayer;
	}
}
