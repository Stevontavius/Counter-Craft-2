// The sun, the sky and the ambient light, in linear HDR, by map style (LOOK). Each style is a CS:GO map's daylight,
// matched to screenshots of the map: the colour of its sky (overhead and at the horizon), of one surface in sun and in
// shade (the sun's colour against the shade's), of its haze, and how colourful it reads. Colours read off pictures; nothing
// is taken from CS:GO's files. LOOK 0-4 is one map; LOOK 5 (Biome-Based) blends them by the biome you're in.
#ifndef CC2_COMMON
#define CC2_COMMON

uniform float sunAngle; // 0 sunrise, 0.25 noon, 0.5 sunset, 0.75 midnight
uniform float rainStrength;
uniform float frameTimeCounter;
uniform float viewWidth;
uniform float viewHeight;
uniform float near;
uniform float far;
uniform float nightVision;
uniform float blindness;
uniform int isEyeInWater;
uniform ivec2 eyeBrightnessSmooth;
uniform vec3 cameraPosition;
uniform vec3 sunPosition;
uniform vec3 shadowLightPosition;
uniform vec3 fogColor;
uniform mat4 gbufferModelView;
uniform mat4 gbufferModelViewInverse;
uniform mat4 gbufferProjection;
uniform mat4 gbufferProjectionInverse;
// a C4's shockwave (Counter-Craft 2 sets these; all zero when there's none): the bomb camera-relative (world axes) and
// the front's radius; the strength, seconds since it went off, the band's width, 1 while there's one; the dust's
// density per block, the radius it has reached, the light where you are, how far the sky burns (a survival bomb's);
// the dust's colour as lit where you are (the dimension's: the Nether's biome's ash, the End's blocks'); the burning
// sky's colour (the Overworld's orange, the Nether's deep red, black in the End: it leaves the sky be)
uniform vec4 cc_waveCentre;
uniform vec4 cc_waveParams;
uniform vec4 cc_waveFog;
uniform vec4 cc_waveDust;
uniform vec4 cc_waveBurn;
// an End flash (Counter-Craft 2): x its glow's brightness in the sky, y the light it casts (0..1)
uniform vec4 cc_endFlash;
// Minecraft's own day (Counter-Craft 2, from its environment attributes): x the daylight (its sky light: 0 at night .. 1
// by day), y the golden hour (its sunrise / sunset glow's strength); that glow's colour (sRGB)
uniform vec4 cc_sky;
uniform vec4 cc_sunset;
// Minecraft's fog (Counter-Craft 2): its environment's start and end (blocks), 1 while that's blindness, darkness or
// powder snow (fogging to its own colour)
uniform vec4 cc_fog;

vec3 toLinear(vec3 c) {
	return pow(max(c, 0.0), vec3(2.2));
}

vec3 toSrgb(vec3 c) {
	return pow(max(c, 0.0), vec3(1.0 / 2.2));
}

float luma(vec3 c) {
	return dot(c, vec3(0.2126, 0.7152, 0.0722));
}

/**
 * 1 by day, 0 at night: Minecraft's own daylight (its sky light), so the pack's day ends and starts when Minecraft's does
 * (its sky keeps glowing a while after the sun has set; working it out from the sun's height went dark too soon).
 */
float dayFactor() {
	return clamp(cc_sky.x, 0.0, 1.0);
}

/** The golden hour: Minecraft's sunrise / sunset glow (0 with the sun high and at night, 1 with it on the horizon). */
float sunsetFactor() {
	return clamp(cc_sky.y, 0.0, 1.0);
}

/** That glow's colour as a light's (its hue, brightest channel 1): Minecraft's, golden turning red as the sun sets. */
vec3 sunsetHue() {
	return cc_sunset.rgb / max(max(cc_sunset.r, cc_sunset.g), max(cc_sunset.b, 1e-3));
}

