package dev.countercraft;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import dev.countercraft.net.CvarsPayload;
import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;

/**
 * Server-side CS2 cvars, per world: set with commands of the same name (operators) and saved in the world folder
 * (countercraft-cvars.properties), so every world / server keeps its own and a new world starts at CS2's defaults.
 * <ul>
 * <li>{@code sv_infinite_ammo} (alias {@code sv_infiniteammo}): 0 normal (CS2 default), 1 the magazine never empties,
 * 2 infinite reserve ammo (still reload).</li>
 * <li>{@code sv_infinite_grenades}: 1 = thrown grenades stay in the inventory.</li>
 * <li>{@code mp_startmoney} / {@code mp_maxmoney}: CS2's economy (800 / 16000), survival and adventure only; creative
 * buys for free.</li>
 * <li>{@code sv_maxvelocity}: the speed cap of players and grenades (units/s, CS2 default 3500, up to 10000).</li>
 * <li>{@code sv_airaccelerate}: air control, CS2's 12 by default, up to 2000 (surf servers run 100 and more).</li>
 * <li>{@code sv_gravity} / {@code sv_jump_impulse}: players' gravity (units/s^2, 1096, up to 4000) and the speed a
 * jump leaves the ground with (units/s, 343.07, up to 2000): a snappier arc than CS2's by default, 1.33 blocks up and
 * down in 0.62 s ({@link dev.countercraft.movement.CsMove#PLAYER_GRAVITY}); 800 and 301.99338 are CS2's (1.41 blocks over 0.8 s).
 * Fall damage stays CS2's for a given height. Grenades, dropped weapons and ragdolls keep CS2's gravity.</li>
 * <li>{@code sv_staminamax}, {@code sv_staminajumpcost}, {@code sv_staminalandcost}: CS2's stamina, the weaker jump
 * right after a jump or a landing and the slow-down on landing (CS2 defaults 80, 0.08, 0.05; costs of 0 turn it off, as bhop servers do; see
 * {@link dev.countercraft.movement.CsMove#stamina}).</li>
 * <li>{@code sv_autobunnyhopping} / {@code sv_enablebunnyhopping}: CS2's bunny hop cvars (0 / 0 as CS2): holding jump keeps
 * hopping; a jump may carry more than 1.1x max speed. The server's, not each player's, so nobody lifts the cap alone.</li>
 * <li>{@code mp_teamkill_ban} / {@code mp_teamdamage_ban}: Counter-Craft's permanent server ban after 5 team kills / 500
 * team damage (0: off; {@link dev.countercraft.team.FriendlyFire}).</li>
 * <li>{@code sv_grenade_mob_damage} / {@code sv_inferno_mob_damage}: Counter-Craft's grenade damage against mobs, x CS2's
 * (2.5 / 1.5; players always take CS2's own).</li>
 * <li>{@code sv_teamflash}: how hard a teammate's flashbang flashes you, 0-1 (0.5; 1 as CS2). Your own always fully.</li>
 * <li>{@code sv_wartime_discount}: % off grenades while a raid is on where you stand (25; 0 off).</li>
 * <li>{@code sv_antigrief}: Counter-Craft's anti-grief (1): a player who zeuses another player in the water is kicked
 * (not banned) and the other takes no damage. Never in singleplayer, for the host or operators.</li>
 * <li>{@code sv_c4_crater}: a C4 going off in survival or hardcore blows a crater (1; 0: the ground is left).</li>
 * </ul>
 * Every cvar also takes {@code reset} (back to its CS2 default). Most take whole numbers; the stamina ones decimals too.
 * {@code /bypass_limits true} lifts the maximum of the movement cvars (sv_maxvelocity, sv_airaccelerate, sv_gravity,
 * sv_jump_impulse, the stamina ones;
 * their minimum stays), saved per world like them; {@code false} brings any value past a limit back to it.
 */
public final class ServerCvars {
	/**
	 * One cvar: CS2 default and range; whole numbers unless {@code decimal}. A {@code movement} cvar's maximum is lifted by
	 * {@code /bypass_limits true}.
	 */
	private record Cvar(String name, double dflt, double min, double max, boolean decimal, boolean movement) {
		String show(double v) {
			return decimal ? new java.math.BigDecimal(Double.toString(v)).stripTrailingZeros().toPlainString() : Long.toString(Math.round(v));
		}
	}

