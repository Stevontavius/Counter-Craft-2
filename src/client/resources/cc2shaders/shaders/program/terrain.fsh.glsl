// Blocks, lit as CS:GO's sunlit stone: a detail bump from the texture's own light and dark (the stones of cobblestone
// stand out in the sun), soft-shadowed sunlight, the sky's ambient.
#include "/lib/settings.glsl"
#include "/lib/lighting.glsl"

uniform sampler2D gtexture;
uniform ivec2 atlasSize;

in vec2 texcoord;
in vec2 lmcoord;
in vec4 glcolor;
in vec3 viewNormal;
in vec3 viewPos;
flat in vec2 spriteMid;
flat in vec2 spriteHalf;
flat in int blockId;

/* RENDERTARGETS: 0,1,2 */
layout(location = 0) out vec4 outColor;
layout(location = 1) out vec4 outNormal;
layout(location = 2) out vec4 outData;

/** A texel offset kept inside this block's own sprite (wrapping, as the texture tiles). */
vec2 inSprite(vec2 uv) {
	vec2 size = max(spriteHalf * 2.0, vec2(1e-6));
	vec2 start = spriteMid - spriteHalf;
	return start + fract((uv - start) / size) * size;
}

/** The surface normal bent by the texture's brightness (bright = raised), faded out with distance. */
vec3 detailBump(vec3 n) {
	float strength = DETAIL_BUMP * (1.0 - smoothstep(12.0, 40.0, length(viewPos)));
	if (strength <= 0.0 || atlasSize.x <= 0) {
		return n;
	}
	// the slope of the texture's brightness, across a texel each way (central differences: rounded, not speckled)
	vec2 texel = 1.0 / vec2(atlasSize);
	float hxp = luma(texture(gtexture, inSprite(texcoord + vec2(texel.x, 0.0))).rgb);
	float hxm = luma(texture(gtexture, inSprite(texcoord - vec2(texel.x, 0.0))).rgb);
	float hyp = luma(texture(gtexture, inSprite(texcoord + vec2(0.0, texel.y))).rgb);
	float hym = luma(texture(gtexture, inSprite(texcoord - vec2(0.0, texel.y))).rgb);
	// the texture's axes on the surface, from the screen-space derivatives
	vec3 dp1 = dFdx(viewPos);
	vec3 dp2 = dFdy(viewPos);
	vec2 duv1 = dFdx(texcoord);
	vec2 duv2 = dFdy(texcoord);
	vec3 dp2perp = cross(dp2, n);
	vec3 dp1perp = cross(n, dp1);
	vec3 t = dp2perp * duv1.x + dp1perp * duv2.x;
	vec3 b = dp2perp * duv1.y + dp1perp * duv2.y;
	// (tiny vectors: per-pixel steps in view space times per-pixel steps in the atlas)
	float len = max(dot(t, t), dot(b, b));
	if (len <= 1e-36) {
		return n;
	}
	float inv = inversesqrt(len);
	vec2 grad = clamp(vec2(hxm - hxp, hym - hyp) * strength * 1.4, vec2(-0.7), vec2(0.7));
	return normalize(n + (grad.x * t + grad.y * b) * inv);
}

void main() {
	vec4 albedo = texture(gtexture, texcoord) * glcolor;
	if (albedo.a < 0.1) {
		discard;
	}
	vec3 n = normalize(viewNormal);
	vec3 up = normalize(mat3(gbufferModelView) * vec3(0.0, 1.0, 0.0));
	if (blockId == 10002) {
		n = up; // grass and flowers: lit as the ground they grow from
	} else if (blockId == 10003) {
		n = normalize(mix(n, up, 0.55)); // leaves: soft
	} else {
		n = detailBump(n);
	}
	float emissive = blockId == 10010 ? 1.0 : 0.0;
	outColor = vec4(lightFragment(toLinear(albedo.rgb), n, viewPos, lmcoord, emissive), 1.0);
	outNormal = vec4(normalize(viewNormal) * 0.5 + 0.5, 1.0);
	outData = vec4(lmcoord, 1.0, 1.0);
}
