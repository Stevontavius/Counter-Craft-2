// The post passes: a quad over the screen.
#include "/lib/settings.glsl"

out vec2 texcoord;

void main() {
	gl_Position = ftransform();
	texcoord = gl_MultiTexCoord0.xy;
}