// The maps' weights. One map: 1 for it, 0 for the rest. Biome-Based: the biome's (shaders.properties' look_ uniforms,
// eased over a few seconds as you cross from one biome into another), Cobblestone for the rest; in the dripstone caves
// Dust II's dry light turns to Mirage's warm by your torches; a cherry grove's daylight is warmer, the mushroom fields'
// shade neutral.
#if LOOK == 5
uniform float look_DUST2;
uniform float look_NUKE;
uniform float look_MIRAGE;
uniform float look_ANCIENT;
uniform float look_dripstone;
uniform float look_cherry;
uniform float look_mushroom;
#define W_TORCH (min(look_dripstone, look_DUST2) * clamp(float(eyeBrightnessSmooth.x) / 160.0, 0.0, 1.0))
#define W_SUM max(1.0, look_DUST2 + look_NUKE + look_MIRAGE + look_ANCIENT)
#define W_DUST2 ((look_DUST2 - W_TORCH) / W_SUM)
#define W_NUKE (look_NUKE / W_SUM)
#define W_MIRAGE ((look_MIRAGE + W_TORCH) / W_SUM)
#define W_ANCIENT (look_ANCIENT / W_SUM)
#define LOOK_WARMER look_cherry
#define LOOK_NEUTRAL_SHADE look_mushroom
#else
#define W_DUST2 (LOOK == 1 ? 1.0 : 0.0)
#define W_NUKE (LOOK == 2 ? 1.0 : 0.0)
#define W_MIRAGE (LOOK == 3 ? 1.0 : 0.0)
#define W_ANCIENT (LOOK == 4 ? 1.0 : 0.0)
#define LOOK_WARMER 0.0
#define LOOK_NEUTRAL_SHADE 0.0
#endif
#define W_COBBLESTONE max(0.0, 1.0 - W_DUST2 - W_NUKE - W_MIRAGE - W_ANCIENT)
/** A palette value: Cobblestone's, Dust II's, Nuke's, Mirage's, Ancient's, by the weights. */
#define PAL(c, d, n, m, a) ((c) * W_COBBLESTONE + (d) * W_DUST2 + (n) * W_NUKE + (m) * W_MIRAGE + (a) * W_ANCIENT)

