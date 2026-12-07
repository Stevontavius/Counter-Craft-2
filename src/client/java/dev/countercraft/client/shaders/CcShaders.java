package dev.countercraft.client.shaders;

import com.mojang.blaze3d.systems.RenderSystem;
import dev.countercraft.CounterCraft;
import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;

/**
 * CC2 Shaders, Counter-Craft 2's own shader pack (CS:GO-styled, written for Counter-Craft 2), for Iris:
 * <ul>
 * <li>it ships inside Counter-Craft 2's jar ({@code cc2shaders/}) and is copied into the game's shaderpacks folder as
 * "CC2 Shaders" whenever the copy there isn't this one (its files' checksum);</li>
 * <li>its options are read from its own settings file ({@code shaders/lib/settings.glsl}: the same list Iris's
 * screen shows), named from its language file, and set from the CC2 options' Shaders tab: written to Iris's file for
 * the pack ({@code shaderpacks/CC2 Shaders.txt}) and applied with one reload a moment after the last change;</li>
 * <li>presets: a map style each (the pack's profiles: Cobblestone, Dust II, Nuke, Mirage) and the player's own, saved in
 * {@code config/countercraft_shader_presets.json}. A preset holds the look; the quality options (the shadows, ambient
 * occlusion, water reflections, FXAA) stay as they're set;</li>
 * <li>off by default; Iris (and Sodium) are optional (the installer's checkbox), and nothing here touches Iris's classes
 * unless it's installed ({@link IrisBridge}). Iris only works on Minecraft's OpenGL graphics API.</li>
 * </ul>
 */
public final class CcShaders {
	public static final String PACK = "CC2 Shaders";
	private static final String RESOURCES = "cc2shaders";
	private static final String MARKER = "cc2-pack-version.txt";
	/** A change waits this long for the next (a slider being dragged) before the pack reloads. */
	private static final long APPLY_DELAY_NS = 450_000_000L;

	/** The map style option (the presets pick it). */
	public static final String LOOK = "LOOK";
	/** The pack's anti-aliasing option (0 off, 1 FXAA, 2 TAA): Counter-Craft 2's Anti-Aliasing setting sets it. */
	public static final String AA = "AA";
	/** Universal options: quality (frame cost) and anti-aliasing, not the look. Presets leave them as they are. */
	private static final java.util.Set<String> QUALITY = java.util.Set.of("SHADOWS", "shadowMapResolution", "shadowDistance", "SSAO",
			"WATER_REFLECTIONS", AA);
	/** The quality levels: the shadows (on, map size, distance), ambient occlusion, water reflections. High is the pack's own. */
	public static final Map<String, Map<String, String>> QUALITY_LEVELS = new LinkedHashMap<>();

	static {
		QUALITY_LEVELS.put("Low", Map.of("SHADOWS", "true", "shadowMapResolution", "1024", "shadowDistance", "64.0", "SSAO", "false",
				"WATER_REFLECTIONS", "false"));
		QUALITY_LEVELS.put("Medium", Map.of("SHADOWS", "true", "shadowMapResolution", "1024", "shadowDistance", "96.0", "SSAO", "true",
				"WATER_REFLECTIONS", "true"));
		QUALITY_LEVELS.put("High", Map.of("SHADOWS", "true", "shadowMapResolution", "2048", "shadowDistance", "128.0", "SSAO", "true",
				"WATER_REFLECTIONS", "true"));
		QUALITY_LEVELS.put("Ultra", Map.of("SHADOWS", "true", "shadowMapResolution", "4096", "shadowDistance", "192.0", "SSAO", "true",
				"WATER_REFLECTIONS", "true"));
	}
	private static final int NAME_MAX = 24;

	/** One of the pack's options: a value from a list, or a toggle (values "true" / "false"). */
	public record Option(String name, String label, String section, List<String> values, String defaultValue, boolean toggle) {
	}

	/** A look: its options' values (unlisted: the pack's own); built in (one of the pack's profiles) or the player's own. */
	public record Preset(String name, Map<String, String> values, boolean builtIn) {
	}

	private static List<Option> options;
	private static List<Preset> builtIn;
	private static long applyAt = -1;

	private CcShaders() {
	}

	public static boolean irisInstalled() {
		return FabricLoader.getInstance().isModLoaded("iris");
	}

