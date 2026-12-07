// Sun shadows, fading out at the shadow distance: sharp where they leave what casts them and softer the further off it
// they fall (as the sun's own penumbra grows), so a player's or a mob's shadow is crisp at their feet. A blocker search
// finds how far off the caster is, then 12 rotated Poisson taps soften the edge by that much.
#ifndef CC2_SHADOW
#define CC2_SHADOW

#include "/lib/distort.glsl"

uniform sampler2D shadowtex0;
uniform mat4 shadowModelView;
uniform mat4 shadowProjection;

/**
 * How soft a shadow's edge gets: this much wider (blocks) per block between the caster and where the shadow falls, up to
 * the most (blocks; the old fixed softness), times SHADOW_SOFTNESS. Close to the sun's own penumbra (0.0093 a block),
 * so a shadow is as sharp as the shadow map allows where it meets what casts it.
 */
const float SHADOW_PENUMBRA_PER_BLOCK = 0.012;
const float SHADOW_PENUMBRA_MAX = 0.2;

const vec2 POISSON[12] = vec2[](
	vec2(-0.326, -0.406), vec2(-0.840, -0.074), vec2(-0.696, 0.457), vec2(-0.203, 0.621),
	vec2(0.962, -0.195), vec2(0.473, -0.480), vec2(0.519, 0.767), vec2(0.185, -0.893),
	vec2(0.507, 0.064), vec2(0.896, 0.412), vec2(-0.322, -0.933), vec2(-0.792, -0.598));

/** How much of the sun reaches a point (player space: relative to the camera, world axes), 0..1. */
float shadowVisibility(vec3 playerPos, vec3 worldNormal, float NdotL) {
#ifdef SHADOWS
#if !defined NETHER
	float dist = length(playerPos);
	if (dist > shadowDistance) {
		return 1.0;
	}
	// pushed off the surface along its normal (more at grazing light and with distance): no acne
	vec3 p = playerPos + worldNormal * (0.03 + dist * 0.0012) * (1.6 - NdotL);
	vec4 sp = shadowProjection * (shadowModelView * vec4(p, 1.0));
	float d = length(sp.xy);
	vec3 c = distortShadow(sp.xyz) * 0.5 + 0.5;
	if (c.x <= 0.0 || c.y <= 0.0 || c.x >= 1.0 || c.y >= 1.0) {
		return 1.0;
	}
	// blocks of the world per unit of the shadow map here (the distortion packs more of it near the player)
	float stretch = (1.0 - SHADOW_DISTORT) + d * SHADOW_DISTORT;
	float perUv = 2.0 / shadowProjection[0][0] * stretch;
	float a = hash12(gl_FragCoord.xy) * 6.2831853;
	mat2 rot = mat2(cos(a), -sin(a), sin(a), cos(a));
	// 1. the blockers round about, out to the softest edge: how far above the surface (towards the sun) they are
	float bias = 0.00015;
	float widest = SHADOW_PENUMBRA_MAX * SHADOW_SOFTNESS / perUv;
	float blockers = 0.0;
	float depth = 0.0;
	for (int i = 0; i < 8; i++) {
		float z = texture(shadowtex0, c.xy + rot * POISSON[i] * widest).r;
		if (z < c.z - bias) {
			blockers += 1.0;
			depth += z;
		}
	}
	if (blockers < 0.5) {
		return 1.0; // nothing casts here
	}
	// (the stored depth: the distortion's 0.25, then 0..1 over the shadow projection's -1..1)
	float gap = (c.z - depth / blockers) * 8.0 / abs(shadowProjection[2][2]);
	// 2. the edge, as soft as that gap makes it (at least a texel's width, for a clean edge)
	float penumbra = min(gap * SHADOW_PENUMBRA_PER_BLOCK, SHADOW_PENUMBRA_MAX) * SHADOW_SOFTNESS;
	float radius = max(penumbra / perUv, 0.75 / float(shadowMapResolution));
	float lit = 0.0;
	for (int i = 0; i < 12; i++) {
		lit += step(c.z - bias, texture(shadowtex0, c.xy + rot * POISSON[i] * radius).r);
	}
	float vis = lit / 12.0;
	return mix(vis, 1.0, smoothstep(shadowDistance * 0.8, shadowDistance, dist));
#else
	return 1.0;
#endif
#else
	return 1.0;
#endif
}

#endif
