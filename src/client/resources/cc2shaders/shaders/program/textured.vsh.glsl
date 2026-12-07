// Particles, the weather, clouds, beams and anything else drawn simply.
#include "/lib/settings.glsl"
#include "/lib/taa.glsl"

out vec2 texcoord;
out vec2 lmcoord;
out vec4 glcolor;
out vec3 viewPos;

void main() {
	vec4 vp = gl_ModelViewMatrix * gl_Vertex;
	viewPos = vp.xyz;
	gl_Position = taaJitter(gl_ProjectionMatrix * vp);
	texcoord = (gl_TextureMatrix[0] * gl_MultiTexCoord0).xy;
	lmcoord = (gl_TextureMatrix[1] * gl_MultiTexCoord1).xy;
	lmcoord = clamp(lmcoord * 33.05 / 32.0 - 1.05 / 32.0, 0.0, 1.0);
	glcolor = gl_Color;
}
