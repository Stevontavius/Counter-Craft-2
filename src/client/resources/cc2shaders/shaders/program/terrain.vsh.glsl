// Blocks: the light map, the sprite's place in the atlas (for the detail bump), the block's material id.
#include "/lib/settings.glsl"
#include "/lib/taa.glsl"

in vec2 mc_midTexCoord;
in vec4 mc_Entity;

out vec2 texcoord;
out vec2 lmcoord;
out vec4 glcolor;
out vec3 viewNormal;
out vec3 viewPos;
flat out vec2 spriteMid;
flat out vec2 spriteHalf;
flat out int blockId;

void main() {
	vec4 vp = gl_ModelViewMatrix * gl_Vertex;
	viewPos = vp.xyz;
	gl_Position = taaJitter(gl_ProjectionMatrix * vp);
	texcoord = (gl_TextureMatrix[0] * gl_MultiTexCoord0).xy;
	lmcoord = (gl_TextureMatrix[1] * gl_MultiTexCoord1).xy;
	lmcoord = clamp(lmcoord * 33.05 / 32.0 - 1.05 / 32.0, 0.0, 1.0);
	glcolor = gl_Color;
	viewNormal = normalize(gl_NormalMatrix * gl_Normal);
	spriteMid = mc_midTexCoord;
	spriteHalf = abs(texcoord - mc_midTexCoord);
	blockId = int(mc_Entity.x + 0.5);
}