	private static final Map<String, Cvar> CVARS = new LinkedHashMap<>();
	private static final Map<String, Double> VALUES = new LinkedHashMap<>();

	static {
		add("sv_infinite_ammo", 0, 0, 2);
		add("sv_infinite_grenades", 0, 0, 1);
		add("mp_startmoney", 800, 0, 65535);
		add("mp_maxmoney", 16000, 0, 65535);
		add("sv_sellback_enabled", 1, 0, 1); // CS2's refunds (casual / competitive: 1)
		movement("sv_maxvelocity", 3500, 0, 10000, false);
		movement("sv_airaccelerate", 12, 0, 2000, false); // air control (surfing); CS2's default 12
		movement("sv_gravity", dev.countercraft.movement.CsMove.PLAYER_GRAVITY, 0, 4000, false); // players' gravity (u/s^2)
		movement("sv_jump_impulse", dev.countercraft.movement.CsMove.PLAYER_JUMP_IMPULSE, 0, 2000, true); // a jump's takeoff (u/s)
		movement("sv_staminamax", 80, 0, 100, true);
		movement("sv_staminajumpcost", 0.08, 0, 1, true);
		movement("sv_staminalandcost", 0.05, 0, 1, true);
		add("sv_autobunnyhopping", 0, 0, 1); // holding jump keeps hopping, each hop on the landing itself
		add("sv_enablebunnyhopping", 0, 0, 1); // a jump may carry more than 1.1x max speed (air strafing builds up)
		add("mp_teamkill_ban", 5, 0, 1000); // Counter-Craft's: team kills that ban a player from a server for good (0: off)
		add("mp_teamdamage_ban", 500, 0, 100000); // team damage (CS2 health) that does (0: off); see FriendlyFire
		// Counter-Craft's (CS2 has no mobs): grenades against mobs, team flashes, wartime prices
		decimal("sv_grenade_mob_damage", 2.5, 0, 10); // HE damage to mobs, x CS2's (players always take CS2's)
		decimal("sv_inferno_mob_damage", 1.5, 0, 10); // molotov / incendiary fire damage to mobs, x CS2's
		decimal("sv_teamflash", 0.5, 0, 1); // how hard a teammate's flashbang flashes you (1: as CS2; your own: always 1)
		add("sv_wartime_discount", 25, 0, 100); // % off grenades while a raid is on where you stand (0: off)
		add("sv_antigrief", 1, 0, 1); // zeusing a player in the water kicks the attacker; the victim takes nothing (0: off)
		add("sv_c4_crater", 1, 0, 1); // a survival C4 blows a crater (0: the ground is left as it is)
	}

	/** The cvar file's version (2 and 3: the jump's new defaults; see load). */
	private static final int CVARS_VERSION = 3;
	/** Version 2's sv_jump_impulse default (1.25 blocks), raised in 3. */
	private static final double JUMP_IMPULSE_V2 = 332.94;

	/** Mirrors of the values the hot paths read. */
	public static volatile int infiniteAmmo = 0;
	private static Path file;
	/** {@code /bypass_limits true}: the movement cvars go past their maximum (per world, saved with the cvars). */
	private static boolean bypass;

	private ServerCvars() {
	}

	/** cl_immune_to_flashbangs 1 (testing): these players don't go white. Per player, not saved. */
	private static final java.util.Set<java.util.UUID> FLASH_IMMUNE = java.util.concurrent.ConcurrentHashMap.newKeySet();

	public static boolean immuneToFlash(ServerPlayer p) {
		return FLASH_IMMUNE.contains(p.getUUID());
	}

	private static void add(String name, int dflt, int min, int max) {
		CVARS.put(name, new Cvar(name, dflt, min, max, false, false));
	}

	private static void decimal(String name, double dflt, double min, double max) {
		CVARS.put(name, new Cvar(name, dflt, min, max, true, false));
	}

	private static void movement(String name, double dflt, double min, double max, boolean decimal) {
		CVARS.put(name, new Cvar(name, dflt, min, max, decimal, true));
	}

	/** A cvar's maximum now: none for a movement cvar while the limits are bypassed. */
	private static double max(Cvar c) {
		return c.movement() && bypass ? Integer.MAX_VALUE : c.max();
	}

	/** A whole-number cvar's value. */
	public static int get(String name) {
		return (int) Math.round(value(name));
	}

