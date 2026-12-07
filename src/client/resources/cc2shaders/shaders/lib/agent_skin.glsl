// Skinning Counter-Craft 2's meshes (lib/agent.glsl), for the vertex shaders.
#ifndef CC2_AGENT_SKIN
#define CC2_AGENT_SKIN

#include "/lib/agent.glsl"

/** One of Counter-Craft 2's meshes (its light coordinate is negative: the marker on its bone indices). */
bool agentMesh() {
	return gl_MultiTexCoord1.x < -0.5;
}

/** The vertex skinned by its bones (weights in the colour, indices in the light coordinate: 7 bits each), in mesh space. */
vec3 agentSkin(out vec3 normal) {
	ivec2 ids = ivec2(gl_MultiTexCoord1.xy);
	ivec4 bone = ivec4(ids.x & 127, (ids.x >> 7) & 127, ids.y & 127, (ids.y >> 7) & 127);
	vec4 position = vec4(gl_Vertex.xyz, 1.0);
	vec3 skinned = vec3(0.0);
	normal = vec3(0.0);
	float total = 0.0;
	for (int i = 0; i < 4; i++) {
		float w = gl_Color[i];
		if (w > 0.0) {
			int b = bone[i] * 3;
			skinned += w * vec3(dot(Bones[b], position), dot(Bones[b + 1], position), dot(Bones[b + 2], position));
			normal += w * vec3(dot(Bones[b].xyz, gl_Normal), dot(Bones[b + 1].xyz, gl_Normal), dot(Bones[b + 2].xyz, gl_Normal));
			total += w;
		}
	}
	if (total <= 0.0) {
		normal = gl_Normal;
		return gl_Vertex.xyz;
	}
	return skinned / total;
}

/**
 * Your own first-person legs (LensNormal.w -1), leaning back (camera-relative world): not at all at the feet
 * (LensCenter.z, their height), LensCenter.xy (x, z) at their cut-off top (LensCenter.w), by the square of the height
 * between. The feet stay over their shadow, the top is never in view, the same at every pitch.
 */
vec4 legsLean(vec4 world) {
	if (LensNormal.w < -0.5) {
		float f = clamp((world.y - LensCenter.z) / max(LensCenter.w - LensCenter.z, 0.05), 0.0, 1.0);
		world.xz += LensCenter.xy * f * f;
	}
	return world;
}

#endif