// LOOK_SUN: the sun; LOOK_SKY_LIGHT: the shade's light from the sky (an upward face); LOOK_GROUND: light bounced off
// the sunlit ground (a downward face). The sun against the shade comes from the same floor in sun and in shadow in the
// screenshots (sunlit over shaded, per colour: Dust II 4.7 / 3.6 / 2.6, Mirage 5.9 / 4.6 / 2.8: the shade is bluer;
// Ancient 8.8 / 7.6 / 8.5: deep, mossy, not blue). LOOK_SKY_TOP / LOOK_SKY_MID / LOOK_SKY_HORIZON: the sky as the
// screen shows it (sRGB 0-255) about 37 and 25 degrees up, and at the horizon; LOOK_HAZE: how thick the air is;
// LOOK_CLOUDS: how much the clouds show; then the colour grade: LOOK_TINT (white balance), LOOK_SATURATION, LOOK_FOLIAGE
// (greens: their saturation, how far toward olive, their brightness), LOOK_CONTRAST, LOOK_LIFT (the black level).
// PALETTE (from the look-dev palette table)
// 0 Cobblestone: a deep blue sky, a warm sun, dark blue-grey shade, olive grass
// 1 Dust II: dry and sunlit: a clear pale sky, warm at the horizon, a strong warm sun, blue-grey shade, soft colour
// 2 Nuke: a deep blue sky, a near-white sun, cool blue shade, clean
// 3 Mirage: a golden sun, cool shade, warm light bounced off the sandstone, a clear sky going white at the horizon
// 4 Ancient: humid jungle air: a misty grey-green sky, sunlight hard against deep mossy shade (not blue), muted colour
#define LOOK_SUN PAL(vec3(1.162, 0.936, 0.548), vec3(1.34, 1.06, 0.68), vec3(1.099, 0.926, 0.623), vec3(1.142, 0.906, 0.509), vec3(0.82, 0.77, 0.61))
#define LOOK_SKY_LIGHT PAL(vec3(0.193, 0.252, 0.353), vec3(0.24, 0.3, 0.4), vec3(0.168, 0.258, 0.445), vec3(0.23, 0.273, 0.404), vec3(0.105, 0.105, 0.09))
#define LOOK_GROUND PAL(vec3(0.12, 0.11, 0.09), vec3(0.24, 0.2, 0.15), vec3(0.26, 0.25, 0.23), vec3(0.24, 0.18, 0.11), vec3(0.08, 0.08, 0.05))
#define LOOK_SKY_TOP PAL(vec3(84.0, 127.0, 176.0), vec3(128.0, 165.0, 205.0), vec3(72.0, 104.0, 140.0), vec3(129.0, 169.0, 199.0), vec3(101.0, 116.0, 121.0))
#define LOOK_SKY_MID PAL(vec3(118.0, 172.0, 234.0), vec3(152.0, 184.0, 214.0), vec3(111.0, 144.0, 180.0), vec3(162.0, 214.0, 252.0), vec3(122.0, 135.0, 133.0))
#define LOOK_SKY_HORIZON PAL(vec3(170.0, 200.0, 232.0), vec3(198.0, 204.0, 206.0), vec3(140.0, 165.0, 190.0), vec3(201.0, 201.0, 202.0), vec3(148.0, 157.0, 150.0))
#define LOOK_HAZE PAL(0.8, 0.6, 1.2, 1.0, 1.6)
#define LOOK_CLOUDS PAL(0.6, 0.15, 0.55, 0.35, 0.3)
#define LOOK_TINT PAL(vec3(1.02, 1.0, 0.95), vec3(1.04, 1.0, 0.93), vec3(1.0, 1.0, 1.0), vec3(1.07, 1.0, 0.92), vec3(1.03, 1.0, 0.9))
#define LOOK_SATURATION PAL(0.97, 0.82, 0.95, 1.05, 0.85)
#define LOOK_FOLIAGE PAL(vec3(0.9, 0.65, 1.15), vec3(0.7, 0.55, 1.0), vec3(0.75, 0.4, 1.0), vec3(0.8, 0.5, 1.05), vec3(0.7, 0.45, 0.95))
#define LOOK_CONTRAST PAL(1.04, 1.04, 1.0, 1.04, 1.06)
#define LOOK_LIFT PAL(0.0, 0.0, 0.02, 0.0, 0.0)
// END PALETTE

// The Nether's and the End's own looks, in the maps' manner (a key light against coloured shade, haze, a grade) but in
// their own light, no map's daylight:
// - the End: a pale, faintly warm light from its sun, which stands high overhead (the End's clock is stopped at noon),
//   casting the shadows, against violet shade (the maps' blue shade, in the End's colour) and a dim bounce off the end
//   stone; its sky Minecraft's own (the End sky's noise, as dark as Minecraft draws it) over a violet glow low down;
// - the Nether: no sun; its air (Minecraft's fog colour, the biome's: the wastes' and the crimson forest's red, the
//   warped forest's violet, the soul sand valley's teal, the basalt deltas' grey) lights it softly from above and fills
//   the distance, and the lava seas' warm glow comes up from below.
// Each has its own grade: white balance, saturation, contrast; no foliage shift, no lift.
#if defined END
#define END_LIGHT vec3(0.52, 0.49, 0.44)
#define END_SHADE vec3(0.13, 0.09, 0.22)
// (the void's violet light, coming up from below)
#define END_GROUND vec3(0.10, 0.06, 0.14)
#define END_SKY_TOP vec3(9.0, 5.0, 20.0)
#define END_SKY_HORIZON vec3(72.0, 36.0, 112.0)
#define END_VOID vec3(40.0, 14.0, 62.0)
// how bright the nebula is (linear)
#define END_NEBULA 0.16
// an End flash's light at its brightest (its glow's violet), from the sky above
#define END_FLASH_LIGHT vec3(0.10, 0.06, 0.16)
#endif
#if defined NETHER || defined END
#undef LOOK_TINT
#undef LOOK_SATURATION
#undef LOOK_FOLIAGE
#undef LOOK_CONTRAST
#undef LOOK_LIFT
#define LOOK_FOLIAGE vec3(1.0, 0.0, 1.0)
#define LOOK_LIFT 0.0
#if defined END
#define LOOK_TINT vec3(1.0, 0.98, 1.04)
#define LOOK_SATURATION 1.12
#define LOOK_CONTRAST 1.08
#else
#define LOOK_TINT vec3(1.03, 1.0, 0.96)
#define LOOK_SATURATION 1.04
#define LOOK_CONTRAST 1.06
#endif
#endif

