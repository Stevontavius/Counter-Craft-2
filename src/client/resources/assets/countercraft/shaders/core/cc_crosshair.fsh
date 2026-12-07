#version 330
#extension GL_ARB_separate_shader_objects : require

// Counter-Craft 2: CS2's crosshair laid over the frame in linear light, as CS2 blends it (CrosshairRenderer). Sampler0:
// the crosshair, each pixel's colour (sRGB) and alpha as CS2 composites its fill over its outline; Sampler1: the frame
// as it was before the GUI drew (a copy the same size as the screen, so gl_FragCoord addresses it either way up).

layout(std140) uniform DynamicTransforms {
    mat4 ModelViewMat;
    mat4 TextureMat;
    vec4 ColorModulator;
    vec3 ModelOffset;
};

uniform sampler2D Sampler0;
uniform sampler2D Sampler1;

layout(location = 0) in vec2 texCoord0;
layout(location = 1) in vec4 vertexColor;

layout(location = 0) out vec4 fragColor;

vec3 toLinear(vec3 c) {
    return mix(c / 12.92, pow((c + 0.055) / 1.055, vec3(2.4)), step(0.04045, c));
}

vec3 toSrgb(vec3 c) {
    c = clamp(c, 0.0, 1.0);
    return mix(c * 12.92, 1.055 * pow(c, vec3(1.0 / 2.4)) - 0.055, step(0.0031308, c));
}

void main() {
    vec4 x = texture(Sampler0, texCoord0);
    if (x.a == 0.0) {
        discard;
    }
    vec3 bg = texelFetch(Sampler1, ivec2(gl_FragCoord.xy), 0).rgb;
    fragColor = vec4(toSrgb(mix(toLinear(bg), toLinear(x.rgb), x.a)), 1.0);
}
