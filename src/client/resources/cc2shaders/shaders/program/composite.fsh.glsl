// After everything is drawn: ambient occlusion in the corners (screen space) and the air: the map's haze with
// distance (far things fade into the sky behind them), murk under water; and a C4's shockwave going through the world,
// bending the light, and the dust it leaves (Counter-Craft 2's own world pass without shaders, here with the pack's depth);
// and smoke grenades' clouds, ray-marched through their volumes (lib/smoke.glsl).
#include "/lib/settings.glsl"
#include "/lib/common.glsl"
#include "/lib/smoke.glsl"

/*
const int colortex0Format = RGBA16F;
const int colortex1Format = RGBA16;
const int colortex2Format = RGBA8;
const int colortex3Format = RGBA8;
const int colortex5Format = RGBA16F;
const int colortex6Format = RGBA16F;
const vec4 colortex6ClearColor = vec4(0.0, 0.0, 0.0, 0.0);
const vec4 colortex5ClearColor = vec4(0.0, 0.0, 0.0, 0.0);
const int colortex7Format = RGBA16F;
const vec4 colortex7ClearColor = vec4(0.0, 0.0, 0.0, 0.0);
const int colortex8Format = R32F;
const vec4 colortex8ClearColor = vec4(0.0, 0.0, 0.0, 0.0);
const int colortex9Format = RGBA8;
const vec4 colortex9ClearColor = vec4(0.0, 0.0, 0.0, 0.0);
const int colortex10Format = RGBA16F;
const vec4 colortex10ClearColor = vec4(0.0, 0.0, 0.0, 0.0);
*/

uniform sampler2D colortex0;
uniform sampler2D colortex1;
uniform sampler2D colortex2; // b: 0 where something faint (smoke) was drawn over the surface
uniform sampler2D depthtex0;
uniform sampler2D depthtex1;
uniform sampler2D colortex6;
uniform sampler2D colortex7; // the flashes' light (emissive.fsh): kept out of the water's murk and the haze
uniform sampler2D colortex8; // the water surface's distance (water.fsh), 0 where there's none
uniform sampler2D colortex9; // r: how much faint, haze-lit stuff (smoke, blood) covers the pixel (entities.fsh)
// what's see-through and drawn over the world after it (particles, the clouds, rain), as it went over it, and how much of
// the pixel it covers (textured.fsh, clouds.fsh, weather.fsh)
uniform sampler2D colortex10;

in vec2 texcoord;

/* RENDERTARGETS: 0 */
layout(location = 0) out vec4 outColor;

float ambientOcclusion(vec3 vp, vec3 n) {
	float noise = hash12(gl_FragCoord.xy);
	float occluded = 0.0;
	const int SAMPLES = 8;
	const float RADIUS = 0.75;
	float scale = gbufferProjection[1][1] * 0.5 / max(-vp.z, 0.3);
	for (int i = 0; i < SAMPLES; i++) {
		float a = (float(i) + noise) * 2.3999632;
		float r = RADIUS * (float(i) + 0.5 + noise) / float(SAMPLES);
		vec2 uv = texcoord + vec2(cos(a), sin(a)) * r * scale * vec2(viewHeight / viewWidth, 1.0);
		if (uv.x <= 0.0 || uv.y <= 0.0 || uv.x >= 1.0 || uv.y >= 1.0) {
			continue;
		}
		float d = texture(depthtex1, uv).r;
		if (d >= 1.0) {
			continue;
		}
		vec3 diff = screenToView(uv, d) - vp;
		float dist = length(diff);
		occluded += max(dot(n, diff / max(dist, 1e-4)) - 0.12, 0.0) * (1.0 - smoothstep(RADIUS * 0.6, RADIUS * 2.0, dist));
	}
	return clamp(1.0 - occluded / float(SAMPLES) * 1.6, 0.0, 1.0);
}

/**
 * A C4's shockwave on screen (as cc_shockwave_world.fsh without shaders): where the line of sight crosses its shell in
 * front of what's there (most at its rim), and the band where its front meets the world, bend the light outward from
 * the bomb on screen, rippling, with a faint pale shimmer. {@code scene}: how far the pixel's surface is (the sky: far).
 */
vec2 waveBend(vec3 dir, float scene, out vec3 shimmer) {
	vec3 c = cc_waveCentre.xyz;
	float r = cc_waveCentre.w;
	float rim = 0.0;
	float b = dot(dir, c);
	float disc = b * b - (dot(c, c) - r * r);
	if (disc > 0.0) {
		float q = sqrt(disc);
		for (int i = 0; i < 2; i++) {
			float t = i == 0 ? b - q : b + q;
			if (t > 0.05 && t < scene) {
				rim += pow(1.0 - abs(dot(dir, normalize(dir * t - c))), 4.0);
			}
		}
	}
	float off = scene < 1e5 ? length(dir * scene - c) - r : 1e3;
	float amount = cc_waveParams.x * (0.8 * rim + exp(-pow(off / cc_waveParams.z, 2.0)));
	vec4 s = gbufferProjection * (gbufferModelView * vec4(c, 1.0));
	vec2 bomb = s.w > 0.01 ? s.xy / s.w * 0.5 + 0.5 : vec2(0.5);
	float aspect = viewWidth / viewHeight;
	vec2 away = texcoord - bomb;
	away.x *= aspect;
	away = normalize(away + vec2(1e-5));
	away.x /= aspect;
	shimmer = lookSky(vec3(0.85, 0.90, 1.0) * 255.0) * amount * 0.10;
	return texcoord + away * amount * 0.012 * (0.6 + 0.4 * sin(off * 3.0 - cc_waveParams.y * 20.0));
}

