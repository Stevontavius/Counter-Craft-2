// The shadow map's distortion (more of its texels near the player), shared by the shadow pass and its lookups.
#ifndef CC2_DISTORT
#define CC2_DISTORT

const float SHADOW_DISTORT = 0.85;

vec3 distortShadow(vec3 p) {
	float d = length(p.xy);
	p.xy /= (1.0 - SHADOW_DISTORT) + d * SHADOW_DISTORT;
	p.z *= 0.25;
	return p;
}

#endif