/** The direct light: the map's sun (golden low down), a dim cool moon at night, dulled by rain. */
vec3 sunLightColor() {
	float warmth = SUN_WARMTH + 0.15 * LOOK_WARMER;
	vec3 sun = LOOK_SUN * vec3(1.0 + 0.25 * warmth, 1.0, 1.0 - 0.6 * warmth);
	vec3 day = mix(sun, sunsetHue() * LOOK_SUN.r, sunsetFactor());
	vec3 moon = vec3(0.30, 0.37, 0.55) * 0.045;
	return mix(moon, day, dayFactor()) * SUN_INTENSITY * (1.0 - rainStrength * 0.8);
}

/**
 * A sky colour from the map's (sRGB 0-255, as the screenshot shows it) to linear light: the map's own grade undone, so the
 * sky comes out on the screen as measured; then the Sky Color option.
 */
vec3 lookSky(vec3 srgb255) {
	vec3 c = (srgb255 / 255.0 - LOOK_LIFT) / (1.0 - LOOK_LIFT);
	c = (c - 0.5) / LOOK_CONTRAST + 0.5;
	c = luma(c) + (c - luma(c)) / LOOK_SATURATION;
	c = toLinear(clamp(c, 0.0, 1.0)) / LOOK_TINT;
	return max(mix(vec3(luma(c)), c, SKY_SATURATION), 0.0);
}

/** A stop of the day sky (night: {@code night}), greyed by rain. */
vec3 skyStop(vec3 srgb255, vec3 night) {
	vec3 c = mix(night, lookSky(srgb255), dayFactor());
	return mix(c, vec3(luma(c)) * 0.7, rainStrength * 0.85);
}

/** The sky about 37 degrees up (the top of the picture). */
vec3 skyTop() {
	return skyStop(LOOK_SKY_TOP, vec3(0.003, 0.005, 0.012));
}

/** The sky about 25 degrees up. */
vec3 skyMid() {
	return skyStop(LOOK_SKY_MID, vec3(0.006, 0.009, 0.020));
}

/**
 * The horizon; {@code glow} (0..1): how much of the golden hour it has, most on the sun's side, as Minecraft's own sunrise
 * and sunset colour it (its colour, landing on the screen as Minecraft draws it).
 */
vec3 skyHorizon(float glow) {
	vec3 c = mix(vec3(0.012, 0.016, 0.030), lookSky(LOOK_SKY_HORIZON), dayFactor());
	// Minecraft's golden hour over it, as bright as Minecraft draws it however far the daylight has faded (it peaks
	// with the sun on the horizon, the daylight half gone)
	c = mix(c, lookSky(cc_sunset.rgb * 255.0), sunsetFactor() * 0.9 * glow);
	return mix(c, vec3(luma(c)) * 0.75, rainStrength * 0.85);
}

/**
 * The sky in a world-space direction: the map's paler horizon low down, its deeper upper blue from about 15 degrees up
 * all round, deeper still overhead, darker below. (CS:GO's 25 degree stop, a lighter, more saturated blue, read as a
 * band, a ring round the view looking up: the deeper blue goes all the way round instead.) In the golden hour the
 * horizon takes Minecraft's sunset colour, all round but most toward the sun.
 */
