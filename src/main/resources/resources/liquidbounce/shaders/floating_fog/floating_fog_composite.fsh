#version 330
#extension GL_ARB_separate_shader_objects : require

// 100% faithful port of NeoRaven's `onyx_floating_fog_composite.fsh` to MC 26.3 GLSL 330.
// 4-tap bilateral depth-aware upsample preserving subpixel foreground silhouettes.

layout(location = 0) in vec2 texCoord;
layout(location = 0) out vec4 fragColor;

uniform sampler2D DepthSampler;
uniform sampler2D FogSampler;

layout(std140) uniform FloatingFogCompositeData {
    vec4 uFogMeta;   // xy = uFogSize, z = proj[2][2], w = proj[3][2]
    vec4 uDepthConv; // x = clipZScale, y = clipZBias, z = reversedZ (>0.5), w = unused
};

float eyeDepth(vec2 coord) {
    float depth = textureLod(DepthSampler, coord, 0.0).r;
    bool isSky = (uDepthConv.z > 0.5) ? (depth <= 0.000001) : (depth >= 0.999999);
    if (isSky) return 192.0;
    float clipZ = depth * uDepthConv.x + uDepthConv.y;
    float denom = abs(clipZ + uFogMeta.z);
    if (denom < 0.00001) return 192.0;
    return min(192.0, abs(uFogMeta.w) / denom);
}

void accumulate(vec2 pixel, float bilinear, float reference, vec2 fogSize, inout vec4 fog, inout float total) {
    vec2 coord = (clamp(pixel, vec2(0.0), fogSize - 1.0) + 0.5) / fogSize;
    float depth = eyeDepth(coord);
    float difference = abs(depth - reference) / max(0.45, reference * 0.032);
    float weight = bilinear * (exp(-difference) + 0.0001);
    float path = min(1.0, reference / max(depth, 0.001));
    fog += textureLod(FogSampler, coord, 0.0) * (weight * path);
    total += weight;
}

void main() {
    vec2 fogSize = uFogMeta.xy;
    vec2 pixel = texCoord * fogSize - 0.5;
    vec2 base = floor(pixel);
    vec2 f = fract(pixel);
    float reference = eyeDepth(texCoord);
    vec4 fog = vec4(0.0);
    float total = 0.0;
    accumulate(base, (1.0 - f.x) * (1.0 - f.y), reference, fogSize, fog, total);
    accumulate(base + vec2(1.0, 0.0), f.x * (1.0 - f.y), reference, fogSize, fog, total);
    accumulate(base + vec2(0.0, 1.0), (1.0 - f.x) * f.y, reference, fogSize, fog, total);
    accumulate(base + vec2(1.0, 1.0), f.x * f.y, reference, fogSize, fog, total);
    fragColor = fog / max(total, 0.0001);
}
