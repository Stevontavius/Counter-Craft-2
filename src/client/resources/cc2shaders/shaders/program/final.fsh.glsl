// To the screen: FXAA (Anti-Aliasing: FXAA), a light sharpen (a little more after TAA's blend), the vignette.
#include "/lib/settings.glsl"
#include "/lib/common.glsl"

uniform sampler2D colortex3;

in vec2 texcoord;

layout(location = 0) out vec4 outColor;

vec3 fxaa(vec2 uv, vec2 px) {
	vec3 rgbM = texture(colortex3, uv).rgb;
	vec3 rgbNW = texture(colortex3, uv + vec2(-1.0, -1.0) * px).rgb;
	vec3 rgbNE = texture(colortex3, uv + vec2(1.0, -1.0) * px).rgb;
	vec3 rgbSW = texture(colortex3, uv + vec2(-1.0, 1.0) * px).rgb;
	vec3 rgbSE = texture(colortex3, uv + vec2(1.0, 1.0) * px).rgb;
	float lM = luma(rgbM);
	float lNW = luma(rgbNW);
	float lNE = luma(rgbNE);
	float lSW = luma(rgbSW);
	float lSE = luma(rgbSE);
	float lMin = min(lM, min(min(lNW, lNE), min(lSW, lSE)));
	float lMax = max(lM, max(max(lNW, lNE), max(lSW, lSE)));
	if (lMax - lMin < max(0.0312, lMax * 0.125)) {
		return rgbM;
	}
	vec2 dir = vec2(-((lNW + lNE) - (lSW + lSE)), (lNW + lSW) - (lNE + lSE));
	float reduce = max((lNW + lNE + lSW + lSE) * 0.25 * 0.125, 1.0 / 128.0);
	float rcp = 1.0 / (min(abs(dir.x), abs(dir.y)) + reduce);
	dir = clamp(dir * rcp, vec2(-8.0), vec2(8.0)) * px;
	vec3 a = 0.5 * (texture(colortex3, uv + dir * (1.0 / 3.0 - 0.5)).rgb + texture(colortex3, uv + dir * (2.0 / 3.0 - 0.5)).rgb);
	vec3 b = a * 0.5 + 0.25 * (texture(colortex3, uv - dir * 0.5).rgb + texture(colortex3, uv + dir * 0.5).rgb);
	float lB = luma(b);
	return lB < lMin || lB > lMax ? a : b;
}

void main() {
	vec2 px = 1.0 / vec2(viewWidth, viewHeight);
#if AA == 1
	vec3 col = fxaa(texcoord, px);
#else
	vec3 col = texture(colortex3, texcoord).rgb;
#endif
	float sharpen = SHARPEN + (AA == 2 ? 0.1 : 0.0);
	if (sharpen > 0.0) {
		vec3 blur = (texture(colortex3, texcoord + vec2(px.x, 0.0)).rgb + texture(colortex3, texcoord - vec2(px.x, 0.0)).rgb
				+ texture(colortex3, texcoord + vec2(0.0, px.y)).rgb + texture(colortex3, texcoord - vec2(0.0, px.y)).rgb) * 0.25;
		col += (col - blur) * sharpen;
	}
	vec2 d = texcoord - 0.5;
	col *= 1.0 - VIGNETTE * pow(clamp(length(d) * 1.35, 0.0, 1.0), 2.2);
	outColor = vec4(clamp(col, 0.0, 1.0), 1.0);
}