vec3 skyColorDir(vec3 worldDir) {
	float h = worldDir.y;
	vec3 sunDir = normalize(mat3(gbufferModelViewInverse) * sunPosition);
	vec2 across = worldDir.xz / max(length(worldDir.xz), 1e-4);
	vec2 sunFlat = sunDir.xz / max(length(sunDir.xz), 1e-4);
	float glow = 0.25 + 0.75 * pow(max(dot(across, sunFlat), 0.0), 1.5);
	if (h < 0.0) {
		return skyHorizon(glow) * mix(1.0, 0.45, clamp(-h * 2.5, 0.0, 1.0));
	}
	vec3 top = skyTop();
	// the sun low (sunrise, sunset): the low sun lights the whole sky, so the upper sky is lighter too (it read too dark
	// against the bright horizon with the sun in view)
	top = mix(top, mix(skyMid(), skyHorizon(glow), 0.35), sunsetFactor() * 0.6);
	vec3 c = mix(skyHorizon(glow), top, smoothstep(0.0, 0.26, h));
	return mix(c, top * vec3(0.72, 0.80, 0.95), smoothstep(0.60, 1.0, h));
}

/**
 * Ambient light by the surface's facing (world space): the map's shade light from the sky above, its bounce light off the
 * sunlit ground below; warmer at sunset.
 */
vec3 ambientLight(vec3 worldNormal) {
	vec3 sky = mix(vec3(0.004, 0.005, 0.010), LOOK_SKY_LIGHT, dayFactor());
	sky *= mix(vec3(1.0), vec3(1.12, 0.92, 0.80), sunsetFactor() * 0.6);
	sky = mix(sky, vec3(luma(sky)), max(rainStrength * 0.5, LOOK_NEUTRAL_SHADE));
	vec3 ground = LOOK_GROUND * mix(0.06, 1.0, dayFactor()) * (1.0 - rainStrength * 0.6);
	return mix(ground, sky, worldNormal.y * 0.5 + 0.5) * AMBIENT_INTENSITY;
}

#if defined NETHER || defined END
#if defined NETHER
/** The Nether's air as a light's colour: Minecraft's fog colour (the biome's), its hue only, partway. */
vec3 netherAir() {
	vec3 f = max(fogColor, vec3(1e-4));
	return mix(vec3(1.0), f / max(f.r, max(f.g, f.b)), 0.35);
}
#endif

/** The Nether's or the End's ambient light by the surface's facing (world space): from above, and from below. */
vec3 dimAmbient(vec3 worldNormal) {
	float up = worldNormal.y * 0.5 + 0.5;
#if defined NETHER
	vec3 air = netherAir();
	return mix(vec3(0.27, 0.14, 0.07) * mix(vec3(1.0), air, 0.5), vec3(0.20, 0.17, 0.15) * air, up) * AMBIENT_INTENSITY;
#else
	return (mix(END_GROUND, END_SHADE, up) + END_FLASH_LIGHT * cc_endFlash.y * up) * AMBIENT_INTENSITY;
#endif
}
#endif

vec3 screenToView(vec2 uv, float depth) {
	vec4 p = gbufferProjectionInverse * vec4(vec3(uv, depth) * 2.0 - 1.0, 1.0);
	return p.xyz / p.w;
}

float hash12(vec2 p) {
	return fract(sin(dot(p, vec2(12.9898, 78.233))) * 43758.5453);
}

/** The C4's dust, lit as where you are (glowing with the fire while the sky burns), as the screen shows it. */
vec3 waveDust() {
	return lookSky(cc_waveDust.rgb * 255.0);
}

/** How much of the C4's dust a line of sight from the camera crosses ({@code dir}: unit, world axes), up to {@code len}. */
float waveHaze(vec3 dir, float len) {
	if (cc_waveParams.w < 0.5 || cc_waveFog.x <= 0.0) {
		return 0.0;
	}
	vec3 c = cc_waveCentre.xyz;
	float b = dot(dir, c);
	float disc = b * b - (dot(c, c) - cc_waveFog.y * cc_waveFog.y);
	if (disc <= 0.0) {
		return 0.0;
	}
	float q = sqrt(disc);
	return 1.0 - exp(-cc_waveFog.x * max(0.0, min(b + q, len) - max(b - q, 0.0)));
}

