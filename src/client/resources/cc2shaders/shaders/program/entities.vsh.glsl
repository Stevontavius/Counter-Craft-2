// Mobs, players, block entities and the hand; Counter-Craft 2's own meshes skinned here (lib/agent_skin.glsl).
#include "/lib/settings.glsl"
#include "/lib/taa.glsl"
#include "/lib/agent_skin.glsl"

out vec2 texcoord;
out vec2 lmcoord;
out vec4 glcolor;
out vec3 viewNormal;
out vec3 viewPos;
out vec3 agentPos;      // one of Counter-Craft 2's meshes: skinned (mesh) space, for the lens window
flat out int agentOverlay; // its overlay row (below 8: hurt); -1: a vanilla vertex

void main() {
	vec4 vp;
	agentPos = vec3(0.0);
	agentOverlay = -1;
	if (agentMesh()) {
		vec3 n;
		agentPos = agentSkin(n);
		vp = gl_ModelViewMatrix * legsLean(PoseMat * vec4(agentPos, 1.0));
		viewNormal = normalize(mat3(gl_ModelViewMatrix) * (mat3(PoseMat) * n));
		lmcoord = (vec2(LightOverlay.xy) + 8.0) / 256.0; // the light comes per draw (as vanilla's light-map lookup)
		glcolor = vec4(1.0);
		agentOverlay = LightOverlay.w;
	} else {
		vp = gl_ModelViewMatrix * gl_Vertex;
		viewNormal = normalize(gl_NormalMatrix * gl_Normal);
		lmcoord = (gl_TextureMatrix[1] * gl_MultiTexCoord1).xy;
		glcolor = gl_Color;
	}
	viewPos = vp.xyz;
	gl_Position = taaJitter(gl_ProjectionMatrix * vp);
	texcoord = (gl_TextureMatrix[0] * gl_MultiTexCoord0).xy;
	lmcoord = clamp(lmcoord * 33.05 / 32.0 - 1.05 / 32.0, 0.0, 1.0);
}
