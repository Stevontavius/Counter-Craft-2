// A fragment lit as CS:GO's daylight: the sun (with its shadow), the ambient sky and ground light, torchlight from
// Minecraft's block light, and what glows of itself. The Nether and the End: their own light (lib/common.glsl).
#ifndef CC2_LIGHTING
#define CC2_LIGHTING

#include "/lib/common.glsl"
#include "/lib/shadow.glsl"

/** {@code albedo}: linear; {@code lm}: Minecraft's light map (block, sky), 0..1. */
vec3 lightFragment(vec3 albedo, vec3 viewNormal, vec3 viewPos, vec2 lm, float emissive) {
	vec3 worldNormal = mat3(gbufferModelViewInverse) * viewNormal;
	vec3 playerPos = (gbufferModelViewInverse * vec4(viewPos, 1.0)).xyz;
	float block = lm.x;
	float sky = lm.y;
#if defined NETHER
	// no sun: the air from above, the lava's glow from below
	vec3 light = dimAmbient(worldNormal);
#elif defined END
	// the End's sun (no sky light there to keep it out under a roof: the shadows do), its violet shade
	float NdotL = max(dot(viewNormal, normalize(shadowLightPosition)), 0.0);
	float sun = NdotL > 0.0 ? NdotL * shadowVisibility(playerPos, worldNormal, NdotL) : 0.0;
	vec3 light = END_LIGHT * SUN_INTENSITY * sun + dimAmbient(worldNormal);
#else
	float NdotL = max(dot(viewNormal, normalize(shadowLightPosition)), 0.0);
	float sun = 0.0;
	if (NdotL > 0.0 && sky > 0.05) {
		// (under a roof, past the shadows' reach, the sky light keeps the sun out)
		sun = NdotL * shadowVisibility(playerPos, worldNormal, NdotL) * smoothstep(0.05, 0.6, sky);
	}
	vec3 light = sunLightColor() * sun + ambientLight(worldNormal) * (sky * sky);
#endif
	light += vec3(1.00, 0.70, 0.42) * pow(block, 2.6) * 1.6 * BLOCK_LIGHT;
	light += vec3(0.012, 0.012, 0.016) + nightVision * 0.5;
#if defined NETHER || defined END
	// what glows (lava, fire, magma) as bright as its own colour and a little over, to bloom: lit on top of that, as in
	// the Overworld, the Nether's lava seas and fires blew out to white
	return emissive > 0.0 ? albedo * 1.3 : albedo * light;
#else
	return albedo * light + albedo * emissive * 2.0;
#endif
}

#endif
