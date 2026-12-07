// The shadow map: cut-out textures (leaves, grass) cast their holes too.
#include "/lib/settings.glsl"

uniform sampler2D gtexture;

in vec2 texcoord;
in vec4 glcolor;

/* RENDERTARGETS: 0 */
layout(location = 0) out vec4 outColor;

void main() {
	vec4 c = texture(gtexture, texcoord) * glcolor;
	if (c.a < 0.1) {
		discard;
	}
	outColor = c;
}
