package dev.countercraft;

import dev.countercraft.net.PingPayload;
import dev.countercraft.net.RadioFxPayload;
import dev.countercraft.net.RadioPayload;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;

/**
 * Server side of CS2's radio, chat wheel and pings. Everyone hears the radio, and everyone in the pinger's dimension
 * sees a ping (there are no teams yet: everybody is a teammate). The speaker's location in the chat line is the biome they're in (Minecraft has no map
 * callouts yet). The voice is the default T agent's (Phoenix), chosen on each client from the same seed.
 */
public final class Radio {
	/** CS2 radio spam guard: at most this many calls in {@link #SPAM_WINDOW} ticks. */
	private static final int SPAM_CALLS = 3;
	private static final long SPAM_WINDOW = 60;
	/**
	 * Ping spam guard: at most this many pings in {@link #PING_TOKEN_TICKS} (a double-tap urgent ping uses two). Looser than
	 * CS2's 20 s tokens on purpose: survival pings mobs, loot and paths far more often than a CS round pings a site.
	 */
	private static final int PING_TOKENS = 6;
	private static final long PING_TOKEN_TICKS = 5 * 20;

	private static final Map<UUID, Deque<Long>> CALLS = new ConcurrentHashMap<>();
	private static final Map<UUID, Deque<Long>> PINGS = new ConcurrentHashMap<>();

	private Radio() {
	}

	/** A chat wheel command from a player. */
	public static void command(ServerPlayer from, RadioPayload p) {
		if (!(p.concept().startsWith("CW.") || p.concept().startsWith("Radio.")) || !allow(CALLS, from, SPAM_CALLS, SPAM_WINDOW)) {
			return;
		}
		speak(from, p.concept(), p.label());
	}

	/** The thrower's grenade call (CS2: "Fire in the hole!", "Flashbang out!"...): voice only, no chat line. */
	public static void grenade(ServerPlayer from, String grenade) {
		String concept = switch (grenade) {
			case "flashbang" -> "Radio.Flashbang";
			case "smokegrenade" -> "Radio.Smoke";
			case "molotov", "incgrenade" -> "Radio.Molotov";
			case "decoy" -> "Radio.Decoy";
			default -> "Radio.FireInTheHole";
		};
		speak(from, concept, "");
	}

	/**
	 * Your agent says this by itself ({@link AutoRadio}): no spam limit; {@code label} is the chat wheel option it's
	 * logged in chat as (CS2's localisation key, e.g. Chatwheel_cheer).
	 */
	public static void auto(ServerPlayer from, String concept, String label) {
		speak(from, concept, label);
	}

	/**
	 * Planting the C4 ({@link dev.countercraft.gun.C4Item}): a T's agent says its planting line (CS2's TLK_PlantingBomb);
	 * every planter, T or CT, shows in chat saying so.
	 */
	public static void planting(ServerPlayer from) {
		boolean ct = dev.countercraft.team.Teams.CT.equals(dev.countercraft.team.Teams.of(from));
		speak(from, ct ? "" : "PlantingBomb", "Planting the bomb");
	}

	private static void speak(ServerPlayer from, String concept, String label) {
		String location = from.level().getBiome(from.blockPosition()).unwrapKey()
				.map(k -> "biome." + k.identifier().getNamespace() + "." + k.identifier().getPath()).orElse("");
		RadioFxPayload fx = new RadioFxPayload(from.getId(), from.getName().getString(), concept, label, location, from.getRandom().nextInt());
		broadcast(from.level().getServer().getPlayerList().getPlayers(), fx);
	}

	/**
	 * A ping: shown to everyone in the pinger's dimension, in the pinger's colour; limited by tokens. It reaches as far
	 * as the server's view distance (a distant ping is on something the pinger can see). What it's on comes from the
	 * client and is only a name to label it by: a registry id, or a player's name, which the server fills in itself.
	 */
	public static void ping(ServerPlayer from, PingPayload p) {
		Vec3 at = new Vec3(p.x(), p.y(), p.z());
		var server = from.level().getServer();
		double reach = Math.max(512, (server.getPlayerList().getViewDistance() + 2) * 16.0);
		if (!Double.isFinite(at.x) || !Double.isFinite(at.y) || !Double.isFinite(at.z) || at.distanceTo(from.getEyePosition()) > reach
				|| !allow(PINGS, from, PING_TOKENS, PING_TOKEN_TICKS)) {
			return;
		}
		PingPayload.Kind kind = PingPayload.Kind.of(p.kind());
		String subject = p.subject().length() <= 80 && net.minecraft.resources.Identifier.tryParse(p.subject()) != null ? p.subject() : "";
		if (kind == PingPayload.Kind.PLAYER) {
			subject = from.level().getEntity(p.entity()) instanceof ServerPlayer target ? target.getName().getString() : "";
		}
		int color = Math.max(0, server.getPlayerList().getPlayers().indexOf(from)) % 5;
		broadcast(from.level().players(), new PingPayload(from.getId(), color, at.x, at.y, at.z, p.urgent(), kind.ordinal(), p.entity(), subject));
	}

	private static boolean allow(Map<UUID, Deque<Long>> log, ServerPlayer p, int max, long window) {
		long now = p.level().getGameTime();
		Deque<Long> q = log.computeIfAbsent(p.getUUID(), u -> new ArrayDeque<>());
		while (!q.isEmpty() && now - q.peekFirst() >= window) {
			q.pollFirst();
		}
		if (q.size() >= max) {
			return false;
		}
		q.addLast(now);
		return true;
	}

	private static void broadcast(List<ServerPlayer> players, CustomPacketPayload fx) {
		for (ServerPlayer p : players) {
			if (ServerPlayNetworking.canSend(p, fx.type())) {
				ServerPlayNetworking.send(p, fx);
			}
		}
	}

	public static void forget(UUID player) {
		CALLS.remove(player);
		PINGS.remove(player);
	}
}
