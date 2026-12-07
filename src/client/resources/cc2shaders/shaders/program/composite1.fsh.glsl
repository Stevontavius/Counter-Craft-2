// The look: a soft bloom round bright light, exposure (a little brighter in the dark, as the eye adjusts), CS:GO's
// near-linear response (straight up to the highlights, then a short roll-off to white: no filmic curve, which deepens
// colour), then the map's grade: white balance, greens toward olive, saturation, contrast, the black level (the Nether's
// and the End's own: lib/common.glsl).
#include "/lib/settings.glsl"
#include "/lib/common.glsl"

/*
const bool colortex0MipmapEnabled = true;
const bool colortex5MipmapEnabled = true;
*/

uniform sampler2D colortex0;
uniform sampler2D colortex5;

in vec2 texcoord;

/* RENDERTARGETS: 3 */
layout(location = 0) out vec4 outColor;

/** The glow round what glows of itself (emissive.fsh's buffer): its mip levels, each sampled at four corners, summed. */
vec3 emissiveGlow(vec2 uv) {
	vec2 px = 1.0 / vec2(viewWidth, viewHeight);
	vec3 g = vec3(0.0);
	for (int i = 0; i < 5; i++) {
		float lod = 1.0 + float(i);
		vec2 o = px * exp2(lod) * 0.75;
		vec3 s = textureLod(colortex5, uv + o, lod).rgb + textureLod(colortex5, uv - o, lod).rgb
				+ textureLod(colortex5, uv + vec2(o.x, -o.y), lod).rgb + textureLod(colortex5, uv + vec2(-o.x, o.y), lod).rgb;
		g += s * 0.25 * (0.30 - 0.05 * float(i));
	}
	return g;
}

vec3 shoulder(vec3 x) {
	const float knee = 0.8;
	return min(x, vec3(knee)) + (1.0 - knee) * (1.0 - exp(-max(x - knee, 0.0) / (1.0 - knee)));
}

/**
 * Minecraft's greens (grass, leaves, moss: a cool lime) toward the map's foliage: toward yellow-olive (CS:GO's sunlit
 * grass reads yellow-green), the map's saturation and brightness for them.
 */
vec3 foliage(vec3 c) {
	float green = clamp((c.g - max(c.r, c.b)) / max(c.g, 1e-3) * 3.0, 0.0, 1.0) * clamp(FOLIAGE, 0.0, 2.0) * 0.5;
	if (green <= 0.0) {
		return c;
	}
	vec3 olive = vec3(mix(c.r, c.g * 0.97, LOOK_FOLIAGE.y), c.g, c.b);
	olive = mix(vec3(luma(olive)), olive, LOOK_FOLIAGE.x) * LOOK_FOLIAGE.z;
	return mix(c, olive, clamp(green * 2.0, 0.0, 1.0));
}

void main() {
	vec3 col = texture(colortex0, texcoord).rgb;
	if (BLOOM > 0.0) {
		vec3 glow = textureLod(colortex0, texcoord, 2.0).rgb * 0.25 + textureLod(colortex0, texcoord, 3.5).rgb * 0.35
				+ textureLod(colortex0, texcoord, 5.0).rgb * 0.40;
		col += max(glow - 0.9, 0.0) * BLOOM * 0.6;
	}
	if (GLOW > 0.0) {
		col += emissiveGlow(texcoord) * GLOW;
	}
#if defined END || defined NETHER
	float eye = 1.0; // (the End and the Nether have no sky light: they aren't caves to adapt to)
#else
	float eye = float(eyeBrightnessSmooth.y) / 240.0;
#endif
	col *= EXPOSURE * mix(1.9, 1.0, clamp(eye, 0.0, 1.0));
	col = shoulder(col * LOOK_TINT * vec3(1.0 + 0.07 * WARMTH, 1.0 + 0.015 * WARMTH, 1.0 - 0.09 * WARMTH));
	col = toSrgb(col);
	col = foliage(col);
	col = mix(vec3(luma(col)), col, LOOK_SATURATION * SATURATION);
	col = (col - 0.5) * LOOK_CONTRAST * CONTRAST + 0.5;
	// (the hazy black level is the open air's: caves and the Deep Dark stay dark)
	float lift = LOOK_LIFT * clamp(eye, 0.0, 1.0);
	col = lift + col * (1.0 - lift);
	if (blindness > 0.0) {
		col *= 1.0 - blindness * 0.9;
	}
	outColor = vec4(clamp(col, 0.0, 1.0), 1.0);
}