void main() {
	float depth0 = texture(depthtex0, texcoord).r;
	float depth1 = texture(depthtex1, texcoord).r;
	vec3 vp = screenToView(texcoord, min(depth0, 1.0));
	vec3 worldDir = normalize(mat3(gbufferModelViewInverse) * vp);
	float dist = length(vp);
	vec2 uv = texcoord;
	vec3 shimmer = vec3(0.0);
	if (cc_waveParams.w > 0.5 && depth0 >= 0.56) { // (not the viewmodel: CS2 draws it after)
		uv = waveBend(worldDir, depth0 < 1.0 ? dist : 1e6, shimmer);
	}
	vec3 col = texture(colortex0, uv).rgb;
	// what's drawn see-through over the world after it (particles, the clouds, rain: colortex10, as it went over it, and
	// how much of the pixel it covers) comes off here, so the world behind it gets its water, air and smoke by its own
	// distance, and goes back over that (with its own air) among the smoke grenades' clouds: taken as the surface, a far
	// hill showed through a puff of smoke unhazed, the sea floor through a splash clear, and a cloud of smoke stopped at
	// the puff, a hole in it; the terrain under the clouds was hazed as near as they are (not the viewmodel's: in front)
	vec4 front = texture(colortex10, uv);
	bool see = front.a > 0.002 && depth0 >= 0.56;
	if (see) {
		col = max(col - front.rgb, vec3(0.0)) / max(1.0 - front.a, 1e-3);
	}
	// the flashes' light, taken out here and added back after the water and the air (light in front of them)
	vec3 fx = texture(colortex7, uv).rgb;
	col = max(col - fx, vec3(0.0)) + shimmer;
	float waterDist = texture(colortex8, texcoord).r;
	// the world's nearest surface (behind what's see-through: the water's, or what's under the translucent blocks;
	// APPROXIMATION: a pane of glass behind a particle isn't known, what's behind the glass is taken)
	vec3 vp1 = screenToView(texcoord, min(depth1, 1.0));
	float dist1 = length(vp1);
	bool sky = see ? depth1 >= 1.0 && waterDist <= 0.0 : depth0 >= 1.0;
	float behind = !see ? dist : waterDist > 0.0 ? min(waterDist, dist1) : dist1;
#if defined END || defined NETHER
	if (sky) {
		// the Nether has no sky pass (26.3 leaves it the clear colour, the fog colour: not linear light); the End's draws
		// Minecraft's End sky over the fog colour (skytextured): the pack's sky under whatever is drawn over that (the End
		// sky's noise, an End flash)
		col = skyLook(worldDir) + max(col - fogColor, vec3(0.0));
	}
#else
	if (sky && cc_fog.z > 0.5 && isEyeInWater == 0) {
		col = toLinear(fogColor); // (blindness, darkness, powder snow: the sky goes too, as Minecraft's)
	}
#endif
	if (!sky) {
		// a smoke grenade's cloud under the water's surface: before the water's murk, which covers it
		if (waterDist > 0.0 && isEyeInWater != 1) {
			col = ccSmoke(col, worldDir, waterDist, depth1 < 1.0 ? dist1 : 1e6);
		}
		// water's murk: what's under it fades into the water's own colour by how much water the view goes through, so
		// deep water reads as water and the shallows stay clear (from below: the murk under water does it)
		vec4 water = texture(colortex6, texcoord);
		// (what's faint and in front, blood over the water, keeps its colour: as with the haze below)
		float cover = texture(colortex9, texcoord).r;
		if (water.a > 0.5 && isEyeInWater != 1 && waterDist > 0.0 && behind >= waterDist * 0.98 - 0.08) {
			float through = depth1 < 1.0 ? max(0.0, dist1 - waterDist) : 64.0;
			col = mix(col, water.rgb, (1.0 - exp(-through * 0.12)) * 0.92 * (1.0 - cover));
		}
#ifdef SSAO
		if ((see ? waterDist <= 0.0 : abs(depth1 - depth0) < 1e-6) && AO_STRENGTH > 0.0 && texture(colortex2, texcoord).b > 0.5) {
			vec3 n = normalize(texture(colortex1, texcoord).rgb * 2.0 - 1.0);
			col *= mix(1.0, ambientOcclusion(see ? vp1 : vp, n), clamp(AO_STRENGTH * 0.7, 0.0, 1.0));
		}
#endif
		// (by the nearest thing's distance: water hazed by its floor's drew the far sea floor's edge through it; only the
		// part of the pixel that's the surface: smoke or blood drawn in front of a far wall, writing no depth, came out as
		// hazed as the wall, blood greyed to the sky's colour; their faint edges still fade)
		col = airOver(col, worldDir, behind, true, 1.0 - cover, depth1 < 1.0);
	}
	col += fx;
	// smoke grenades' clouds, in front of what's there (the sky: anything; water: down to its surface, the rest above);
	// what's see-through goes in among them where the nearest of it is (it writes its depth)
	float to = sky ? 1e6 : behind;
	if (waterDist > 0.0 && isEyeInWater != 1) {
		to = min(to, waterDist);
	}
	if (see) {
		float at = min(depth0 < 1.0 ? dist : 1e6, to);
		col = front.rgb + ccSmoke(col, worldDir, at, to) * (1.0 - front.a);
		col = ccSmoke(col, worldDir, 0.0, at);
	} else {
		col = ccSmoke(col, worldDir, 0.0, to);
	}
	outColor = vec4(col, 1.0);
}
