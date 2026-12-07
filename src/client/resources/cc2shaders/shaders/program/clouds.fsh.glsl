// Clouds: soft and near white, as many as the map's sky has (none with Clouds off); warm at sunset (lit by the sun's
// brightness alone, they went a dull grey over the sunset's sky). Drawn over the world after it, see-through: their air
// here and into colortex10 too, which composite takes off the world and puts back over it (else the terrain under them
// was hazed as near as they are).
#include "/lib/settings.glsl"
#include "/lib/common.glsl"

uniform sampler2D gtexture;

in vec2 texcoord;
in vec2 lmcoord;
in vec4 glcolor;
in vec3 viewPos;

/* RENDERTARGETS: 0,10 */
layout(location = 0) out vec4 outColor;
layout(location = 1) out vec4 outFront;

void main() {
#ifndef CLOUDS
	discard;
#endif
	vec4 c = glcolor;
	// near white, as CS:GO's skies have them (Minecraft shades their sides and undersides darker, by its own colour)
	vec3 sun = sunLightColor();
	vec3 light = mix(vec3(luma(sun)), sun, sunsetFactor()) * 0.55 + luma(ambientLight(vec3(0.0, 1.0, 0.0))) * 1.6;
	vec3 col = airOver(toLinear(c.rgb) * light, normalize(mat3(gbufferModelViewInverse) * viewPos), length(viewPos), false, 1.0, true);
	outColor = vec4(col, c.a * LOOK_CLOUDS);
	outFront = outColor;
}