	public static boolean sodiumInstalled() {
		return FabricLoader.getInstance().isModLoaded("sodium");
	}

	/** Minecraft is on Vulkan: Iris (OpenGL only) turns shaders off. */
	public static boolean vulkan() {
		try {
			return RenderSystem.getDevice().getDeviceInfo().backendName().toLowerCase(Locale.ROOT).contains("vulkan");
		} catch (RuntimeException e) {
			return false;
		}
	}

	/** Client init: the pack copied out (with Iris), and the delayed reload's clock. */
	public static void init() {
		if (!irisInstalled()) {
			return;
		}
		dev.countercraft.client.gpu.MeshTypes.init();
		try {
			install();
			syncAntiAliasing();
		} catch (IOException | RuntimeException e) {
			CounterCraft.LOG.warn("[countercraft] CC2 Shaders not installed: {}", e.toString());
		}
		net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents.END_CLIENT_TICK.register(mc -> {
			if (applyAt >= 0 && System.nanoTime() >= applyAt) {
				applyAt = -1;
				if (enabled()) {
					IrisBridge.reload();
				}
			}
		});
	}

	private static Path packDir() {
		return FabricLoader.getInstance().getGameDir().resolve("shaderpacks").resolve(PACK);
	}

	private static Path optionsFile() {
		return FabricLoader.getInstance().getGameDir().resolve("shaderpacks").resolve(PACK + ".txt");
	}

	/**
	 * The pack from the jar into shaderpacks/CC2 Shaders, unless that copy is this one: the marker holds the mod's version
	 * and the pack's checksum, so a jar with changed shaders (the same version number) still replaces it.
	 */
	private static void install() throws IOException {
		String version = FabricLoader.getInstance().getModContainer(CounterCraft.MOD_ID).map(m -> m.getMetadata().getVersion().getFriendlyString())
				.orElse("dev");
		Path src = FabricLoader.getInstance().getModContainer(CounterCraft.MOD_ID).flatMap(m -> m.findPath(RESOURCES))
				.orElseThrow(() -> new IOException("no " + RESOURCES + " in the jar"));
		java.util.zip.CRC32 crc = new java.util.zip.CRC32();
		try (Stream<Path> files = Files.walk(src)) {
			for (Path p : files.filter(Files::isRegularFile).sorted(java.util.Comparator.comparing(f -> src.relativize(f).toString())).toList()) {
				crc.update(src.relativize(p).toString().getBytes(StandardCharsets.UTF_8));
				crc.update(Files.readAllBytes(p));
			}
		}
		String stamp = version + " " + Long.toHexString(crc.getValue());
		Path dir = packDir();
		Path marker = dir.resolve(MARKER);
		if (Files.isRegularFile(marker) && Files.readString(marker).trim().equals(stamp)) {
			return;
		}
		if (Files.isDirectory(dir)) {
			try (Stream<Path> old = Files.walk(dir)) {
				for (Path p : old.sorted(java.util.Comparator.reverseOrder()).toList()) {
					Files.delete(p);
				}
			}
		}
		try (Stream<Path> files = Files.walk(src)) {
			for (Path p : files.toList()) {
				Path to = dir.resolve(src.relativize(p).toString());
				if (Files.isDirectory(p)) {
					Files.createDirectories(to);
				} else {
					Files.createDirectories(to.getParent());
					Files.copy(p, to);
				}
			}
		}
		Files.writeString(marker, stamp + "\n");
		CounterCraft.LOG.info("[countercraft] CC2 Shaders {} put in {}", stamp, dir);
	}

	/** With Iris: a pipeline of Counter-Craft 2's own shaded as entities by shader packs. */
	public static void assignEntityPipeline(com.mojang.renderpearl.api.pipeline.RenderPipeline pipeline) {
		if (irisInstalled()) {
			IrisBridge.assignEntities(pipeline);
		}
	}

	/** Iris draws this pipeline with the pack's emissive program (spider eyes: glowing, unlit). */
	public static void assignEmissivePipeline(com.mojang.renderpearl.api.pipeline.RenderPipeline pipeline) {
		if (irisInstalled()) {
			IrisBridge.assignEmissive(pipeline);
		}
	}

