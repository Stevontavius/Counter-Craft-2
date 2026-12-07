package dev.countercraft.client;

import dev.countercraft.client.agent.AgentClient;
import dev.countercraft.net.HitReactPayload;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A player was hit (the server's HitReactPayload): their agent flinches CS2's way, the way the hit came, instead of
 * flashing red; a player's bullet or knife draws CS2's blood (BloodFx).
 */
public final class HitReactions {
	/** How long after a flinching hit Minecraft's red flash stays off (its hurt flash is half a second). */
	private static final long NO_RED_NANOS = 600_000_000L;
	private static final Map<Integer, Long> FLINCHED = new ConcurrentHashMap<>();

	private HitReactions() {
	}

	public static void onHit(HitReactPayload p) {
		AgentClient.flinch(p.victim(), p.group(), -p.dir().x, -p.dir().z);
		FLINCHED.put(p.victim(), System.nanoTime());
		if (p.blood()) {
			dev.countercraft.client.fx.BloodFx.onHit(p);
		}
	}

	/** This player flinched from a hit just now: no red flash. */
	public static boolean flinching(int entityId) {
		Long t = FLINCHED.get(entityId);
		return t != null && System.nanoTime() - t < NO_RED_NANOS;
	}

	public static void clear() {
		FLINCHED.clear();
	}
}
