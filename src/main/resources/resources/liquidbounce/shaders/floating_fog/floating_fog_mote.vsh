#version 330
#extension GL_ARB_separate_shader_objects : require

// 100% faithful port of NeoRaven's `onyx_floating_fog_mote.vsh` to MC 26.3 GLSL 330.

layout(location = 0) in vec3 Position;
layout(location = 1) in vec2 UV0;
layout(location = 2) in vec4 Color;

layout(std140) uniform FloatingFogMoteData {
    vec4 uVp0;
    vec4 uVp1;
    vec4 uVp2;
    vec4 uVp3;
    vec4 uMoteColor;
};

layout(location = 0) out vec2 vUv;
layout(location = 1) out float vOpacity;

void main() {
    mat4 vp = mat4(uVp0, uVp1, uVp2, uVp3);
    gl_Position = vp * vec4(Position, 1.0);
    vUv = UV0;
    vOpacity = Color.a;
}
