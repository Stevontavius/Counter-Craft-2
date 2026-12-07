#version 330
#extension GL_ARB_separate_shader_objects : require

// Minecraft Retakes' freeze time: the world in black and white (Gray 1), its colour coming back as Gray goes to 0.

uniform sampler2D InSampler;

layout(location = 0) in vec2 texCoord;

layout(std140) uniform RetakesGrayConfig {
    float Gray;
};

layout(location = 0) out vec4 fragColor;

void main() {
    vec4 col = texture(InSampler, texCoord);
    float luma = dot(col.rgb, vec3(0.2126, 0.7152, 0.0722));
    fragColor = vec4(mix(col.rgb, vec3(luma), Gray), 1.0);
}
