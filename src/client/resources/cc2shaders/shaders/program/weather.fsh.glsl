// Rain and snow: lit by the sky, fainter than Minecraft's. Drawn over the world after it, see-through: into colortex10
// too, which composite takes off the world and puts back over it.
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
	vec4 c = texture(gtexture, texcoord) * glcolor;
	if (c.a < 0.01) {
		discard;
	}
	vec3 light = ambientLight(vec3(0.0, 1.0, 0.0)) * 1.4 + vec3(1.00, 0.70, 0.42) * pow(lmcoord.x, 2.6);
	outColor = vec4(toLinear(c.rgb) * light, c.a * 0.55);
	outFront = outColor;
}