	/** A shader pack (any) is in use now: Counter-Craft 2's GPU-skinned drawing steps aside for it. */
	public static boolean packInUse() {
		return irisInstalled() && IrisBridge.packInUse();
	}

	/** A shader pack's shadow map is being drawn now (Iris's shadow pass). */
	public static boolean shadowPass() {
		return irisInstalled() && IrisBridge.shadowPass();
	}

	/**
	 * A shader pack's hand is being drawn now: Iris draws it itself, not vanilla's renderItemInHand. Its bob and hurt
	 * shake (our recoil punch) go into the hand's projection, and the items start from identity (view space).
	 */
	public static boolean handPass() {
		return irisInstalled() && IrisBridge.handPass();
	}

	private static final org.joml.Vector4f END_FLASH = new org.joml.Vector4f();
	private static final org.joml.Vector4f SKY = new org.joml.Vector4f();
	private static final org.joml.Vector4f SUNSET = new org.joml.Vector4f();
	private static final org.joml.Vector4f FOG = new org.joml.Vector4f(0f, 1e5f, 0f, 0f);
	/** Minecraft's sky light at night (its SKY_LIGHT_FACTOR's floor): CC2 Shaders' daylight is 0 there. */
	private static final float NIGHT_SKY_LIGHT = 0.24f;
	private static long skyAt;

	/**
	 * Minecraft's own day, for CC2 Shaders (uniform cc_sky, IrisUniformsMixin), so the pack's daylight and golden hour
	 * keep Minecraft's time (its environment attributes): x the daylight (its sky light, 0 at night .. 1 by day), y the
	 * golden hour (its sunrise / sunset glow's strength). Worked out once a frame.
	 */
	public static org.joml.Vector4f sky() {
		long now = System.nanoTime();
		if (now - skyAt > 2_000_000L) {
			skyAt = now;
			Minecraft mc = Minecraft.getInstance();
			if (mc.level != null) {
				var probe = mc.gameRenderer.mainCamera().attributeProbe();
				float partial = mc.getDeltaTracker().getGameTimeDeltaPartialTick(false);
				float light = probe.getValue(net.minecraft.world.attribute.EnvironmentAttributes.SKY_LIGHT_FACTOR, partial);
				var glow = probe.getValue(net.minecraft.world.attribute.EnvironmentAttributes.SUNRISE_SUNSET_COLOR, partial);
				SKY.set(Math.clamp((light - NIGHT_SKY_LIGHT) / (1f - NIGHT_SKY_LIGHT), 0f, 1f), glow.w(), 0f, 0f);
				SUNSET.set(glow.x(), glow.y(), glow.z(), 0f);
			}
		}
		return SKY;
	}

	/** The golden hour's colour (Minecraft's sunrise / sunset glow, sRGB; uniform cc_sunset). */
	public static org.joml.Vector4f sunset() {
		sky();
		return SUNSET;
	}

	/**
	 * Minecraft's fog, for CC2 Shaders (uniform cc_fog): its environment's start and end (blocks: the weather, the
	 * biome, the Nether's and the End's air; blindness, darkness, powder snow) and 1 while that's one of the last, which
	 * fog to their own colour. From {@code DustFogMixin}, each frame Minecraft sets its fog up.
	 */
	public static org.joml.Vector4f fog() {
		return FOG;
	}

	/** {@code DustFogMixin}: Minecraft's fog this frame. */
	public static void fogSetUp(net.minecraft.client.renderer.fog.FogData fog, net.minecraft.client.Camera camera) {
		var p = Minecraft.getInstance().player;
		boolean own = p != null && (p.hasEffect(net.minecraft.world.effect.MobEffects.BLINDNESS) || p.hasEffect(net.minecraft.world.effect.MobEffects.DARKNESS))
				|| camera.getFluidInCamera() == net.minecraft.world.level.material.FogType.POWDER_SNOW;
		FOG.set(fog.environmentalStart, fog.environmentalEnd, own ? 1f : 0f, 0f);
	}

