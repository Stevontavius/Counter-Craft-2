// The shadow map: everything but water and particles (a puff of smoke or a flame cast a hard black blot on the ground),
// through the shared distortion.
#include "/lib/settings.glsl"
#include "/lib/distort.glsl"
#include "/lib/agent_skin.glsl"

in vec4 mc_Entity;
uniform int renderStage;

out vec2 texcoord;
out vec4 glcolor;

void main() {
	texcoord = (gl_TextureMatrix[0] * gl_MultiTexCoord0).xy;
	glcolor = gl_Color;
	vec4 p;
	if (agentMesh()) {
		// Counter-Craft 2's meshes cast their shadows skinned
		vec3 n;
		p = gl_ProjectionMatrix * (gl_ModelViewMatrix * (PoseMat * vec4(agentSkin(n), 1.0)));
		glcolor = vec4(1.0);
	} else {
		p = ftransform();
	}
	p.xyz = distortShadow(p.xyz);
	gl_Position = int(mc_Entity.x + 0.5) == 10001 || renderStage == MC_RENDER_STAGE_PARTICLES ? vec4(10.0, 10.0, 10.0, 1.0) : p;
}
