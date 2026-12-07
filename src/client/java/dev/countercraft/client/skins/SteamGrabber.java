package dev.countercraft.client.skins;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.countercraft.CounterCraft;
import dev.countercraft.client.loadout.CsUi;
import dev.countercraft.client.loadout.MusicKit;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads the linked Steam account's profile and public CS2 inventory without an API key, and the inventory pages the
 * player pastes from their own browser (with their trade-protected items: {@link #parse}).
 *
 * <ul>
 * <li>Profile: steamcommunity.com/profiles/&lt;id64&gt;/?xml=1 or /id/&lt;vanity&gt;/?xml=1 (name, SteamID64, avatar).</li>
 * <li>Steam level: the profile page's friendPlayerLevelNum.</li>
 * <li>Inventory: steamcommunity.com/inventory/&lt;id64&gt;/730/2 (public inventories only; Steam rate-limits it). Items
 * traded in the last 7 days aren't in it: Steam shows trade-protected items (context 16) to their owner only, so the
 * player opens that page in their own browser and pastes it in.</li>
 * </ul>
 * Items map to unlocks ({@link SkinsConfig} keys) by their market names. Doppler / Gamma Doppler phases share one
 * market name, so all phases of the name unlock (approximation: the phase isn't in the public inventory data).
 */
public final class SteamGrabber {
	public record Item(String marketName, String type, int count) {
	}

	/**
	 * note: why the inventory couldn't be read (null if it was, or wasn't asked for); PRIVATE_INVENTORY for a private
	 * one, RATE_LIMITED while Steam is rate-limiting this connection.
	 */
	public record Profile(String id64, String name, String avatarUrl, int level, List<Item> items, String note) {
		public boolean inventoryPrivate() {
			return PRIVATE_INVENTORY.equals(note);
		}
	}

	public static final String PRIVATE_INVENTORY = "private inventory";
	/** The inventory wasn't read: Steam is rate-limiting this connection. */
	public static final String RATE_LIMITED = "rate limited";

	/** The profile itself is private (or friends-only): nothing is fetched. */
	public static final class PrivateProfileException extends RuntimeException {
		public PrivateProfileException(String name) {
			super(name);
		}
	}

	private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15))
			.followRedirects(HttpClient.Redirect.NORMAL).build();
	private static final String UA = "Mozilla/5.0 (CounterCraft2 Minecraft mod; inventory viewer)";

	private SteamGrabber() {
	}

	private static HttpResponse<byte[]> get(String url, String accept) throws Exception {
		HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(30)).header("User-Agent", UA);
		if (accept != null) {
			b.header("Accept-Encoding", accept);
		}
		return HTTP.send(b.build(), HttpResponse.BodyHandlers.ofByteArray());
	}

	private static String text(String url) throws Exception {
		HttpResponse<byte[]> r = get(url, null);
		if (r.statusCode() == 429) {
			throw new IllegalStateException("Steam is rate-limiting requests: try again in a minute");
		}
		if (r.statusCode() / 100 != 2) {
			throw new IllegalStateException("HTTP " + r.statusCode() + " from " + URI.create(url).getHost());
		}
		return new String(r.body(), StandardCharsets.UTF_8);
	}

	/** SteamID64, profile URL (/profiles/ or /id/) or custom URL name -> the ?xml=1 profile URL. */
	static String profileUrl(String input) {
		String s = input.trim();
		Matcher m = Pattern.compile("profiles/(\\d{17})").matcher(s);
		if (m.find()) {
			return "https://steamcommunity.com/profiles/" + m.group(1);
		}
		if (s.matches("\\d{17}")) {
			return "https://steamcommunity.com/profiles/" + s;
		}
		m = Pattern.compile("/id/([^/?#]+)").matcher(s);
		String vanity = m.find() ? m.group(1) : s;
		return "https://steamcommunity.com/id/" + URLEncoder.encode(vanity, StandardCharsets.UTF_8);
	}

	private static String tag(String xml, String name) {
		Matcher m = Pattern.compile("<" + name + ">(?:<!\\[CDATA\\[)?(.*?)(?:\\]\\]>)?</" + name + ">", Pattern.DOTALL).matcher(xml);
		return m.find() ? m.group(1).trim() : null;
	}

	/**
	 * Steam answered 429 (too many requests from this connection) until this time: no inventory read before then.
	 * Steam's inventory pages are rate-limited per connection, and asking again while limited keeps the limit on.
	 */
	private static volatile long limitedUntil;

	/** Seconds until Steam's rate limit lifts (0: not limited). */
	public static int limitedSeconds() {
		return (int) Math.max(0, (limitedUntil - System.currentTimeMillis() + 999) / 1000);
	}

	/** Fetch a profile and its CS2 inventory (off the render thread). */
	public static CompletableFuture<Profile> fetch(String input) {
		return fetch(input, true);
	}

	/** A profile without its inventory (name, avatar, level: the title screen's card, My CS2 Stats). */
	public static CompletableFuture<Profile> profile(String input) {
		return fetch(input, false);
	}

	private static CompletableFuture<Profile> fetch(String input, boolean withInventory) {
		return CompletableFuture.supplyAsync(() -> {
			try {
				String base = profileUrl(input);
				String xml = text(base + "/?xml=1");
				String err = tag(xml, "error");
				if (err != null) {
					throw new IllegalStateException("Steam: " + err);
				}
				String id64 = tag(xml, "steamID64");
				String name = tag(xml, "steamID");
				String avatar = tag(xml, "avatarFull");
				if (id64 == null) {
					throw new IllegalStateException("No such Steam profile");
				}
				String privacy = tag(xml, "privacyState");
				if (privacy != null && !privacy.equalsIgnoreCase("public")) {
					throw new PrivateProfileException(name == null ? id64 : name);
				}
				int level = -1;
				try {
					Matcher lm = Pattern.compile("friendPlayerLevelNum\">(\\d+)<").matcher(text("https://steamcommunity.com/profiles/" + id64 + "/"));
					if (lm.find()) {
						level = Integer.parseInt(lm.group(1));
					}
				} catch (Exception e) {
					CounterCraft.LOG.info("[countercraft] steam level unavailable: {}", e.toString());
				}
				List<Item> items = new ArrayList<>();
				String note = null;
				if (withInventory) {
					try {
						items = inventory(id64);
					} catch (Exception e) {
						note = "private".equals(e.getMessage()) ? PRIVATE_INVENTORY : e.getMessage();
						CounterCraft.LOG.info("[countercraft] steam inventory not read: {}", e.getMessage());
					}
				}
				return new Profile(id64, name, avatar, level, items, note);
			} catch (RuntimeException e) {
				throw e;
			} catch (Exception e) {
				throw new IllegalStateException(e.getMessage(), e);
			}
		});
	}

	/** One inventory page's CS2 items into {@code counts} (and how many sat in the trade-protected context 16). */
	private static void read(JsonObject j, Map<String, Integer> counts, Map<String, String> types, int[] tradeProtected) {
		Map<String, String> byClass = new HashMap<>();
		if (j.has("descriptions")) {
			for (JsonElement e : j.getAsJsonArray("descriptions")) {
				JsonObject d = e.getAsJsonObject();
				if (!d.has("market_hash_name") || d.has("appid") && d.get("appid").getAsInt() != 730) {
					continue;
				}
				byClass.put(d.get("classid").getAsString() + "_" + d.get("instanceid").getAsString(), d.get("market_hash_name").getAsString());
				types.put(d.get("market_hash_name").getAsString(), d.has("type") ? d.get("type").getAsString() : "");
			}
		}
		if (j.has("assets")) {
			for (JsonElement e : j.getAsJsonArray("assets")) {
				JsonObject a = e.getAsJsonObject();
				String name = byClass.get(a.get("classid").getAsString() + "_" + a.get("instanceid").getAsString());
				if (name != null) {
					counts.merge(name, a.has("amount") ? a.get("amount").getAsInt() : 1, Integer::sum);
					if (tradeProtected != null && a.has("contextid") && "16".equals(a.get("contextid").getAsString())) {
						tradeProtected[0]++;
					}
				}
			}
		}
	}

	/** The inventory (context 2: trade-protected items only come pasted, see {@link #parse}). */
	private static List<Item> inventory(String id64) throws Exception {
		if (limitedSeconds() > 0) {
			throw new IllegalStateException(RATE_LIMITED);
		}
		Map<String, Integer> counts = new LinkedHashMap<>();
		Map<String, String> types = new HashMap<>();
		inventory(id64, "2", counts, types);
		List<Item> out = new ArrayList<>();
		counts.forEach((n, c) -> out.add(new Item(n, types.getOrDefault(n, ""), c)));
		return out;
	}

	private static void inventory(String id64, String ctx, Map<String, Integer> counts, Map<String, String> types) throws Exception {
		String start = null;
		for (int page = 0; page < 10; page++) {
			String url = "https://steamcommunity.com/inventory/" + id64 + "/730/" + ctx + "?l=english&count=1000" + (start == null ? "" : "&start_assetid=" + start);
			HttpResponse<byte[]> r = get(url, null);
			if (r.statusCode() == 403) {
				throw new IllegalStateException("private");
			}
			if (r.statusCode() == 429) {
				limitedUntil = System.currentTimeMillis() + 2 * 60 * 1000L;
				throw new IllegalStateException(RATE_LIMITED);
			}
			if (r.statusCode() / 100 != 2) {
				throw new IllegalStateException("HTTP " + r.statusCode());
			}
			JsonObject j = JsonParser.parseString(new String(r.body(), StandardCharsets.UTF_8)).getAsJsonObject();
			Map<String, String> byClass = new HashMap<>();
			if (j.has("descriptions")) {
				for (JsonElement e : j.getAsJsonArray("descriptions")) {
					JsonObject d = e.getAsJsonObject();
					String key = d.get("classid").getAsString() + "_" + d.get("instanceid").getAsString();
					byClass.put(key, d.get("market_hash_name").getAsString());
					types.put(d.get("market_hash_name").getAsString(), d.has("type") ? d.get("type").getAsString() : "");
				}
			}
			if (j.has("assets")) {
				for (JsonElement e : j.getAsJsonArray("assets")) {
					JsonObject a = e.getAsJsonObject();
					String name = byClass.get(a.get("classid").getAsString() + "_" + a.get("instanceid").getAsString());
					if (name != null) {
						counts.merge(name, a.has("amount") ? a.get("amount").getAsInt() : 1, Integer::sum);
					}
				}
			}
			if (j.has("more_items") && j.get("more_items").getAsInt() == 1 && j.has("last_assetid")) {
				start = j.get("last_assetid").getAsString();
			} else {
				break;
			}
		}
	}

	/** What a pasted inventory page held: its items (with how many were trade-protected), or why it couldn't be read. */
	public record Pasted(List<Item> items, int tradeProtected, String error) {
	}

	/**
	 * An inventory page the player copied from their own browser (steamcommunity.com/inventory/&lt;id&gt;/730/2 or /16, signed
	 * in to Steam there: the trade-protected context 16 is shown to its owner only). Nothing of theirs but that text is
	 * used: CC2 never touches their browser, session or account.
	 */
	public static Pasted parse(String text) {
		String t = text == null ? "" : text.strip();
		if (t.isEmpty()) {
			return new Pasted(List.of(), 0, "Nothing is copied yet: copy Steam's page in your browser first (the steps above).");
		}
		if (t.equals("null")) {
			// what Steam sends while it's rate-limiting the connection (the browser shows just that)
			return new Pasted(List.of(), 0, "Steam's page only says \"null\": Steam is limiting your connection for now. Wait a few minutes, "
					+ "reload the page, and copy it again.");
		}
		String bad = "That isn't all of Steam's inventory page. Copy it again: Firefox, click Raw Data then Copy; Chrome or Edge, click the page, "
				+ "then Ctrl+A and Ctrl+C.";
		JsonObject j;
		try {
			// (the JSON alone: a browser may copy a label with it, such as Chrome's "Pretty-print")
			j = JsonParser.parseString(t.substring(t.indexOf('{'), t.lastIndexOf('}') + 1)).getAsJsonObject();
		} catch (Exception e) {
			return new Pasted(List.of(), 0, bad);
		}
		if (!j.has("assets") || !j.has("descriptions")) {
			// nothing in that context, or signed out (or the wrong account): Steam answers with no items at all
			return new Pasted(List.of(), 0, j.has("success") ? "That page lists no items: none of yours are in it (nothing trade-protected "
					+ "right now?), or your browser isn't signed in to Steam as you." : bad);
		}
		Map<String, Integer> counts = new LinkedHashMap<>();
		Map<String, String> types = new HashMap<>();
		int[] protectedCount = {0};
		read(j, counts, types, protectedCount);
		List<Item> out = new ArrayList<>();
		counts.forEach((n, c) -> out.add(new Item(n, types.getOrDefault(n, ""), c)));
		return new Pasted(out, protectedCount[0], null);
	}

	// ---------------------------------------------------------------- unlocks

	private static String strip(String market) {
		String s = market.replace("StatTrak™ ", "").replace("Souvenir ", "").replace("★ ", "").trim();
		int wear = s.lastIndexOf(" (");
		return wear > 0 && s.endsWith(")") ? s.substring(0, wear) : s;
	}

	/** The unlock keys these items give: weapon / knife finishes, plain knives, agents, music kits (gloves: by name). */
	public static Set<String> unlocks(List<Item> items) {
		Map<String, String> weaponIds = new HashMap<>();
		for (String id : CounterCraft.GUNS.keySet()) {
			weaponIds.put(CsUi.name("weapon_" + id).toLowerCase(Locale.ROOT), id);
		}
		for (String id : CounterCraft.KNIVES.keySet()) {
			weaponIds.put(CsUi.name("weapon_" + id).toLowerCase(Locale.ROOT), id);
		}
		Set<String> out = new LinkedHashSet<>();
		for (Item it : items) {
			String s = strip(it.marketName());
			int bar = s.indexOf(" | ");
			String head = bar < 0 ? s : s.substring(0, bar);
			String tail = bar < 0 ? null : s.substring(bar + 3);
			if (head.equalsIgnoreCase("Music Kit") && tail != null) {
				for (Map.Entry<String, String> k : MusicKit.kits().entrySet()) {
					if (k.getValue().equalsIgnoreCase(tail)) {
						out.add("m:" + k.getKey());
					}
				}
				continue;
			}
			String weapon = weaponIds.get(head.toLowerCase(Locale.ROOT));
			if (weapon != null) {
				if (tail == null) {
					out.add("k:" + weapon); // a knife with no finish
				} else {
					for (Skins.Skin sk : Skins.forItem(weapon)) {
						if (sk.name().equalsIgnoreCase(tail)) {
							out.add("w:" + weapon + ":" + sk.id());
						}
					}
				}
				continue;
			}
			// agents: "<name> | <faction>"
			for (String team : new String[] {"t", "ct"}) {
				for (Agents.Agent a : Agents.forTeam(team)) {
					if (a.name().equalsIgnoreCase(s) || a.name().equalsIgnoreCase(head) || s.toLowerCase(Locale.ROOT).startsWith(a.name().toLowerCase(Locale.ROOT))) {
						out.add("a:" + a.id());
					}
				}
			}
			// gloves: "<glove type> | <finish>"
			if (tail != null) {
				for (Map.Entry<String, String> gt : Skins.gloveTypes().entrySet()) {
					if (gt.getValue().equalsIgnoreCase(head)) {
						for (Skins.Glove gl : Skins.gloves(gt.getKey())) {
							if (gl.name().equalsIgnoreCase(tail)) {
								out.add("g:" + gl.type() + ":" + gl.id());
							}
						}
					}
				}
			}
		}
		return out;
	}
}
