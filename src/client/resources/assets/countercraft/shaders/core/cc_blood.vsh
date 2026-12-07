#version 330
#extension GL_ARB_separate_shader_objects : require

// Counter-Craft 2: minecraft:core/entity for CS2's blood (BloodFx, without a shader pack). Its billboards are lit by the
// light map only (an entity's two-light shading left the back of each billboard at a dark 0.4: CS2 doesn't shade its
// sprays so), and two vertex attributes carry the blood's own data instead of an overlay and a normal:
// - UV1: where the flipbook's next frame is, from this one (UV units x 16384); cc_blood.fsh crossfades into it
// - Normal.x: how far into the next frame (0..1); Normal.y: CS2's erosion on top of the atlas' own (0..1)

#include <minecraft:fog.glsl>
#include <minecraft:dynamictransforms.glsl>
#include <minecraft:projection.glsl>
#include <minecraft:sample_lightmap.glsl>

layout(location = 0) in vec3 Position;
layout(location = 1) in vec4 Color;
layout(location = 2) in vec2 UV0;
layout(location = 3) in ivec2 UV1;
layout(location = 4) in ivec2 UV2;
layout(location = 5) in vec3 Normal;

#if !defined(NO_OVERLAY) && !defined(OIT_ALPHA_ONLY)
uniform sampler2D Sampler1;
#endif

#if !defined(EMISSIVE) && !defined(OIT_ALPHA_ONLY)
uniform sampler2D Sampler2;
#endif

layout(location = 0) out float sphericalVertexDistance;
layout(location = 1) out float cylindricalVertexDistance;

#ifdef PER_FACE_LIGHTING
layout(location = 2) out vec4 vertexPerFaceColorBack;
layout(location = 3) out vec4 vertexPerFaceColorFront;
#else
layout(location = 2) out vec4 vertexColor;
#endif

#ifndef EMISSIVE
layout(location = 4) out vec4 lightMapColor;
#endif

#ifndef NO_OVERLAY
layout(location = 5) out vec4 overlayColor;
#endif

layout(location = 6) out vec2 texCoord0;
layout(location = 8) out vec2 texCoordNext;
layout(location = 9) out vec2 bloodData;

void main() {
    gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);

    sphericalVertexDistance = fog_spherical_distance(Position);
    cylindricalVertexDistance = fog_cylindrical_distance(Position);

#ifdef PER_FACE_LIGHTING
    vertexPerFaceColorBack = Color;
    vertexPerFaceColorFront = Color;
#else
    vertexColor = Color;
#endif

#if !defined(EMISSIVE) && !defined(OIT_ALPHA_ONLY)
    lightMapColor = sample_lightmap(Sampler2, UV2);
#endif

#if !defined(NO_OVERLAY) && !defined(OIT_ALPHA_ONLY)
    // no hurt flash: the overlay texture's "none" texel (OverlayTexture.NO_OVERLAY)
    overlayColor = texelFetch(Sampler1, ivec2(0, 10), 0);
#endif

    texCoord0 = UV0;
    texCoordNext = UV0 + vec2(UV1) / 16384.0;
    bloodData = Normal.xy;
}