	/**
	 * An End flash, for CC2 Shaders (uniform cc_endFlash, IrisUniformsMixin): x how bright its glow in the sky is now
	 * (0..1: Iris gives the sprite none of Minecraft's brightness), y the light it casts (0 with Hide Lightning Flashes
	 * on, as Minecraft's own).
	 */
	public static org.joml.Vector4f endFlash() {
		Minecraft mc = Minecraft.getInstance();
		var flash = mc.level == null ? null : mc.level.endFlashState();
		float k = flash == null ? 0f : flash.getIntensity(mc.getDeltaTracker().getGameTimeDeltaPartialTick(false));
		return END_FLASH.set(k, mc.options.hideLightningFlash().get() ? 0f : k, 0f, 0f);
	}

	/** CC2 Shaders is the shader pack in use (Iris on, this pack picked). */
	public static boolean enabled() {
		return irisInstalled() && IrisBridge.ours();
	}

	/** Turn CC2 Shaders on (picked as Iris's pack, shaders on) or off (Iris's shaders off), applied now. */
	public static void setEnabled(boolean on) {
		if (irisInstalled()) {
			IrisBridge.enable(on);
		}
	}

	/** Another pack is in use (its name), or null. */
	public static String otherPack() {
		return irisInstalled() ? IrisBridge.otherPack() : null;
	}

	/** Why the pack didn't load (Iris's error), or null. */
	public static String error() {
		return irisInstalled() ? IrisBridge.error() : null;
	}

	/** The pack's options, in its own order and sections. */
	public static List<Option> options() {
		if (options == null) {
			options = parse();
		}
		return options;
	}

	/** An option's value now: what's set in Iris's file for the pack, else its default. */
	public static String value(Option o) {
		String v = readValues().get(o.name());
		return v != null ? v : o.defaultValue();
	}

	/** Set an option (written to Iris's file for the pack; the pack reloads shortly after). */
	public static void set(Option o, String value) {
		Map<String, String> all = readValues();
		if (value.equals(o.defaultValue())) {
			all.remove(o.name());
		} else {
			all.put(o.name(), value);
		}
		writeValues(all);
		applyAt = System.nanoTime() + APPLY_DELAY_NS;
	}

	/** The presets: the pack's own (a map style each), then the player's. */
	public static List<Preset> presets() {
		if (builtIn == null) {
			builtIn = parseProfiles();
		}
		List<Preset> out = new ArrayList<>(builtIn);
		out.addAll(customPresets());
		return out;
	}

	/** The preset the look options are set to now, or null (changed since). */
	public static Preset current() {
		Map<String, String> now = values();
		for (Preset p : presets()) {
			boolean same = true;
			for (Option o : options()) {
				if (!QUALITY.contains(o.name()) && !now.get(o.name()).equals(p.values().getOrDefault(o.name(), o.defaultValue()))) {
					same = false;
					break;
				}
			}
			if (same) {
				return p;
			}
		}
		return null;
	}

	/** A universal option (quality or anti-aliasing), which presets leave alone. */
	public static boolean universal(Option o) {
		return QUALITY.contains(o.name());
	}

	/** The quality level the options are set to now ("High"), or null (set one by one). */
	public static String qualityLevel() {
		Map<String, String> now = values();
		for (var e : QUALITY_LEVELS.entrySet()) {
			if (e.getValue().entrySet().stream().allMatch(v -> v.getValue().equals(now.get(v.getKey())))) {
				return e.getKey();
			}
		}
		return null;
	}

	/** A quality level's options set; the pack reloads shortly after. */
	public static void setQualityLevel(String level) {
		Map<String, String> all = readValues();
		for (Option o : options()) {
			String v = QUALITY_LEVELS.get(level).get(o.name());
			if (v == null) {
				continue;
			}
			if (v.equals(o.defaultValue())) {
				all.remove(o.name());
			} else {
				all.put(o.name(), v);
			}
		}
		writeValues(all);
		applyAt = System.nanoTime() + APPLY_DELAY_NS;
	}

	/**
	 * The pack's anti-aliasing to Counter-Craft 2's setting (Off, FXAA, TAA: the Video tab's, one choice with shaders or
	 * without). The pack reloads shortly after if it changed.
	 */
	public static void syncAntiAliasing() {
		if (!irisInstalled()) {
			return;
		}
		String want = Integer.toString(dev.countercraft.client.options.CcOptions.antiAliasing().ordinal());
		Map<String, String> all = readValues();
		Option aa = options().stream().filter(o -> o.name().equals(AA)).findFirst().orElse(null);
		if (aa == null || want.equals(all.getOrDefault(AA, aa.defaultValue()))) {
			return;
		}
		if (want.equals(aa.defaultValue())) {
			all.remove(AA);
		} else {
			all.put(AA, want);
		}
		writeValues(all);
		applyAt = System.nanoTime() + APPLY_DELAY_NS;
	}

