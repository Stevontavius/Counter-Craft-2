// CC2 Shaders: Counter-Craft 2's own shaders, styled after CS:GO's sunny maps (written for Counter-Craft 2; nothing
// in them is Valve's). Every option here is also on Counter-Craft 2's Shaders page.
#ifndef CC2_SETTINGS
#define CC2_SETTINGS

// The map style: whose daylight (lib/common.glsl): Cobblestone, Dust II, Nuke, Mirage, Ancient, or 5: Biome-Based (the
// biome you're in picks). The presets (shaders.properties' profiles) pick it; every other option below is relative to
// it (1.00 / 0.00: the map as it is).
#define LOOK 0 // [0 1 2 3 4 5]

// lighting
#define SUN_INTENSITY 1.00 // [0.50 0.75 1.00 1.25 1.50 1.75 2.00]
#define SUN_WARMTH 0.00 // [-0.30 -0.20 -0.10 0.00 0.10 0.20 0.30]
#define AMBIENT_INTENSITY 1.00 // [0.50 0.75 1.00 1.25 1.50 2.00]
#define BLOCK_LIGHT 1.00 // [0.50 0.75 1.00 1.25 1.50 2.00]
const float sunPathRotation = -25.0; // [-45.0 -35.0 -25.0 -15.0 0.0 15.0 25.0 35.0]

// sky
#define SKY_SATURATION 1.00 // [0.50 0.75 1.00 1.25 1.50]
#define FOG_DENSITY 1.00 // [0.00 0.50 1.00 1.50 2.00]
#define CLOUDS // Minecraft's clouds in the sky (off: a clear sky)

// shadows
#define SHADOWS // the sun's shadows
const int shadowMapResolution = 2048; // [1024 2048 3072 4096]
const float shadowDistance = 128.0; // [64.0 96.0 128.0 160.0 192.0 256.0]
#define SHADOW_SOFTNESS 1.00 // [0.50 1.00 1.50 2.00 3.00]

// surfaces
#define DETAIL_BUMP 1.00 // [0.00 0.50 1.00 1.50 2.00 3.00]
#define SSAO // ambient occlusion in corners and under ledges
#define AO_STRENGTH 1.00 // [0.00 0.50 1.00 1.50 2.00]
#define WATER_REFLECTIONS // the sky in the water, the sun glinting off it
const float ambientOcclusionLevel = 1.0; // Minecraft's own smooth-lighting shade [0.0 0.5 1.0]

// the image
#define EXPOSURE 1.00 // [0.60 0.70 0.80 0.90 1.00 1.10 1.20 1.40 1.60]
#define CONTRAST 1.00 // [0.80 0.85 0.90 0.95 1.00 1.05 1.10 1.15 1.20]
#define SATURATION 1.00 // [0.50 0.60 0.70 0.80 0.90 1.00 1.10 1.20 1.30]
#define FOLIAGE 1.00 // [0.00 0.50 1.00 1.50 2.00]
#define WARMTH 0.00 // [-0.30 -0.15 0.00 0.15 0.30]
#define BLOOM 0.30 // [0.00 0.15 0.30 0.50 0.75 1.00]
// what glows of itself (muzzle flashes, tracers, spider eyes): how bright, and the glow round it
#define EMISSIVE_BRIGHTNESS 3.0 // [1.0 2.0 3.0 4.0 6.0]
#define GLOW 1.00 // [0.00 0.50 1.00 1.50 2.00]
#define SHARPEN 0.15 // [0.00 0.15 0.30 0.50 0.75]
#define VIGNETTE 0.00 // [0.00 0.15 0.25 0.40 0.60]
// anti-aliasing: off, FXAA (the finished frame's edges smoothed), TAA (frames blended over time). Counter-Craft 2's
// Anti-Aliasing setting, the same as its Video tab's: one choice with shaders or without.
#define AA 1 // [0 1 2]

#endif
