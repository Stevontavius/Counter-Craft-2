// Particles and the like: lit without shadows (the sun, the sky, block light: fire and the C4's fireball glow). What
// glows of itself (flames, soul fire, end rods, a flash: Minecraft gives them full block light) shows its own colour,
// unlit (lit by the torchlight's warm colour, a soul flame came out a dull teal). The see-through ones (SEE_THROUGH:
// gbuffers_particles_translucent, drawn over the world after it: a campfire's smoke, a flash, a potion's swirls) have
// their air here and go into colortex10 too, which composite takes off the world and puts back over it.
#include "/lib/settings.glsl"
#include "/lib/common.glsl"

uniform sampler2D gtexture;

in vec2 texcoord;
in vec2 lmcoord;
in vec4 glcolor;
in vec3 viewPos;

#ifdef SEE_THROUGH
/* RENDERTARGETS: 0,10 */
layout(location = 0) out vec4 outColor;
layout(location = 1) out vec4 outFront;
#else
/* RENDERTARGETS: 0 */
layout(location = 0) out vec4 outColor;
#endif

/** How bright what glows of itself is: about a white block's in full sun. */
const float GLOWING = 1.4;

void main() {
	vec4 c = texture(gtexture, texcoord) * glcolor;
	if (c.a < 0.01) {
		discard;
	}
	vec3 col;
	if (lmcoord.x > 0.95) {
		col = toLinear(c.rgb) * GLOWING;
	} else {
#if defined NETHER
		vec3 light = dimAmbient(vec3(0.0, 1.0, 0.0));
#elif defined END
		vec3 light = END_LIGHT * SUN_INTENSITY * 0.55 + dimAmbient(vec3(0.0, 1.0, 0.0));
#else
		vec3 light = (sunLightColor() * 0.55 + ambientLight(vec3(0.0, 1.0, 0.0))) * lmcoord.y * lmcoord.y;
#endif
		light += vec3(1.00, 0.70, 0.42) * pow(lmcoord.x, 2.6) * 1.6 * BLOCK_LIGHT + 0.02;
		col = toLinear(c.rgb) * light;
	}
#ifdef SEE_THROUGH
	col = airOver(col, normalize(mat3(gbufferModelViewInverse) * viewPos), length(viewPos), true, 1.0, true);
	outFront = vec4(col, c.a);
#endif
	outColor = vec4(col, c.a);
}
