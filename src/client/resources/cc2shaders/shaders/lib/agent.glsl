// Counter-Craft 2's own meshes (agents, their guns, ragdolls, the viewmodel, dropped guns, GPU-drawn mobs) come to the
// pack as vertices in their rest pose with a block of bone matrices per draw (AgentSkin: the same block Counter-Craft 2's
// own shaders/core/agent.vsh skins from), so they're skinned here, on the GPU. Their vertices carry a marker no vanilla
// vertex has: a negative light-map coordinate (the bone indices are there; the light comes in the block).
#ifndef CC2_AGENT
#define CC2_AGENT

layout(std140) uniform AgentSkin {
	mat4 PoseMat;       // mesh space to camera-relative world (the entity's pose)
	ivec4 LightOverlay; // xy: the light (block, sky, 0-240), zw: the overlay (w below 8: hurt)
	vec4 LensEye;       // an aimed scope's lens window, in skinned space: the eye; w: the legs' near clip (blocks, 0: none)
	vec4 LensCenter;    // the window's centre, w its radius (your first-person legs: their lean x, z, feet and top heights)
	vec4 LensNormal;    // its axis away from the eye, w 1 when there's a window (-1: the legs' lean)
	vec4 EnvUp;
	vec4 Bones[384];    // up to 128 bones, each a 3x4 row-major skinning matrix
};

#endif
