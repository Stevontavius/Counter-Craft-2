// What glows of itself. Counter-Craft 2's muzzle flashes, sparks and tracers (marked by vertex alpha 254): brighter than
// white (the image's highlights roll it off to white), and into the glow buffer, which composite1 spreads into a soft
// glow round it (CS2's bloom on its flashes). The rest (spider and enderman eyes, the Zeus's display): their own
// colour, unlit, no glow. The flashes' light also goes into colortex7, which composite takes out of the scene before the
// water's murk and the air's haze and adds back after (they're light in front of the water, not under it).
#include "/lib/settings.glsl"
#include "/lib/common.glsl"

uniform sampler2D gtexture;

in vec2 texcoord;
in vec2 lmcoord;
in vec4 glcolor;
in vec3 viewPos;

/* RENDERTARGETS: 0,5,7 */
layout(location = 0) out vec4 outColor;
layout(location = 1) out vec4 outGlow;
layout(location = 2) out vec4 outFx;

void main() {
	vec4 c = texture(gtexture, texcoord) * glcolor;
	if (c.a < 0.01) {
		discard;
	}
	if (abs(glcolor.a - 254.0 / 255.0) > 0.002) {
		outColor = vec4(toLinear(c.rgb), c.a);
		outGlow = vec4(0.0);
		outFx = vec4(0.0);
		return;
	}
	// light, not a surface's colour: added as it is (linearised, a flash's dimmer half would all but vanish)
	vec3 e = c.rgb * EMISSIVE_BRIGHTNESS;
	outColor = vec4(e, 1.0);
	outGlow = vec4(e, 1.0);
	outFx = vec4(e, 1.0);
}