	/** The LOOK value for Biome-Based: the biome you're in picks the map (the pack blends them as you walk). */
	public static final String BIOME_BASED = "5";

	/** The presets follow the biome (LOOK 5) instead of one map. */
	public static boolean biomeBased() {
		return BIOME_BASED.equals(values().get(LOOK));
	}

	/**
	 * Biome-Based on (the other options kept), or off: the map of the biome you're in now stays. The pack reloads shortly
	 * after.
	 */
	public static void setBiomeBased(boolean on) {
		String look = on ? BIOME_BASED : hereLook();
		Map<String, String> all = readValues();
		all.put(LOOK, look);
		options().stream().filter(o -> o.name().equals(LOOK) && o.defaultValue().equals(look)).findFirst().ifPresent(o -> all.remove(LOOK));
		writeValues(all);
		applyAt = System.nanoTime() + APPLY_DELAY_NS;
	}

	/** The map Biome-Based gives the biome you're in (its preset's name), or null outside a world. */
	public static String hereName() {
		String look = hereLook();
		for (Preset p : presets()) {
			if (p.builtIn() && look.equals(p.values().get(LOOK))) {
				return p.name();
			}
		}
		return null;
	}

	/** The LOOK value of the map for the biome you're in (the pack's look_ lists; Cobblestone for the rest). */
	private static String hereLook() {
		var mc = net.minecraft.client.Minecraft.getInstance();
		String biome = mc.level == null || mc.player == null ? null
				: mc.level.getBiome(mc.player.blockPosition()).unwrapKey().map(k -> "BIOME_" + k.identifier().getPath().toUpperCase(Locale.ROOT))
						.orElse(null);
		String props = resource(RESOURCES + "/shaders/shaders.properties");
		if (biome != null && props != null) {
			for (String line : props.split("\\R")) {
				Matcher m = BIOME_LIST.matcher(line);
				if (m.find() && List.of(m.group(2).trim().split("\\s*,\\s*")).contains(biome)) {
					for (Preset p : presets()) {
						if (p.builtIn() && p.name().equals(langFile().getOrDefault("profile." + m.group(1), m.group(1)))) {
							return p.values().getOrDefault(LOOK, "0");
						}
					}
				}
			}
		}
		return "0";
	}

	/** A Biome-Based list in the pack's properties: {@code uniform.float.look_DUST2 = smooth(if(in(biome, BIOME_DESERT, ...}. */
	private static final Pattern BIOME_LIST = Pattern.compile("^uniform\\.float\\.look_([A-Z0-9]+)\\s*=.*?in\\(biome,([^)]*)\\)");

	/** The map style set now, by its preset's name ("Mirage"). */
	public static String lookName() {
		String look = values().get(LOOK);
		for (Preset p : presets()) {
			if (p.builtIn() && look != null && look.equals(p.values().get(LOOK))) {
				return p.name();
			}
		}
		return look;
	}

	/** A preset's look set (the quality options kept); the pack reloads shortly after. */
	public static void apply(Preset preset) {
		Map<String, String> all = readValues();
		for (Option o : options()) {
			if (QUALITY.contains(o.name())) {
				continue;
			}
			String v = preset.values().getOrDefault(o.name(), o.defaultValue());
			if (v.equals(o.defaultValue())) {
				all.remove(o.name());
			} else {
				all.put(o.name(), v);
			}
		}
		writeValues(all);
		applyAt = System.nanoTime() + APPLY_DELAY_NS;
	}

	/** The look now saved as one of the player's presets (replacing one of the same name); why it wasn't, or null. */
	public static String save(String name) {
		String n = name == null ? "" : name.strip();
		if (n.isEmpty()) {
			return "Name the preset first";
		}
		if (n.length() > NAME_MAX) {
			return "That name is too long (" + NAME_MAX + " letters at most)";
		}
		for (Preset p : presets()) {
			if (p.builtIn() && p.name().equalsIgnoreCase(n)) {
				return n + " is one of the pack's presets: pick another name";
			}
		}
		Map<String, String> look = new LinkedHashMap<>();
		values().forEach((k, v) -> {
			if (!QUALITY.contains(k)) {
				look.put(k, v);
			}
		});
		List<Preset> mine = new ArrayList<>(customPresets());
		mine.removeIf(p -> p.name().equalsIgnoreCase(n));
		mine.add(new Preset(n, look, false));
		writeCustom(mine);
		return null;
	}

