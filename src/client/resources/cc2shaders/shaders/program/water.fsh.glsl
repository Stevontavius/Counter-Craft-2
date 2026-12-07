// Water: rippling, reflecting the sky more at grazing angles, the sun glinting off it. Stained glass, ice and the
// other see-through blocks: lit as blocks, their own alpha.
#include "/lib/settings.glsl"
#include "/lib/lighting.glsl"

uniform sampler2D gtexture;

in vec2 texcoord;
in vec2 lmcoord;
in vec4 glcolor;
in vec3 viewNormal;
in vec3 viewPos;
flat in vec2 spriteMid;
flat in vec2 spriteHalf;
flat in int blockId;

/* RENDERTARGETS: 0,6,8 */
layout(location = 0) out vec4 outColor;
// the water's own colour (alpha 1: this is water), for composite to fade what's under it by how deep it is
layout(location = 1) out vec4 outWater;
// the water surface's distance (composite: its murk only where the water is the nearest thing; anything drawn in front of
// it, a particle, a splash, a fire, isn't under it)
layout(location = 2) out vec4 outWaterDist;

/** Smooth value noise, 0..1. */
float vnoise(vec2 p) {
	vec2 i = floor(p);
	vec2 f = fract(p);
	vec2 u = f * f * (3.0 - 2.0 * f);
	return mix(mix(hash12(i), hash12(i + vec2(1.0, 0.0)), u.x), mix(hash12(i + vec2(0.0, 1.0)), hash12(i + 1.0), u.x), u.y);
}

/** The water's surface height: four octaves of drifting noise, each turned and finer (no regular pattern to repeat). */
float waterHeight(vec2 p, float t) {
	float h = 0.0;
	float a = 0.5;
	for (int i = 0; i < 4; i++) {
		h += a * vnoise(p + vec2(0.35, 0.22) * t * (1.0 + 0.6 * float(i)));
		p = mat2(1.6, -1.2, 1.2, 1.6) * p;
		a *= 0.45;
	}
	return h;
}

void main() {
	vec4 albedo = texture(gtexture, texcoord) * glcolor;
	vec3 n = normalize(viewNormal);
	if (blockId != 10001) {
		if (albedo.a < 0.01) {
			discard;
		}
		outColor = vec4(lightFragment(toLinear(albedo.rgb), n, viewPos, lmcoord, 0.0), albedo.a);
		outWater = vec4(0.0);
		outWaterDist = vec4(0.0);
		return;
	}
	vec3 playerPos = (gbufferModelViewInverse * vec4(viewPos, 1.0)).xyz;
	vec3 world = playerPos + cameraPosition;
	if ((mat3(gbufferModelViewInverse) * n).y > 0.5) {
		// the ripples (top faces only): noise around the camera (kept near 0 for the hash's precision), calmer far
		// away, where fine ripples would only shimmer into rows of glints
		vec2 p = (world.xz - floor(cameraPosition.xz / 256.0) * 256.0) * 0.9;
		float t = frameTimeCounter;
		float e = 0.05;
		float h0 = waterHeight(p, t);
		float k = 0.20 / (1.0 + length(viewPos) * 0.035);
		vec2 slope = vec2(waterHeight(p + vec2(e, 0.0), t) - h0, waterHeight(p + vec2(0.0, e), t) - h0) / e * k;
		n = normalize(mat3(gbufferModelView) * normalize(vec3(-slope.x, 1.0, -slope.y)));
	}
	vec3 base = toLinear(albedo.rgb) * vec3(0.30, 0.48, 0.52);
	vec3 col = lightFragment(base, n, viewPos, lmcoord, 0.0);
	float alpha = 0.74;
#ifdef WATER_REFLECTIONS
	vec3 v = normalize(-viewPos);
	float fresnel = 0.02 + 0.98 * pow(1.0 - clamp(dot(n, v), 0.0, 1.0), 5.0);
	vec3 r = reflect(-v, n);
	vec3 sky = skyLook(normalize(mat3(gbufferModelViewInverse) * r)) * smoothstep(0.3, 0.9, lmcoord.y);
	col = mix(col, sky * 0.85, fresnel * 0.85);
#if !defined NETHER && !defined END
	// the sun's glints: small and sharp, here and there on the ripples
	float glint = pow(max(dot(r, normalize(shadowLightPosition)), 0.0), 900.0) * 6.0;
	col += sunLightColor() * glint * shadowVisibility(playerPos, vec3(0.0, 1.0, 0.0), 1.0) * smoothstep(0.3, 0.9, lmcoord.y);
#endif
	alpha = mix(0.72, 0.97, fresnel);
#endif
	outColor = vec4(col, alpha);
	outWater = vec4(col, 1.0);
#ifdef HAND
	outWaterDist = vec4(0.0);
#else
	outWaterDist = vec4(length(viewPos), 0.0, 0.0, 1.0);
#endif
}
