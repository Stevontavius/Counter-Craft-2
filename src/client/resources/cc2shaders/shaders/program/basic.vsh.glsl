// The sky's dome and stars, lines: position and colour only.
#include "/lib/settings.glsl"
#include "/lib/taa.glsl"

out vec4 glcolor;

void main() {
	gl_Position = taaJitter(ftransform());
	glcolor = gl_Color;
}