	/** One of the player's presets deleted. */
	public static void delete(Preset preset) {
		List<Preset> mine = new ArrayList<>(customPresets());
		mine.removeIf(p -> p.name().equals(preset.name()));
		writeCustom(mine);
	}

	/** Every option's value now (its default unless set). */
	private static Map<String, String> values() {
		Map<String, String> set = readValues();
		Map<String, String> out = new LinkedHashMap<>();
		for (Option o : options()) {
			out.put(o.name(), set.getOrDefault(o.name(), o.defaultValue()));
		}
		return out;
	}

	private static final com.google.gson.Gson GSON = new com.google.gson.GsonBuilder().setPrettyPrinting().create();

	private static Path presetsFile() {
		return FabricLoader.getInstance().getConfigDir().resolve("countercraft_shader_presets.json");
	}

	private static List<Preset> customPresets() {
		List<Preset> out = new ArrayList<>();
		Path f = presetsFile();
		if (!Files.isRegularFile(f)) {
			return out;
		}
		try {
			var root = GSON.fromJson(Files.readString(f, StandardCharsets.UTF_8), com.google.gson.JsonObject.class);
			for (var e : root.getAsJsonArray("presets")) {
				var o = e.getAsJsonObject();
				Map<String, String> v = new LinkedHashMap<>();
				for (var kv : o.getAsJsonObject("values").entrySet()) {
					v.put(kv.getKey(), kv.getValue().getAsString());
				}
				out.add(new Preset(o.get("name").getAsString(), v, false));
			}
		} catch (IOException | RuntimeException e) {
			CounterCraft.LOG.warn("[countercraft] shader presets not read: {}", e.toString());
		}
		return out;
	}

	private static void writeCustom(List<Preset> presets) {
		var list = new com.google.gson.JsonArray();
		for (Preset p : presets) {
			var o = new com.google.gson.JsonObject();
			o.addProperty("name", p.name());
			var v = new com.google.gson.JsonObject();
			p.values().forEach(v::addProperty);
			o.add("values", v);
			list.add(o);
		}
		var root = new com.google.gson.JsonObject();
		root.add("presets", list);
		try {
			Files.createDirectories(presetsFile().getParent());
			Files.writeString(presetsFile(), GSON.toJson(root), StandardCharsets.UTF_8);
		} catch (IOException e) {
			CounterCraft.LOG.warn("[countercraft] shader presets not saved: {}", e.toString());
		}
	}

	private static final Pattern PROFILE = Pattern.compile("^\\s*profile\\.([A-Za-z0-9_]+)\\s*=(.*)$");

	/** The pack's profiles (shaders.properties: {@code profile.NAME = OPTION=value TOGGLE !TOGGLE}), named from its language file. */
	private static List<Preset> parseProfiles() {
		List<Preset> out = new ArrayList<>();
		String props = resource(RESOURCES + "/shaders/shaders.properties");
		if (props == null) {
			return out;
		}
		Map<String, String> lang = langFile();
		for (String line : props.split("\\R")) {
			Matcher m = PROFILE.matcher(line);
			if (!m.matches()) {
				continue;
			}
			Map<String, String> v = new LinkedHashMap<>();
			for (String token : m.group(2).trim().split("\\s+")) {
				int eq = Math.max(token.indexOf('='), token.indexOf(':'));
				if (eq > 0) {
					v.put(token.substring(0, eq), token.substring(eq + 1));
				} else if (token.startsWith("!")) {
					v.put(token.substring(1), "false");
				} else if (!token.isEmpty()) {
					v.put(token, "true");
				}
			}
			out.add(new Preset(lang.getOrDefault("profile." + m.group(1), m.group(1)), v, true));
		}
		return out;
	}