#if defined END
float hash13(vec3 p) {
	p = fract(p * 0.1031);
	p += dot(p, p.zyx + 31.32);
	return fract((p.x + p.y) * p.z);
}

/** Smooth value noise (0..1). */
float noise3(vec3 p) {
	vec3 i = floor(p);
	vec3 f = fract(p);
	f = f * f * (3.0 - 2.0 * f);
	return mix(mix(mix(hash13(i), hash13(i + vec3(1, 0, 0)), f.x), mix(hash13(i + vec3(0, 1, 0)), hash13(i + vec3(1, 1, 0)), f.x), f.y),
			mix(mix(hash13(i + vec3(0, 0, 1)), hash13(i + vec3(1, 0, 1)), f.x), mix(hash13(i + vec3(0, 1, 1)), hash13(i + vec3(1, 1, 1)), f.x), f.y), f.z);
}

float fbm(vec3 p) {
	float v = 0.0;
	float a = 0.5;
	for (int i = 0; i < 4; i++) {
		v += a * noise3(p);
		p = p * 2.03 + 17.1;
		a *= 0.5;
	}
	return v;
}

/** The End's air: a violet glow low down, deep indigo overhead, and the void below glowing up faintly. */
vec3 endAir(vec3 worldDir) {
	float h = worldDir.y;
	if (h < 0.0) {
		return mix(lookSky(END_SKY_HORIZON), lookSky(END_VOID), smoothstep(0.0, 0.6, -h));
	}
	return mix(lookSky(END_SKY_HORIZON), lookSky(END_SKY_TOP), smoothstep(0.0, 0.6, h));
}

/**
 * The End's sky: its air, a nebula (violet and magenta clouds in a band across the sky, slowly drifting) and stars (a
 * few bright, most faint, twinkling), Minecraft's own End sky drawn over it (skytextured).
 */
vec3 endSky(vec3 worldDir) {
	vec3 col = endAir(worldDir);
	float band = exp(-pow(dot(worldDir, normalize(vec3(0.42, 0.62, 0.66))) * 2.4, 2.0));
	float n = fbm(worldDir * 2.2 + vec3(frameTimeCounter * 0.004, 0.0, 0.0));
	float detail = fbm(worldDir * 6.0 + 7.3);
	float cloud = smoothstep(0.42, 0.85, n * 0.75 + detail * 0.35) * band;
	vec3 tint = mix(vec3(0.55, 0.20, 0.95), vec3(0.95, 0.35, 0.75), smoothstep(0.3, 0.8, detail));
	col += toLinear(tint) * cloud * END_NEBULA;
	vec3 grid = worldDir * 220.0;
	vec3 cell = floor(grid);
	float r = hash13(cell);
	if (r > 0.9965) {
		float star = smoothstep(0.55, 0.0, length(grid - cell - 0.5)) * (0.35 + 0.65 * fract(r * 977.0));
		star *= 0.7 + 0.3 * sin(frameTimeCounter * (1.5 + 3.0 * fract(r * 311.0)) + r * 100.0);
		col += vec3(0.85, 0.80, 1.0) * star * 0.22 * (1.0 - cloud * 0.6);
	}
	return col;
}
#endif

/**
 * The air in a direction: the sky without the sun's own glow (what far things fade into, composite: with the glow they
 * lit up where the sun was behind a hill), a survival C4's burning orange once its front has reached you and its dust
 * (Counter-Craft 2's ShockwaveFx: the same colours as without shaders).
 */
