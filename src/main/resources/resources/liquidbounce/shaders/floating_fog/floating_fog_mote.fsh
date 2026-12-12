#version 330
#extension GL_ARB_separate_shader_objects : require

// 100% faithful port of NeoRaven's `onyx_floating_fog_mote.fsh` to MC 26.3 GLSL 330.

layout(location = 0) in vec2 vUv;
layout(location = 1) in float vOpacity;
layout(location = 0) out vec4 fragColor;

layout(std140) uniform FloatingFogMoteData {
    vec4 uVp0;
    vec4 uVp1;
    vec4 uVp2;
    vec4 uVp3;
    vec4 uMoteColor;
};

void main() {
    vec2 point = abs(vUv * 2.0 - 1.0);
    float glow = 1.0 - smoothstep(0.12, 0.98, length(point));
    float core = 1.0 - smoothstep(0.16, 0.39, max(point.x, point.y));
    float alpha = vOpacity * (0.36 * glow * glow + 0.64 * core);
    if (alpha <= 0.002) discard;
    fragColor = vec4(mix(uMoteColor.rgb, vec3(0.98, 0.99, 1.0), 0.72), alpha);
}