	/** Every option back to the pack's own value. */
	public static void reset() {
		writeValues(new LinkedHashMap<>());
		applyAt = System.nanoTime() + APPLY_DELAY_NS;
		syncAntiAliasing();
	}

	private static Map<String, String> readValues() {
		Map<String, String> out = new LinkedHashMap<>();
		Path f = optionsFile();
		if (!Files.isRegularFile(f)) {
			return out;
		}
		Properties p = new Properties();
		try (Reader r = Files.newBufferedReader(f, StandardCharsets.UTF_8)) {
			p.load(r);
		} catch (IOException e) {
			return out;
		}
		for (String k : p.stringPropertyNames()) {
			out.put(k, p.getProperty(k).trim());
		}
		return out;
	}

	private static void writeValues(Map<String, String> values) {
		Path f = optionsFile();
		try {
			Files.createDirectories(f.getParent());
			try (Writer w = Files.newBufferedWriter(f, StandardCharsets.UTF_8)) {
				for (var e : values.entrySet()) {
					w.write(e.getKey() + "=" + e.getValue() + "\n");
				}
			}
		} catch (IOException e) {
			CounterCraft.LOG.warn("[countercraft] CC2 Shaders options not saved: {}", e.toString());
		}
	}

	private static final Pattern DEFINE = Pattern.compile("^\\s*(//)?\\s*#define\\s+([A-Za-z_][A-Za-z0-9_]*)(?:\\s+([^\\s/]+))?\\s*(?://(.*))?$");
	private static final Pattern CONST = Pattern.compile("^\\s*const\\s+\\w+\\s+([A-Za-z_][A-Za-z0-9_]*)\\s*=\\s*([^;]+);\\s*//(.*)$");
	private static final Pattern LIST = Pattern.compile("\\[([^\\]]*)\\]");
	private static final Pattern SECTION = Pattern.compile("^\\s*//\\s*([a-z][a-z ]*)$");

	/** The options from the pack's settings file, as Iris finds them (a value list in brackets, or a commented toggle). */
	private static List<Option> parse() {
		List<Option> out = new ArrayList<>();
		String settings = resource(RESOURCES + "/shaders/lib/settings.glsl");
		if (settings == null) {
			return out;
		}
		Map<String, String> lang = langFile();
		String section = "";
		for (String line : settings.split("\\R")) {
			Matcher s = SECTION.matcher(line);
			if (s.matches()) {
				section = s.group(1).trim().replace("the ", "").toUpperCase(Locale.ROOT);
				continue;
			}
			Matcher c = CONST.matcher(line);
			if (c.matches()) {
				Matcher l = LIST.matcher(c.group(3));
				if (l.find()) {
					out.add(option(c.group(1), section, List.of(l.group(1).trim().split("\\s+")), c.group(2).trim(), false, lang));
				}
				continue;
			}
			Matcher d = DEFINE.matcher(line);
			if (!d.matches() || d.group(4) == null || d.group(2).startsWith("CC2_")) {
				continue;
			}
			Matcher l = LIST.matcher(d.group(4));
			if (d.group(3) != null && l.find()) {
				out.add(option(d.group(2), section, List.of(l.group(1).trim().split("\\s+")), d.group(3), false, lang));
			} else if (d.group(3) == null) {
				out.add(option(d.group(2), section, List.of("true", "false"), d.group(1) == null ? "true" : "false", true, lang));
			}
		}
		return out;
	}

	private static Map<String, String> langFile() {
		Map<String, String> lang = new LinkedHashMap<>();
		String file = resource(RESOURCES + "/shaders/lang/en_US.lang");
		if (file != null) {
			for (String line : file.split("\\R")) {
				int eq = line.indexOf('=');
				if (eq > 0) {
					lang.put(line.substring(0, eq).trim(), line.substring(eq + 1).trim());
				}
			}
		}
		return lang;
	}

	private static Option option(String name, String section, List<String> values, String def, boolean toggle, Map<String, String> lang) {
		return new Option(name, lang.getOrDefault("option." + name, name), section, values, def, toggle);
	}

	private static String resource(String path) {
		try (InputStream in = CcShaders.class.getClassLoader().getResourceAsStream(path)) {
			return in == null ? null : new String(in.readAllBytes(), StandardCharsets.UTF_8);
		} catch (IOException e) {
			return null;
		}
	}
}
