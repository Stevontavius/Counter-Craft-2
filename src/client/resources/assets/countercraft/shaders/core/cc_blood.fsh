#version 330
#extension GL_ARB_separate_shader_objects : require

// Counter-Craft 2: minecraft:core/entity for CS2's blood (see cc_blood.vsh), plus its flipbook crossfaded into the next
// frame (CS2 blends its frames with motion vectors, so they flow rather than step) and CS2's alpha erosion
// (SourceAlphaValueToMapToZero: alpha under it is gone, the rest stretched back up to full: the spray thins to drops).
// No alpha cutout (the translucent entity pipeline's 0.1): it writes no depth, and most of CS2's mist is fainter.

#include <minecraft:fog.glsl>
#include <minecraft:dynamictransforms.glsl>
#include <minecraft:oit.glsl>

uniform sampler2D Sampler0;

layout(location = 0) in float sphericalVertexDistance;
layout(location = 1) in float cylindricalVertexDistance;
#ifdef PER_FACE_LIGHTING
layout(location = 2) in vec4 vertexPerFaceColorBack;
layout(location = 3) in vec4 vertexPerFaceColorFront;
#else
layout(location = 2) in vec4 vertexColor;
#endif

#ifndef EMISSIVE
layout(location = 4) in vec4 lightMapColor;
#endif

#ifndef NO_OVERLAY
layout(location = 5) in vec4 overlayColor;
#endif

layout(location = 6) in vec2 texCoord0;
layout(location = 8) in vec2 texCoordNext;
layout(location = 9) in vec2 bloodData;

#ifndef OIT_ALPHA_ONLY
layout(location = 0) out vec4 fragColor;
#endif

vec4 calculateFinalColor(vec4 color) {
    #ifndef NO_OVERLAY
    color.rgb = mix(overlayColor.rgb, color.rgb, overlayColor.a);
    #endif

    #ifndef EMISSIVE
    color *= lightMapColor;
    #endif

    #ifdef OIT_ACCUMULATE
    color = sampleColorForAccumulation(color);
    vec4 fogColor = vec4(FogColor.rgb * color.a, FogColor.a);
    #else
    vec4 fogColor = FogColor;
    #endif

    return apply_fog(color, sphericalVertexDistance, cylindricalVertexDistance, FogEnvironmentalStart, FogEnvironmentalEnd, FogRenderDistanceStart, FogRenderDistanceEnd, fogColor);
}

void main() {
    vec4 color = mix(texture(Sampler0, texCoord0), texture(Sampler0, texCoordNext), clamp(bloodData.x, 0.0, 1.0));
    float erode = clamp(bloodData.y, 0.0, 0.99);
    color.a = clamp((color.a - erode) / (1.0 - erode), 0.0, 1.0);

    #ifdef OIT_ADDITIVE
    color.a = min(0.99, color.a);
    #endif

    if (color.a < 0.004) {
        discard;
    }

    #ifdef PER_FACE_LIGHTING
    vec4 faceVertexColor = gl_FrontFacing ? vertexPerFaceColorFront : vertexPerFaceColorBack;
    #else
    vec4 faceVertexColor = vertexColor;
    #endif

    color *= faceVertexColor * ColorModulator;

    #ifdef OIT_ALPHA_ONLY
    executeAlphaOnlyPhase(gl_FragCoord.z, color.a);
    #else
    fragColor = calculateFinalColor(color);
    #endif
}
