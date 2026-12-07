#version 330
#extension GL_ARB_separate_shader_objects : require

// Counter-Craft 2: an agent's (or its gun's) glow outline (X-Ray, the Glowing effect), skinned on the GPU by agent.vsh,
// as minecraft:core/rendertype_outline draws one: where the texture shows, the glow's colour (AgentSkin.EnvUp here).

#include <minecraft:dynamictransforms.glsl>

uniform sampler2D Sampler0;

layout(std140) uniform AgentSkin {
    mat4 PoseMat;
    ivec4 LightOverlay;
    vec4 LensEye;
    vec4 LensCenter;
    vec4 LensNormal;
    vec4 EnvUp; // the glow's colour
    vec4 Bones[384];
};

layout(location = 6) in vec2 texCoord0;

layout(location = 0) out vec4 fragColor;

void main() {
    vec4 color = texture(Sampler0, texCoord0);
    if (color.a == 0.0) {
        discard;
    }
    fragColor = vec4(ColorModulator.rgb * EnvUp.rgb, ColorModulator.a);
}
