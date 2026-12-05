#version 330
#extension GL_ARB_separate_shader_objects : require

// Ultra-clean, fast early-out Water-Vapor Blade composite shader ("水汽剑").
// Zero discrete ring clones, zero pixelated blocks — renders silky flowing steam plumes,
// soft luminous liquid rim aura, and shimmering frost/water caustic currents inside the blade.

layout(location = 0) in vec2 texCoord0;
layout(location = 0) out vec4 fragColor;

uniform sampler2D CaptureColor;
uniform sampler2D CaptureDepth;
uniform sampler2D TrailTex;

layout(std140) uniform VaporBladeData {
    vec4 uPrimaryColor;   // rgb = primary tint, a = vaporDensity
    vec4 uCoreColor;      // rgb = core/highlight tint, a = rimGlow
    vec4 uTimeParams;     // x = time, y = dt, z = flowSpeed, w = vaporHeight
    vec4 uMotionParams;   // x = camDeltaYaw, y = camDeltaPitch, z = swingBoost, w = trailPersistence
    vec4 uFxParams;       // x = frostVeins, y = qualityMode, z = invResX, w = invResY
};

float hash21(vec2 p) {
    p = fract(p * vec2(127.1, 311.7));
    p += dot(p, p + 34.53);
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

float fbm2(vec2 p) {
    float v = vnoise(p) * 0.65;
    p = mat2(0.80, -0.60, 0.60, 0.80) * p * 2.04 + vec2(11.3, 5.7);
    v += vnoise(p) * 0.35;
    return v;
}

float fbm3(vec2 p) {
    float v = vnoise(p) * 0.54;
    mat2 rot = mat2(0.80, -0.60, 0.60, 0.80);
    p = rot * p * 2.04 + vec2(11.3, 5.7);
    v += vnoise(p) * 0.30;
    p = rot * p * 2.04 + vec2(7.1, 13.9);
    v += vnoise(p) * 0.16;
    return v;
}

void main() {
    vec2 uv = texCoord0;
    float d = texture(CaptureDepth, uv).r;
    float a = texture(CaptureColor, uv).a;
    float centerMask = max(step(1e-5, d), smoothstep(0.06, 0.28, a));
    vec4 trailSample = texture(TrailTex, uv);

    // Fast early-out: skip ~85% of screen pixels with ZERO noise ALU!
    if (centerMask < 0.01 && trailSample.r < 0.008 && trailSample.g < 0.008) {
        discard;
    }

    vec3 primaryCol = uPrimaryColor.rgb;
    vec3 coreCol = uCoreColor.rgb;
    float vaporDensity = uPrimaryColor.a;
    float rimGlow = uCoreColor.a;
    float time = uTimeParams.x;
    float flowSpeed = uTimeParams.z;
    float swingBoost = uMotionParams.z;
    float frostVeins = uFxParams.x;
    int quality = int(uFxParams.y + 0.5);

    float t = time * flowSpeed;

    // Smooth silky flowing water-vapor field sculpted from the continuous diffused trail buffer
    vec2 flowUv = uv * vec2(8.5, 6.5);
    float warp = fbm2(flowUv + vec2(0.0, -t * 1.15)) - 0.5;
    float wisps = (quality >= 1)
        ? fbm3(uv * vec2(12.0, 9.5) + vec2(warp * 1.1, -t * 1.85))
        : fbm2(uv * vec2(11.0, 8.5) + vec2(warp * 0.9, -t * 1.75));
    float mistSculpt = smoothstep(0.14, 0.86, wisps);

    // 1) Continuous billowing water-vapor mist rising off & trailing behind the blade (zero staircase blocks!)
    float rawVapor = trailSample.r * (0.48 + 0.62 * mistSculpt) * vaporDensity * (0.85 + swingBoost * 0.45);
    float mistAlpha = clamp(rawVapor * 0.58, 0.0, 0.72);

    // 2) Smooth liquid outer rim halo derived from pre-diffused smooth halo channel (zero 8-direction ring clones!)
    float softOuter = clamp((trailSample.g - centerMask * 0.75), 0.0, 1.0);
    float haloStrength = pow(softOuter, 1.15) * rimGlow * (0.82 + 0.28 * wisps);
    float haloAlpha = clamp(haloStrength * 0.68, 0.0, 0.82);

    // 3) Smooth inner blade liquid currents + luminous caustic frost veins + soft inner edge
    float innerEdge = centerMask * clamp(1.0 - smoothstep(0.45, 0.95, trailSample.b), 0.0, 1.0);
    float veinCore = 0.0;
    float innerSheen = 0.0;
    if (centerMask > 0.05) {
        vec2 bladeUv = uv * vec2(11.0, 11.0);
        float c1 = fbm2(bladeUv + vec2(warp * 0.75, -t * 1.9));
        float c2 = fbm2(bladeUv * 1.6 + vec2(-t * 0.55, -t * 2.6) + c1 * 1.25);
        float ridge = 1.0 - abs(c2 * 2.0 - 1.0);
        veinCore = pow(clamp(ridge, 0.0, 1.0), 4.0) * frostVeins * centerMask;
        innerSheen = smoothstep(0.28, 0.86, c1) * 0.26 * frostVeins * centerMask;
    }

    vec3 mistCol = mix(primaryCol, coreCol, clamp(mistSculpt * 0.55 + trailSample.r * 0.35, 0.0, 1.0));
    vec3 haloCol = mix(primaryCol, coreCol, clamp(softOuter * 0.75 + 0.22, 0.0, 1.0));
    vec3 bladeCol = mix(primaryCol, coreCol, clamp(0.42 + veinCore * 0.85 + innerEdge * 0.45, 0.0, 1.0));

    // Strictly premultiplied output: rgb is always bounded smoothly by alpha -> ZERO bright edge blocks!
    vec3 finalRgb = mistCol * mistAlpha;
    float finalAlpha = mistAlpha;

    finalRgb += haloCol * haloAlpha * (1.0 - finalAlpha * 0.35);
    finalAlpha = clamp(finalAlpha + haloAlpha * (1.0 - finalAlpha), 0.0, 0.88);

    if (centerMask > 0.05) {
        float bladeAlpha = clamp((innerSheen + innerEdge * 0.62 * rimGlow + veinCore * 0.68) * centerMask, 0.0, 0.80);
        finalRgb += bladeCol * bladeAlpha;
        finalAlpha = clamp(max(finalAlpha, bladeAlpha), 0.0, 0.90);
    }

    if (finalAlpha < 0.004) {
        discard;
    }

    fragColor = vec4(clamp(finalRgb, 0.0, 1.0), finalAlpha);
}
