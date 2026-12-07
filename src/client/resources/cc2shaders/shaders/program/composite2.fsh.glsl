// TAA (Anti-Aliasing: TAA): this frame, drawn shifted by a fraction of a pixel (lib/taa.glsl), blended with the frames
// before, found where they were on screen a frame ago (from the depth and last frame's camera). The old frames are kept
// to this frame's neighbourhood, so nothing ghosts behind what moves; the hand, which moves with you, isn't blended.
// With TAA off this passes the frame through.
#include "/lib/settings.glsl"
#include "/lib/common.glsl"

/*
const int colortex4Format = RGBA16;
const bool colortex4Clear = false;
*/

uniform sampler2D colortex3;
uniform sampler2D colortex4;
uniform sampler2D depthtex0;
uniform mat4 gbufferPreviousModelView;
uniform mat4 gbufferPreviousProjection;
uniform vec3 previousCameraPosition;

in vec2 texcoord;

/* RENDERTARGETS: 3,4 */
layout(location = 0) out vec4 outColor;
layout(location = 1) out vec4 outHistory;

#if AA == 2
/** Where this pixel was on screen last frame. */
vec2 reproject(vec2 uv, float depth) {
	if (depth >= 1.0) {
		// the sky: only the camera's turning moves it
		vec3 dir = mat3(gbufferModelViewInverse) * screenToView(uv, 0.5);
		vec4 prev = gbufferPreviousProjection * vec4(mat3(gbufferPreviousModelView) * dir, 1.0);
		return prev.xy / prev.w * 0.5 + 0.5;
	}
	vec3 player = (gbufferModelViewInverse * vec4(screenToView(uv, depth), 1.0)).xyz;
	vec4 prev = gbufferPreviousProjection * (gbufferPreviousModelView * vec4(player + cameraPosition - previousCameraPosition, 1.0));
	return prev.xy / prev.w * 0.5 + 0.5;
}

/** The old frames at a point: a Catmull-Rom filter (5 taps), so they don't blur as they're carried over. */
vec3 history(vec2 uv) {
	vec2 size = vec2(viewWidth, viewHeight);
	vec2 pos = uv * size;
	vec2 c = floor(pos - 0.5) + 0.5;
	vec2 f = pos - c;
	vec2 w0 = f * (-0.5 + f * (1.0 - 0.5 * f));
	vec2 w1 = 1.0 + f * f * (-2.5 + 1.5 * f);
	vec2 w2 = f * (0.5 + f * (2.0 - 1.5 * f));
	vec2 w3 = f * f * (-0.5 + 0.5 * f);
	vec2 w12 = w1 + w2;
	vec2 t0 = (c - 1.0) / size;
	vec2 t3 = (c + 2.0) / size;
	vec2 t12 = (c + w2 / w12) / size;
	vec3 sum = texture(colortex4, vec2(t12.x, t0.y)).rgb * (w12.x * w0.y) + texture(colortex4, vec2(t0.x, t12.y)).rgb * (w0.x * w12.y)
			+ texture(colortex4, t12).rgb * (w12.x * w12.y) + texture(colortex4, vec2(t3.x, t12.y)).rgb * (w3.x * w12.y)
			+ texture(colortex4, vec2(t12.x, t3.y)).rgb * (w12.x * w3.y);
	float weight = w12.x * w0.y + w0.x * w12.y + w12.x * w12.y + w3.x * w12.y + w12.x * w3.y;
	return max(sum / weight, 0.0);
}
#endif

void main() {
	vec3 col = texture(colortex3, texcoord).rgb;
#if AA == 2
	vec2 px = 1.0 / vec2(viewWidth, viewHeight);
	vec3 lo = col;
	vec3 hi = col;
	for (int x = -1; x <= 1; x++) {
		for (int y = -1; y <= 1; y++) {
			vec3 c = texture(colortex3, texcoord + vec2(x, y) * px).rgb;
			lo = min(lo, c);
			hi = max(hi, c);
		}
	}
	float depth = texture(depthtex0, texcoord).r;
	vec2 before = reproject(texcoord, depth);
	bool hand = depth < 0.56; // the hand is drawn in front of everything, at depths the world never has
	bool onScreen = all(greaterThanEqual(before, vec2(0.0))) && all(lessThanEqual(before, vec2(1.0)));
	if (!hand && onScreen) {
		col = mix(col, clamp(history(before), lo, hi), 0.9);
	}
#endif
	outColor = vec4(col, 1.0);
	outHistory = vec4(col, 1.0);
}
