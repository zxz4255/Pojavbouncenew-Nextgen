#version 330
#extension GL_ARB_separate_shader_objects : require

// Smooth continuous rising water-vapor + soft aura simulation buffer for VaporBlade ("水汽剑").
// Runs at 1/2 resolution with isotropic Gaussian diffusion so rising vapor & outer glow are
// 100% organic, silky fluid mist with ZERO blocky pixel artifacts.

layout(location = 0) in vec2 texCoord0;
layout(location = 0) out vec4 fragColor;

uniform sampler2D CaptureColor;
uniform sampler2D CaptureDepth;
uniform sampler2D PrevTrail;

layout(std140) uniform VaporBladeData {
    vec4 uPrimaryColor;   // rgb = primary tint, a = vaporDensity
    vec4 uCoreColor;      // rgb = core/highlight tint, a = rimGlow
    vec4 uTimeParams;     // x = time, y = dt, z = flowSpeed, w = vaporHeight
    vec4 uMotionParams;   // x = camDeltaYaw, y = camDeltaPitch, z = swingBoost, w = trailPersistence
    vec4 uFxParams;       // x = frostVeins, y = qualityMode, z = invResX, w = invResY
};

float hash21(vec2 p) {
    p = fract(p * vec2(123.34, 456.21));
    p += dot(p, p + 45.32);
    return fract(p.x * p.y);
}

float vnoise(vec2 p) {
    vec2 i = floor(p);
    vec2 f = fract(p);
    f = f * f * (3.0 - 2.0 * f);
    float a = hash21(i);
    float b = hash21(i + vec2(1.0, 0.0));
    float c = hash21(i + vec2(0.0, 1.0));
    float d = hash21(i + vec2(1.0, 1.0));
    return mix(mix(a, b, f.x), mix(c, d, f.x), f.y);
}

float rawMask(vec2 uv) {
    if (uv.x < 0.0 || uv.x > 1.0 || uv.y < 0.0 || uv.y > 1.0) return 0.0;
    float d = texture(CaptureDepth, uv).r;
    float a = texture(CaptureColor, uv).a;
    return max(step(1e-5, d), smoothstep(0.05, 0.25, a));
}

// Smooth circular 9-tap pre-filtered silhouette mask (eliminates Minecraft pixel staircase blocks!)
float smoothMask(vec2 uv, vec2 stepPx) {
    float c = rawMask(uv) * 0.24;
    float ax = (
        rawMask(uv + vec2(stepPx.x, 0.0)) +
        rawMask(uv - vec2(stepPx.x, 0.0)) +
        rawMask(uv + vec2(0.0, stepPx.y)) +
        rawMask(uv - vec2(0.0, stepPx.y))
    ) * 0.12;
    vec2 dg = stepPx * 0.7071;
    float di = (
        rawMask(uv + dg) +
        rawMask(uv - dg) +
        rawMask(uv + vec2(dg.x, -dg.y)) +
        rawMask(uv + vec2(-dg.x, dg.y))
    ) * 0.07;
    return c + ax + di;
}

void main() {
    vec2 uv = texCoord0;
    float time = uTimeParams.x;
    float dt = clamp(uTimeParams.y, 0.001, 0.05);
    float flowSpeed = uTimeParams.z;
    float vaporHeight = uTimeParams.w;
    float persistence = uMotionParams.w;
    float swingBoost = uMotionParams.z;
    vec2 texel = uFxParams.zw;

    float t = time * flowSpeed;
    float dtNorm = dt * 60.0;

    // Gentle turbulent curl drift + upward buoyancy (OpenGL uv.y = 0 at bottom, 1 at top -> subtract y to advect UP)
    float curlX = (vnoise(uv * vec2(7.5, 5.5) - vec2(0.0, t * 1.25)) - 0.5) * 2.0;
    float curlY = (vnoise(uv * vec2(11.0, 9.0) + vec2(t * 0.4, -t * 1.75)) - 0.5) * 2.0;

    vec2 advect = vec2(
        curlX * 0.0036 * flowSpeed + uMotionParams.x * 0.0024,
        -(0.0046 * flowSpeed * vaporHeight) + curlY * 0.0012 - uMotionParams.y * 0.0020
    ) * dtNorm;

    vec2 prevUv = uv + advect;
    vec4 prev = vec4(0.0);
    if (prevUv.x >= 0.0 && prevUv.x <= 1.0 && prevUv.y >= 0.0 && prevUv.y <= 1.0) {
        // Smooth 9-tap isotropic Gaussian diffusion so rising steam expands seamlessly like real mist
        vec2 b = texel * 1.85;
        vec2 bd = b * 0.7071;
        prev = texture(PrevTrail, prevUv) * 0.24
             + (texture(PrevTrail, prevUv + vec2(b.x, 0.0)) +
                texture(PrevTrail, prevUv - vec2(b.x, 0.0)) +
                texture(PrevTrail, prevUv + vec2(0.0, b.y)) +
                texture(PrevTrail, prevUv - vec2(0.0, b.y))) * 0.125
             + (texture(PrevTrail, prevUv + bd) +
                texture(PrevTrail, prevUv - bd) +
                texture(PrevTrail, prevUv + vec2(bd.x, -bd.y)) +
                texture(PrevTrail, prevUv + vec2(-bd.x, bd.y))) * 0.065;
    }

    float decay = pow(clamp(persistence, 0.35, 0.94), dtNorm);
    float oldVapor = prev.r * decay;
    float oldHalo = prev.g * (decay * 0.72);

    // Smooth anti-aliased silhouette + soft circular outer halo (stored in G channel!)
    float tightMask = smoothMask(uv, texel * 1.2);
    float wideHalo = smoothMask(uv, texel * 3.4);
    float outerRing = clamp(wideHalo * (1.0 - tightMask * 0.65), 0.0, 1.0);

    // Modulate steam emission gently with organic wispy noise
    float wisp = 0.58 + 0.42 * vnoise(uv * vec2(14.0, 12.0) + vec2(t * 0.55, -t * 2.4));
    float swingGain = 1.0 + swingBoost * 1.15;

    float emitVapor = clamp((outerRing * 0.95 + tightMask * 0.42) * wisp * swingGain, 0.0, 1.0);
    float newVapor = clamp(max(oldVapor, emitVapor * 0.88), 0.0, 1.0);
    float newHalo = clamp(max(oldHalo, wideHalo * (0.85 + swingBoost * 0.35)), 0.0, 1.0);

    fragColor = vec4(newVapor, newHalo, tightMask, 1.0);
}