	public static double value(String name) {
		Double v = VALUES.get(name);
		return v != null ? v : CVARS.get(name).dflt();
	}

	private static void set(String name, double value) {
		Cvar c = CVARS.get(name);
		double v = Math.max(c.min(), Math.min(max(c), value));
		VALUES.put(name, c.decimal() ? v : Math.round(v));
		mirror();
	}

	private static void mirror() {
		infiniteAmmo = get("sv_infinite_ammo");
		dev.countercraft.movement.CsMove.maxVelocity = get("sv_maxvelocity");
		dev.countercraft.movement.CsMove.airAccelerate = get("sv_airaccelerate");
		dev.countercraft.movement.CsMove.gravity = get("sv_gravity");
		dev.countercraft.movement.CsMove.jumpImpulse = value("sv_jump_impulse");
		dev.countercraft.movement.CsMove.stamina(value("sv_staminamax"), value("sv_staminajumpcost"), value("sv_staminalandcost"));
		dev.countercraft.movement.CsMove.autoBhop = get("sv_autobunnyhopping") != 0;
		dev.countercraft.movement.CsMove.enableBhop = get("sv_enablebunnyhopping") != 0;
	}

	/** World loaded: its cvars (CS2 defaults for a new world). */
	public static void load(MinecraftServer server) {
		VALUES.clear();
		bypass = false;
		mirror();
		file = server.getWorldPath(LevelResource.ROOT).resolve("countercraft-cvars.properties");
		if (!Files.exists(file)) {
			return;
		}
		Properties p = new Properties();
		try (Reader r = Files.newBufferedReader(file)) {
			p.load(r);
			bypass = Boolean.parseBoolean(p.getProperty("bypass_limits", "false").trim()); // first: the values may be past the limits
			// (files saved every cvar, the jump's at the then-default values, CS2's before version 2 and 332.94 in it: those
			// take the new defaults)
			int version = Integer.parseInt(p.getProperty("cvars_version", "1").trim());
			for (Cvar c : CVARS.values()) {
				String v = p.getProperty(c.name());
				if (v != null) {
					double d = Double.parseDouble(v.trim());
					if (version < 2 && (c.name().equals("sv_gravity") && d == dev.countercraft.movement.CsMove.GRAVITY
							|| c.name().equals("sv_jump_impulse") && d == dev.countercraft.movement.CsMove.JUMP_IMPULSE)
							|| version < 3 && c.name().equals("sv_jump_impulse") && d == JUMP_IMPULSE_V2) {
						continue;
					}
					set(c.name(), d);
				}
			}
		} catch (IOException | NumberFormatException e) {
			CounterCraft.LOG.warn("[countercraft] couldn't read {}: {}", file, e.toString());
		}
	}

	/** World closed: back to defaults (the next world loads its own). */
	public static void unload() {
		VALUES.clear();
		bypass = false;
		mirror();
		file = null;
	}

	private static void save() {
		if (file == null) {
			return;
		}
		Properties p = new Properties();
		p.setProperty("cvars_version", Integer.toString(CVARS_VERSION));
		p.setProperty("bypass_limits", Boolean.toString(bypass));
		for (Cvar c : CVARS.values()) {
			p.setProperty(c.name(), c.show(value(c.name())));
		}
		try (Writer w = Files.newBufferedWriter(file)) {
			p.store(w, "Counter-Craft 2 cvars for this world");
		} catch (IOException e) {
			CounterCraft.LOG.warn("[countercraft] couldn't save {}: {}", file, e.toString());
		}
	}

	/** True when a thrown grenade is kept (sv_infinite_grenades 1). */
	public static boolean keepGrenades() {
		return get("sv_infinite_grenades") != 0;
	}

	public static void send(ServerPlayer player) {
		if (ServerPlayNetworking.canSend(player, CvarsPayload.TYPE)) {
			ServerPlayNetworking.send(player, new CvarsPayload(infiniteAmmo, get("sv_maxvelocity"), get("sv_airaccelerate"),
					(float) value("sv_staminamax"), (float) value("sv_staminajumpcost"), (float) value("sv_staminalandcost"),
					get("sv_autobunnyhopping") != 0, get("sv_enablebunnyhopping") != 0, get("sv_gravity"), (float) value("sv_jump_impulse")));
		}
	}

	private static void broadcast(MinecraftServer server) {
		server.getPlayerList().getPlayers().forEach(ServerCvars::send);
	}