vec3 skyAir(vec3 worldDir) {
#if defined END
	return mix(endAir(worldDir), waveDust(), waveHaze(worldDir, 1e6));
#elif defined NETHER
	// the Nether's air: Minecraft's fog colour (the biome's; a C4's dust and its deep red burning sky are in it:
	// Counter-Craft 2's ShockwaveFx)
	return toLinear(fogColor);
#else
	vec3 col = skyColorDir(worldDir);
	float o = 0.7 * cc_waveFog.w;
	if (o > 0.0) {
		col = mix(col, lookSky(cc_waveBurn.rgb * 255.0), o);
	}
	return mix(col, waveDust(), waveHaze(worldDir, 1e6));
#endif
}

/**
 * The sky in a direction as the sky pass draws it: the air ({@link skyAir}) and the glow round the sun (broad and warm
 * on its side of the sky while it's low); the End's its nebula and stars.
 */
vec3 skyLook(vec3 worldDir) {
#if defined END
	return mix(endSky(worldDir), waveDust(), waveHaze(worldDir, 1e6));
#elif defined NETHER
	return skyAir(worldDir);
#else
	vec3 sunDir = normalize(mat3(gbufferModelViewInverse) * sunPosition);
	float mu = max(dot(worldDir, sunDir), 0.0);
	vec3 glow = sunLightColor() * ((pow(mu, 6.0) * 0.06 + pow(mu, 48.0) * 0.22) * max(dayFactor(), sunsetFactor()) + pow(mu, 3.0) * 0.14 * sunsetFactor());
	float dust = waveHaze(worldDir, 1e6);
	return skyAir(worldDir) + glow * (1.0 - dust) * (1.0 - 0.7 * cc_waveFog.w);
#endif
}

/** How much of Minecraft's own fog a line of sight {@code dist} blocks long has (linear, as Minecraft's). */
float mcFog(float dist) {
	return clamp((dist - cc_fog.x) / max(cc_fog.y - cc_fog.x, 1.0), 0.0, 1.0);
}

/**
 * The air over {@code col} (linear), something {@code dist} blocks away in direction {@code worldDir}: what's behind it,
 * the air in its direction (darker below the horizon, as the sky is there; not the sun's glow: far hills lit up with it
 * where the sun was behind them), so far things fade into the very sky that's round them, and Minecraft's own fog (its
 * environment's: the weather, the biome, the Nether's and the End's air) into the same air (not under water: the water's
 * murk is its); with {@code edge}, the edge of the render distance melting into the sky (the terrain's; the clouds reach on
 * past it). {@code clear}: how much of the pixel is the thing itself (faint stuff drawn in front of it keeps its colour).
 * Then blindness, darkness and powder snow (Minecraft's fog, in its own colour); a C4's dust along the line of sight
 * (with {@code dust}: over the open sky, the sky has it already); and the murk round the eye under water or in lava.
 */
vec3 airOver(vec3 col, vec3 worldDir, float dist, bool edge, float clear, bool dust) {
#if defined NETHER
	float amount = 1.0 - exp(-dist * 0.012 * FOG_DENSITY);
#elif defined END
	float amount = 1.0 - exp(-dist * 0.007 * FOG_DENSITY);
#else
	float amount = (1.0 - exp(-dist * 0.0016 * LOOK_HAZE * FOG_DENSITY)) * 0.85;
#endif
	if (isEyeInWater == 0 && cc_fog.z < 0.5) {
		amount = max(amount, mcFog(dist));
	}
	if (edge) {
		amount = max(amount, smoothstep(far * 0.72, far, dist));
	}
	col = mix(col, skyAir(worldDir), clamp(amount, 0.0, 1.0) * clear);
	if (isEyeInWater == 0 && cc_fog.z > 0.5) {
		col = mix(col, toLinear(fogColor), mcFog(dist));
	}
	if (dust) {
		col = mix(col, waveDust(), waveHaze(worldDir, dist));
	}
	if (isEyeInWater == 1) {
		col = mix(col, vec3(0.010, 0.045, 0.060) * (0.3 + dayFactor()), 1.0 - exp(-dist * 0.07));
	} else if (isEyeInWater == 2) {
		col = mix(col, vec3(0.9, 0.25, 0.02), 1.0 - exp(-dist * 0.8));
	}
	return col;
}

#endif
