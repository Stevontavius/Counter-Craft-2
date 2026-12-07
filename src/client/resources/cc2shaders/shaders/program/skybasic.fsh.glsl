// The sky: CS:GO's clean blue (deep overhead, pale at the horizon), a soft glow round the sun, golden at sunset;
// the stars at night.
#include "/lib/settings.glsl"
#include "/lib/common.glsl"

uniform int renderStage;

in vec4 glcolor;

/* RENDERTARGETS: 0 */
layout(location = 0) out vec4 outColor;

void main() {
	if (renderStage == MC_RENDER_STAGE_STARS) {
		outColor = vec4(toLinear(glcolor.rgb) * 2.0, glcolor.a);
		return;
	}
#if defined NETHER
	outColor = vec4(toLinear(fogColor), 1.0);
#else
	vec3 viewDir = normalize(screenToView(gl_FragCoord.xy / vec2(viewWidth, viewHeight), 1.0));
	outColor = vec4(skyLook(normalize(mat3(gbufferModelViewInverse) * viewDir)), 1.0);
#endif
}
