// The sun (bright enough to bloom) and the moon; the End's sky as Minecraft draws it.
#include "/lib/settings.glsl"
#include "/lib/common.glsl"

uniform sampler2D gtexture;
uniform int renderStage;
uniform ivec4 blendFunc;

in vec2 texcoord;
in vec2 lmcoord;
in vec4 glcolor;
in vec3 viewPos;

/* RENDERTARGETS: 0 */
layout(location = 0) out vec4 outColor;

void main() {
	vec4 c = texture(gtexture, texcoord) * glcolor;
#if defined END
	if (blendFunc.y == 1) {
		// an End flash: its sprite (a glow on black) added to the sky (blended GL_ONE), as bright as Minecraft's, fading
		// in and out with it (its strength squared: Minecraft's colour times its alpha); Iris draws it at the End sky's
		// stage, and drawn as the End sky it added the fog colour over its whole square
		outColor = vec4(lookSky(texture(gtexture, texcoord).rgb * 255.0) * cc_endFlash.x * cc_endFlash.x, 1.0);
		return;
	}
	if (renderStage == MC_RENDER_STAGE_CUSTOM_SKY) {
		// the End sky's noise, as dark as Minecraft's (its 40 / 255 grey: Iris gives its vertex colour as white), over
		// the fog colour: composite puts the pack's sky under what's drawn over that (skyLook)
		outColor = vec4(fogColor + lookSky(texture(gtexture, texcoord).rgb * 40.0), 1.0);
		return;
	}
#endif
	float boost = renderStage == MC_RENDER_STAGE_SUN ? 6.0 : renderStage == MC_RENDER_STAGE_MOON ? 1.5 : 1.0;
	// (a C4's dust dims them as it does the sky)
	vec3 worldDir = normalize(mat3(gbufferModelViewInverse) * viewPos);
	outColor = vec4(toLinear(c.rgb) * boost * (1.0 - waveHaze(worldDir, 1e6)), c.a);
}
