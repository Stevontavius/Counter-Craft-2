// TAA's jitter: each frame the world is drawn shifted by a fraction of a pixel (a Halton 2,3 pattern over 8 frames),
// and composite2 blends the frames, so edges come out smooth. The hand isn't jittered (Counter-Craft 2's own TAA leaves
// the viewmodel out too).
#ifndef CC2_TAA
#define CC2_TAA

uniform int frameCounter;
uniform float viewWidth;
uniform float viewHeight;

float halton(int i, int b) {
	float f = 1.0;
	float r = 0.0;
	while (i > 0) {
		f /= float(b);
		r += f * float(i % b);
		i /= b;
	}
	return r;
}

/** This frame's offset, in pixels (-0.5 to 0.5 each way). */
vec2 taaOffset() {
	int i = frameCounter % 8 + 1;
	return vec2(halton(i, 2), halton(i, 3)) - 0.5;
}

/** A clip-space position shifted by this frame's offset (with TAA on, and not for the hand). */
vec4 taaJitter(vec4 pos) {
#if AA == 2 && !defined HAND
	pos.xy += taaOffset() * 2.0 / vec2(viewWidth, viewHeight) * pos.w;
#endif
	return pos;
}

#endif