	public static void register(CommandDispatcher<CommandSourceStack> d) {
		for (Cvar c : CVARS.values()) {
			literal(d, c.name(), c);
		}
		literal(d, "sv_infiniteammo", CVARS.get("sv_infinite_ammo")); // the spelling without the underscore
		d.register(Commands.literal("bypass_limits")
				.requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
				.executes(ctx -> {
					ctx.getSource().sendSuccess(() -> Component.literal("bypass_limits " + bypass), false);
					return bypass ? 1 : 0;
				})
				.then(Commands.argument("value", com.mojang.brigadier.arguments.BoolArgumentType.bool()).executes(ctx -> {
					bypass = com.mojang.brigadier.arguments.BoolArgumentType.getBool(ctx, "value");
					if (!bypass) {
						for (Cvar c : CVARS.values()) { // back within the limits
							if (VALUES.containsKey(c.name()) && value(c.name()) > c.max()) {
								set(c.name(), c.max());
							}
						}
					}
					mirror();
					save();
					broadcast(ctx.getSource().getServer());
					ctx.getSource().sendSuccess(() -> Component.literal("bypass_limits " + bypass + (bypass
							? ": sv_airaccelerate, sv_maxvelocity, sv_gravity, sv_jump_impulse and the stamina cvars go past their limits"
							: ": movement cvars back within their limits")), true);
					return bypass ? 1 : 0;
				})));
		d.register(Commands.literal("cl_immune_to_flashbangs")
				.requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
				.executes(ctx -> {
					ServerPlayer p = ctx.getSource().getPlayerOrException();
					ctx.getSource().sendSuccess(() -> Component.literal("cl_immune_to_flashbangs " + (immuneToFlash(p) ? 1 : 0)), false);
					return immuneToFlash(p) ? 1 : 0;
				})
				.then(Commands.argument("value", IntegerArgumentType.integer(0, 1)).executes(ctx -> {
					ServerPlayer p = ctx.getSource().getPlayerOrException();
					if (IntegerArgumentType.getInteger(ctx, "value") == 1) {
						FLASH_IMMUNE.add(p.getUUID());
					} else {
						FLASH_IMMUNE.remove(p.getUUID());
					}
					ctx.getSource().sendSuccess(() -> Component.literal("cl_immune_to_flashbangs " + (immuneToFlash(p) ? 1 : 0)), false);
					return 1;
				})));
	}

	private static void literal(CommandDispatcher<CommandSourceStack> d, String command, Cvar c) {
		// a movement cvar's maximum is checked when it's set: /bypass_limits can lift it
		double argMax = c.movement() ? Integer.MAX_VALUE : c.max();
		com.mojang.brigadier.builder.RequiredArgumentBuilder<CommandSourceStack, ?> arg = c.decimal()
				? Commands.argument("value", DoubleArgumentType.doubleArg(c.min(), argMax))
				: Commands.argument("value", IntegerArgumentType.integer((int) c.min(), (int) argMax));
		d.register(Commands.literal(command)
				.requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
				.executes(ctx -> {
					ctx.getSource().sendSuccess(() -> Component.literal(c.name() + " " + c.show(value(c.name())) + " (default " + c.show(c.dflt())
							+ ", " + c.show(c.min()) + " to " + (max(c) > c.max() ? "any (bypass_limits)" : c.show(c.max())) + ")"), false);
					return get(c.name());
				})
				.then(Commands.literal("reset").executes(ctx -> {
					VALUES.remove(c.name());
					mirror();
					save();
					broadcast(ctx.getSource().getServer());
					ctx.getSource().sendSuccess(() -> Component.literal(c.name() + " " + c.show(value(c.name())) + " (reset to default)"), true);
					return get(c.name());
				}))
				.then(arg.executes(ctx -> {
					double v = c.decimal() ? DoubleArgumentType.getDouble(ctx, "value") : IntegerArgumentType.getInteger(ctx, "value");
					if (v > max(c)) {
						ctx.getSource().sendFailure(Component.literal(c.name() + " goes up to " + c.show(c.max()) + ": /bypass_limits true lifts that"));
						return 0;
					}
					set(c.name(), v);
					save();
					broadcast(ctx.getSource().getServer());
					ctx.getSource().sendSuccess(() -> Component.literal(c.name() + " " + c.show(value(c.name()))), true);
					return get(c.name());
				})));
	}
}
