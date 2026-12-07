package dev.countercraft.waypoint;

import dev.countercraft.CounterCraft;
import dev.countercraft.net.WaypointEditPayload;
import dev.countercraft.net.WaypointsPayload;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import net.fabricmc.fabric.api.attachment.v1.AttachmentRegistry;
import net.fabricmc.fabric.api.attachment.v1.AttachmentType;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.commands.Commands;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/**
 * Server side of waypoints: the world's waypoints (kept with the overworld's data, so they last with the world), shared
 * with everyone on it. Every world but Minecraft Retakes (survival, hardcore and creative alike). Anyone can make
 * waypoints (up to {@link #PER_PLAYER} each); only their maker, or an operator, can change or delete one. What a client
 * sends is checked: the name cut down and cleaned, the icon one of the kinds the clients draw, the place real.
 */
public final class Waypoints {
	public static final AttachmentType<List<Waypoint>> DATA = AttachmentRegistry.<List<Waypoint>>builder()
			.persistent(Waypoint.CODEC.listOf())
			.buildAndRegister(CounterCraft.id("waypoints"));
	public static final int PER_PLAYER = 64;
	private static final Pattern ICON = Pattern.compile("(wp|cs|kf|item|mob):[a-z0-9_.:/-]{1,80}");

	private Waypoints() {
	}

	/** Load the class at startup: {@link #DATA} must be registered before the worlds load. */
	public static void init() {
		net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents.SERVER_STARTED.register(s -> lastEnabled = enabled(s));
		net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents.END_SERVER_TICK.register(Waypoints::tick);
	}

	private static boolean lastEnabled;

	/** Every 5 s: the world's mode changed (/defaultgamemode, the Retakes rule)? Everyone hears whether waypoints are on. */
	private static void tick(MinecraftServer server) {
		if (server.getTickCount() % 100 == 0) {
			boolean on = enabled(server);
			if (on != lastEnabled) {
				lastEnabled = on;
				broadcast(server);
			}
		}
	}

	/** Waypoints are on in this world: any but Minecraft Retakes. */
	public static boolean enabled(MinecraftServer server) {
		return !CounterCraft.retakes(server.overworld());
	}

	private static List<Waypoint> list(MinecraftServer server) {
		List<Waypoint> l = server.overworld().getAttached(DATA);
		return l == null ? List.of() : l;
	}

	private static boolean op(ServerPlayer p) {
		return Commands.hasPermission(Commands.LEVEL_GAMEMASTERS).test(p.createCommandSourceStack());
	}

	public static void sendTo(ServerPlayer p) {
		if (ServerPlayNetworking.canSend(p, WaypointsPayload.TYPE)) {
			MinecraftServer server = p.level().getServer();
			ServerPlayNetworking.send(p, new WaypointsPayload(enabled(server), op(p), list(server)));
		}
	}

	private static void broadcast(MinecraftServer server) {
		for (ServerPlayer p : server.getPlayerList().getPlayers()) {
			sendTo(p);
		}
	}

	/** A player saves or deletes a waypoint. Anything refused sends them the list again (their screen shows it as it is). */
	public static void edit(ServerPlayer from, WaypointEditPayload e) {
		MinecraftServer server = from.level().getServer();
		if (!enabled(server)) {
			return;
		}
		Waypoint w = e.waypoint();
		List<Waypoint> all = new ArrayList<>(list(server));
		int at = -1;
		for (int i = 0; i < all.size(); i++) {
			if (all.get(i).id().equals(w.id())) {
				at = i;
				break;
			}
		}
		Waypoint old = at >= 0 ? all.get(at) : null;
		if (old != null && !old.owner().equals(from.getUUID()) && !op(from)) {
			sendTo(from);
			return;
		}
		if (e.delete()) {
			if (old != null) {
				all.remove(at);
				store(server, all);
			}
			return;
		}
		Identifier dim = Identifier.tryParse(w.dim());
		boolean real = dim != null && server.getLevel(ResourceKey.create(Registries.DIMENSION, dim)) != null && Double.isFinite(w.x())
				&& Double.isFinite(w.y()) && Double.isFinite(w.z()) && Math.abs(w.x()) < 3e7 && Math.abs(w.z()) < 3e7 && Math.abs(w.y()) < 4096;
		if (!real) {
			sendTo(from);
			return;
		}
		String name = clean(w.name());
		String icon = ICON.matcher(w.icon()).matches() ? w.icon() : Waypoint.DEFAULT_ICON;
		int color = w.color() & 0xFFFFFF;
		if (old == null) {
			long mine = all.stream().filter(x -> x.owner().equals(from.getUUID())).count();
			if (mine >= PER_PLAYER) {
				sendTo(from);
				return;
			}
			all.add(new Waypoint(w.id(), from.getUUID(), from.getName().getString(), name, icon, color, dim.toString(), w.x(), w.y(), w.z()));
		} else {
			all.set(at, new Waypoint(old.id(), old.owner(), old.ownerName(), name, icon, color, dim.toString(), w.x(), w.y(), w.z()));
		}
		store(server, all);
	}

	private static void store(MinecraftServer server, List<Waypoint> all) {
		server.overworld().setAttached(DATA, List.copyOf(all));
		broadcast(server);
	}

	/** A name as shown: no formatting or control characters, at most {@link Waypoint#NAME_MAX} long ("Waypoint" if empty). */
	private static String clean(String s) {
		String t = s.replaceAll("[\\p{Cntrl}§]", "").trim();
		if (t.length() > Waypoint.NAME_MAX) {
			t = t.substring(0, Waypoint.NAME_MAX).trim();
		}
		return t.isEmpty() ? "Waypoint" : t;
	}
}
