#version 330
#extension GL_ARB_separate_shader_objects : require

#include <minecraft:dynamictransforms.glsl>
#include <liquidbounce:clickgui/glass_common.glsl>

layout(location = 0) in vec2 vLocalPos;
layout(location = 1) in vec4 vColor;
layout(location = 2) flat in vec2 vHalfSize;
layout(location = 3) flat in vec4 vParams;   // x: radius, y: paramA, z: paramB, w: paramC
layout(location = 4) in vec2 vScreen;
layout(location = 5) flat in float vMode;

layout(location = 0) out vec4 fragColor;

uniform sampler2D Sampler0;

const float PI = 3.14159265359;
const float TWO_PI = 6.28318530718;

// Collapses 3-tap chromatic dispersion into a single tap when |disp| < 0.06px on half-res blur.
vec3 sampleBackdropRefracted(vec2 screenUv, vec2 normal, float bezel, float dispersion) {
    vec2 refrUv = clamp(screenUv + normal * bezel, vec2(0.002), vec2(0.998));
    vec2 disp = normal * dispersion;
    if (dot(disp, disp) < 1e-9) {
        return texture(Sampler0, refrUv).rgb;
    }
    float r = texture(Sampler0, clamp(refrUv + disp, vec2(0.002), vec2(0.998))).r;
    float g = texture(Sampler0, refrUv).g;
    float b = texture(Sampler0, clamp(refrUv - disp, vec2(0.002), vec2(0.998))).b;
    return vec3(r, g, b);
}

// Wrap signed angular distance into [-PI, +PI]
float angleDelta(float a, float b) {
    return mod(a - b + PI, TWO_PI) - PI;
}

// Exact analytical gradient (dh/dx, dh/dy) of the 2-mode domain-warped fluid heightfield.
// Replaces 4-tap central finite difference (24 trig calls -> 8 trig calls) with zero visual loss.
vec2 pharosFluidGrad(vec2 pos, float phase) {
    vec2 u = vec2(pos.x * 0.026, pos.y * 0.042);
    float cp = cos(phase);
    float sp = sin(phase);
    float a = u.y * 1.15 + u.x * 0.55 + phase;
    float b = u.x * 0.95 - u.y * 0.65 - phase;
    float sa = sin(a);
    float ca = cos(a);
    float sb = sin(b);
    float cb = cos(b);
    float wx = u.x + 0.48 * sa + 0.22 * cp;
    float wy = u.y + 0.48 * cb + 0.22 * sp;

    float c1 = cos(wx * 1.20 + wy * 0.80 + phase);
    float c2 = cos(wx * 0.78 - wy * 1.45 - phase);
    float dhdwx = 1.20 * c1 + 0.429 * c2;
    float dhdwy = 0.80 * c1 - 0.7975 * c2;

    float dwxdux = 1.0 + 0.264 * ca;
    float dwxduy = 0.552 * ca;
    float dwydux = -0.456 * sb;
    float dwyduy = 1.0 + 0.312 * sb;

    return vec2(
        0.026 * (dhdwx * dwxdux + dhdwy * dwydux),
        0.042 * (dhdwx * dwxduy + dhdwy * dwyduy)
    );
}

void main() {
    vec4 baseColor = vColor * ColorModulator;
    float radius = vParams.x;
    float paramA = vParams.y;
    float paramB = vParams.z;
    float paramC = vParams.w;

    int mode = int(floor(vMode + 0.5));

    // =========================================================================
    // MODE 0: Dual-Mode Outer Aura / Elevation Shadow
    //   paramB < 0.5 : Standard dark dual-layer elevation shadow (DarkGlass)
    //   paramB >= 0.5: Luminous cool-pearl ambient outer bloom halo (video2.mp4 LiquidGlass!)
    //                  paramC = fillRatio (concentrates bloom along filled half + softly around card)
    // =========================================================================
    if (mode == 0) {
        float spread = max(paramA * 32.0, 1.0);
        float dBody = sdCssRoundedBox(vLocalPos, vHalfSize, radius, radius, radius, radius);

        if (paramB >= 0.5) {
            if (dBody <= -2.0) discard;
            float dOut = max(dBody, 0.0);
            float sigma = max(spread * 0.46, 3.0);
            float invExpR = 1.0 / max(spread * 0.54, 3.0);
            float haloGlow = exp(-(dOut * dOut) / (2.0 * sigma * sigma)) * 0.62
                           + exp(-dOut * invExpR) * 0.38;
            if (haloGlow <= 0.001) discard;
            float outsideMask = smoothstep(-2.0, 2.0, dBody);

            float fillRatio = paramC;
            float fillWeight = 1.0;
            if (fillRatio < 0.985) {
                float normX = clamp((vLocalPos.x + vHalfSize.x) / max(vHalfSize.x * 2.0, 1.0), 0.0, 1.0);
                fillWeight = 0.30 + 0.70 * (1.0 - smoothstep(fillRatio - 0.08, fillRatio + 0.16, normX));
            }

            float dither = bayerDither4x4(gl_FragCoord.xy) * (1.0 / 255.0);
            float outAlpha = clamp(baseColor.a * haloGlow * outsideMask * fillWeight + dither * step(0.003, haloGlow), 0.0, 1.0);
            if (outAlpha <= 0.002) discard;

            fragColor = vec4(baseColor.rgb, outAlpha);
            return;
        }

        vec2 shiftedPos = vLocalPos - vec2(0.0, min(spread * 0.20, 4.0));
        float dShifted = sdCssRoundedBox(shiftedPos, vHalfSize, radius, radius, radius, radius);

        float shadowFactor = evalGlassElevationShadow(dShifted, dBody, spread);
        if (shadowFactor <= 0.001) discard;
        float dither = bayerDither4x4(gl_FragCoord.xy) * (1.2 / 255.0);
        float outAlpha = clamp(baseColor.a * shadowFactor + dither * step(0.003, shadowFactor), 0.0, 1.0);
        if (outAlpha <= 0.002) discard;

        fragColor = vec4(baseColor.rgb, outAlpha);
        return;
    }

    // =========================================================================
    // MODE 1: Pixel-Exact video2.mp4 Pharos Liquid-Glass Card Container
    //   paramA = fillRatio (0..1; >= 0.985 renders full pill or clean C-arc frost card)
    //   paramB = sloshAmp  (0..1 -> wave amplitude; >= 0.45 on full cards shows right meniscus)
    //   paramC = wavePhase (0..1 -> seamless periodic animation phase)
    //   Color  = subtle cool tint + overall opacity in alpha
    // =========================================================================
    if (mode == 1) {
        vec3 sdfGrad = sdCssRoundedBoxGrad(vLocalPos, vHalfSize, radius, radius, radius, radius);
        float d = sdfGrad.x;
        vec2 n = sdfGrad.yz;

        float bodyMask = 1.0 - smoothstep(-0.75, 0.75, d);
        if (bodyMask <= 0.002) discard;

        float width = max(vHalfSize.x * 2.0, 1.0);
        float edgeDist = clamp(-d, 0.0, 26.0);
        float normY = vLocalPos.y / max(vHalfSize.y, 1.0);
        float phase = paramC * TWO_PI;

        float bezelZone = exp(-edgeDist * 0.36);
        float fillRatio = paramA;
        float topSheen = exp(-max(vLocalPos.y + vHalfSize.y, 0.0) * (1.0 / 11.0)) * 0.055;
        float grain = frostMicroGrain(gl_FragCoord.xy) * 0.009;

        bool isWaveProgress = (fillRatio > 0.015 && fillRatio < 0.985);
        bool isFullMeniscusPill = (fillRatio >= 0.985 && paramB >= 0.45);

        vec3 glassRgb;
        float glassAlpha;

        if (isWaveProgress || isFullMeniscusPill) {
            // Evaluate cheap meniscus curve first so each half skips the other half's backdrop fetches
            float slosh = 1.8 + paramB * 3.6;
            float wavePx = sin(normY * 2.55 + phase) * slosh
                         + sin(normY * 5.00 - phase * 2.0) * (slosh * 0.30);

            float fillCenterX = isFullMeniscusPill
                ? (vHalfSize.x - 3.2 - (normY * normY) * 2.0)
                : (-vHalfSize.x + width * fillRatio);
            float waveX = fillCenterX + wavePx * (isFullMeniscusPill ? 0.28 : 1.0);
            float dxWave = vLocalPos.x - waveX;

            float liquidMask = 1.0 - smoothstep(-0.85, 1.25, dxWave);
            float distLeft = max(-dxWave, 0.0);
            float distRight = max(dxWave, 0.0);

            // Only evaluate analytical fluid gradient where liquid or meniscus right-spill is visible
            vec3 fluidN = vec3(0.0, 0.0, 1.0);
            float ribbon1 = 0.0;
            float ribbon2 = 0.0;
            float valley = 0.0;
            if (liquidMask > 0.001 || distRight < 16.0) {
                vec2 dh = pharosFluidGrad(vLocalPos, phase);
                fluidN = normalize(vec3(-dh.x * 14.0, -dh.y * 14.0, 1.0));
                float envProj = dot(fluidN, vec3(0.72, 0.54, 0.42));
                float r1t = (envProj - 0.56) * (1.0 / 0.21);
                float r2t = (envProj + 0.10) * (1.0 / 0.17);
                ribbon1 = exp(-(r1t * r1t));
                ribbon2 = exp(-(r2t * r2t)) * 0.45;
                valley  = smoothstep(0.12, 0.72, envProj);
            }

            vec3 filledCol = vec3(0.0);
            if (liquidMask > 0.001) {
                vec3 liquidBackdrop = sampleBackdropRefracted(
                    vScreen,
                    n * bezelZone + fluidN.xy * 0.45,
                    0.0050,
                    0.0009
                );
                liquidBackdrop = boostFrostVibrance(liquidBackdrop, 1.06);

                // FILLED LEFT HALF:
                vec3 smokyBase = mix(
                    liquidBackdrop * 0.56 + vec3(0.068, 0.084, 0.112),
                    vec3(0.185, 0.220, 0.280),
                    0.24
                );

                float fillU = clamp((vLocalPos.x + vHalfSize.x) / max(waveX + vHalfSize.x, 1.0), 0.0, 1.0);
                float swirlEnv = smoothstep(0.16, 0.88, fillU);

                filledCol = smokyBase * (1.0 - swirlEnv * 0.26 * (1.0 - valley));
                filledCol += vec3(0.82, 0.88, 0.96) * ((ribbon1 * 0.26 + ribbon2 * 0.13) * swirlEnv);

                float rampW = clamp(width * 0.09, 9.0, 16.0);
                float approach = exp(-distLeft / rampW);
                filledCol = mix(filledCol, vec3(0.84, 0.90, 0.98), approach * 0.34);
                filledCol += vec3(topSheen * 0.65);
            }

            vec3 unfilledCol = vec3(0.0);
            if (liquidMask < 0.999) {
                vec3 backdrop = sampleBackdropRefracted(
                    vScreen,
                    n,
                    bezelZone * 0.0062,
                    bezelZone * 0.0011
                );
                backdrop = boostFrostVibrance(backdrop, 1.06);
                // UNFILLED RIGHT HALF: ultra-clear softly blurred translucent glass
                unfilledCol = backdrop * 0.98 + vec3(0.024, 0.032, 0.046) + vec3(topSheen * 0.35);
            }

            glassRgb = mix(unfilledCol, filledCol, liquidMask);

            // RAZOR-THIN INCANDESCENT PURE-WHITE MENISCUS SPECULAR LIP (1.4-2.2px glowing white curve!)
            float ct = (dxWave + 0.75) * (1.0 / 1.35);
            float crestCore  = exp(-(ct * ct)) * smoothstep(1.6, -0.25, dxWave);
            float crestLip   = exp(-distLeft * (1.0 / 5.5)) * smoothstep(1.0, -0.7, dxWave) * 0.34;
            float rightSpill = exp(-distRight * (1.0 / 3.6)) * 0.26;
            float shimmer    = 0.88 + 0.12 * sin(normY * 3.6 - phase + ribbon1 * 2.0);
            glassRgb += vec3(0.96, 0.985, 1.0) * (crestCore * 1.18 + crestLip + rightSpill) * shimmer;

            // Subtle inner glass thickness along outer left/top/bottom of filled liquid (borderless!)
            if (liquidMask > 0.001) {
                float innerDepth = exp(-edgeDist * 0.28) * 0.15 * liquidMask * (1.0 - clamp(crestCore, 0.0, 1.0));
                glassRgb *= (1.0 - innerDepth);
            }

            glassAlpha = mix(0.70, 0.95, liquidMask) * baseColor.a;
        } else if (fillRatio >= 0.985) {
            vec3 backdrop = sampleBackdropRefracted(
                vScreen,
                n,
                bezelZone * 0.0062,
                bezelZone * 0.0011
            );
            backdrop = boostFrostVibrance(backdrop, 1.06);

            // SOFT FROSTED FULL CARD (Music Card, Watermark, Scoreboard, Armor Dock)
            vec2 uvCard = vLocalPos / max(vHalfSize, vec2(1.0));
            float arcR = length(vec2((uvCard.x - 0.12) * 0.95, (uvCard.y + 0.06) * 1.15));
            float arcT = (arcR - (0.72 + 0.04 * sin(phase))) * (1.0 / 0.19);
            float cArc = exp(-(arcT * arcT))
                       * smoothstep(-0.65, 0.30, uvCard.x + 0.25);

            float luma = dot(backdrop, vec3(0.299, 0.587, 0.114));
            vec3 coolFrost = backdrop * 0.72 + vec3(luma * 0.22) + vec3(0.045, 0.062, 0.095);
            glassRgb = coolFrost + vec3(0.85, 0.90, 0.98) * (cArc * 0.13 + topSheen * 0.85);
            glassAlpha = baseColor.a * 0.88;
        } else {
            vec3 backdrop = sampleBackdropRefracted(
                vScreen,
                n,
                bezelZone * 0.0062,
                bezelZone * 0.0011
            );
            backdrop = boostFrostVibrance(backdrop, 1.06);

            // Nearly empty (0%): pure ultra-clear softly blurred translucent frosted glass
            glassRgb = backdrop * 0.98 + vec3(0.024, 0.032, 0.046) + vec3(topSheen * 0.35);
            glassAlpha = baseColor.a * 0.70;
        }

        glassRgb += vec3(grain);

        float outAlpha = clamp(bodyMask * glassAlpha, 0.0, 1.0);
        if (outAlpha <= 0.002) discard;

        fragColor = vec4(clamp(glassRgb, 0.0, 1.0), outAlpha);
        return;
    }

    // =========================================================================
    // MODE 2: Pharos Dark Frosted Glass Card (video2.mp4 "Black" preset)
    //   paramA = frostStrength (0..1)
    //   paramB = leftAccentGlow (0..1; tints left side subtly for Potions/Notifications)
    //   paramC = rimStrength (0..1)
    //   Color  = RGB optional left glow accent OR dark tint, A = card opacity
    // =========================================================================
    if (mode == 2) {
        vec3 sdfGrad = sdCssRoundedBoxGrad(vLocalPos, vHalfSize, radius, radius, radius, radius);
        float d = sdfGrad.x;
        vec2 n = sdfGrad.yz;

        float bodyMask = 1.0 - smoothstep(-0.55, 0.55, d);
        if (bodyMask <= 0.002) discard;

        float edgeDist = clamp(-d, 0.0, 18.0);
        float bezelZone = exp(-edgeDist * 0.28);
        vec3 backdrop = sampleBackdropRefracted(vScreen, n, bezelZone * 0.0065, 0.0012);
        backdrop = boostFrostVibrance(backdrop, 1.08);

        // Deep obsidian frosted base
        vec3 darkObsidian = vec3(0.045, 0.052, 0.072);
        float frostMix = mix(0.62, 0.82, paramA);
        vec3 rgb = mix(backdrop * 0.52, darkObsidian, frostMix);

        // Subtle top inner glass sheen
        float topLight = smoothstep(vHalfSize.y, -vHalfSize.y, vLocalPos.y) * 0.045;
        rgb += vec3(0.80, 0.88, 1.0) * topLight;

        // Optional colored ambient left glow (matching Absorption blue / Saturation red pills!)
        if (paramB > 0.01) {
            float u = clamp((vLocalPos.x + vHalfSize.x) / max(vHalfSize.x * 2.0, 1.0), 0.0, 1.0);
            float radial = length(vec2(u * 2.4 - 0.35, vLocalPos.y / max(vHalfSize.y, 1.0) * 0.85));
            float aura = exp(-radial * 2.15) * paramB * 0.34;
            rgb += baseColor.rgb * aura;
        }

        // Crisp subtle Fresnel rim
        float rimRing = (1.0 - smoothstep(-0.45, 0.55, d)) * smoothstep(-1.45, -0.35, d);
        float nd = max(dot(n, vec2(-0.55, -0.83)), 0.0);
        float spec = 0.26 + (nd * nd) * 0.65;
        rgb += vec3(0.90, 0.94, 1.0) * rimRing * spec * paramC * 0.36;
        rgb += vec3(frostMicroGrain(gl_FragCoord.xy) * 0.010);

        float outAlpha = clamp(bodyMask * baseColor.a, 0.0, 1.0);
        if (outAlpha <= 0.002) discard;

        fragColor = vec4(clamp(rgb, 0.0, 1.0), outAlpha);
        return;
    }

    // =========================================================================
    // MODE 3: Traveling Luminous Perimeter / Corner Highlight Arc
    // =========================================================================
    if (mode == 3) {
        float d = sdCssRoundedBox(vLocalPos, vHalfSize, radius, radius, radius, radius);
        float strokeW = mix(0.8, 4.2, paramC);
        float glowSpan = max(strokeW * 2.4, 2.2);

        float dArc = abs(d - 0.35);
        // Fast reject interior/exterior pixels where both coreLine == 0 and softGlow < 0.0005
        if (dArc > glowSpan * 6.8) discard;

        float coreLine = 1.0 - smoothstep(strokeW * 0.35, strokeW * 0.95, dArc);
        float softGlow = exp(-dArc / glowSpan) * 0.42;

        vec2 normP = vLocalPos / max(vHalfSize, vec2(1.0));
        float ang = atan(normP.y, normP.x);
        float centerAng = paramA * TWO_PI - PI;
        float halfSpan = mix(0.14, 1.55, paramB);

        float da = abs(angleDelta(ang, centerAng));
        float arcMask = 1.0 - smoothstep(halfSpan * 0.48, halfSpan, da);

        float intensity = (coreLine + softGlow) * arcMask;
        float outAlpha = clamp(intensity * baseColor.a, 0.0, 1.0);
        if (outAlpha <= 0.002) discard;

        vec3 rgb = mix(baseColor.rgb, vec3(1.0), coreLine * 0.55);
        fragColor = vec4(rgb, outAlpha);
        return;
    }

    // =========================================================================
    // MODE 4: Anti-Aliased Glowing Circular Progress Ring / Spinner / Pulsing Dot
    // =========================================================================
    if (mode == 4) {
        float rOuter = min(vHalfSize.x, vHalfSize.y) - 2.0;
        if (rOuter <= 1.0) discard;

        int rawC = int(floor(paramC * 255.0 + 0.5));
        bool drawCenterDot = (rawC >= 128);
        float thickRatio = float(drawCenterDot ? (rawC - 128) : rawC) * (1.0 / 127.0);
        float strokeW = mix(1.4, rOuter * 0.36, thickRatio);
        float rMid = rOuter - strokeW * 0.5;
        float glowSpan = max(strokeW * 1.45, 2.0);

        float dist = length(vLocalPos);
        float dRing = abs(dist - rMid);
        float dotR = rMid * 0.38;
        if (dRing > glowSpan * 6.2 && (!drawCenterDot || dist - dotR > 18.0)) discard;

        float trackMask = 1.0 - smoothstep(strokeW * 0.45, strokeW * 0.55 + 0.85, dRing);

        float activeCore;
        float ringGlow;
        if (paramB >= 0.992) {
            // Full closed ring: skip atan/sin/cos entirely
            activeCore = trackMask;
            ringGlow = exp(-dRing / glowSpan) * 0.34;
        } else {
            float ang = mod(atan(vLocalPos.x, -vLocalPos.y) + TWO_PI, TWO_PI);
            float startAng = paramA * TWO_PI;
            float sweep = clamp(paramB, 0.0, 1.0) * TWO_PI;
            float relAng = mod(ang - startAng + TWO_PI, TWO_PI);

            float arcMask = 0.0;
            if (sweep > 0.001) {
                float inside = step(relAng, sweep);
                vec2 capStart = vec2(sin(startAng), -cos(startAng)) * rMid;
                vec2 capEnd   = vec2(sin(startAng + sweep), -cos(startAng + sweep)) * rMid;
                float dCap = min(length(vLocalPos - capStart), length(vLocalPos - capEnd));
                float capMask = 1.0 - smoothstep(strokeW * 0.44, strokeW * 0.56 + 0.75, dCap);
                arcMask = max(inside * trackMask, capMask);
            }
            activeCore = arcMask;
            ringGlow = exp(-dRing / glowSpan) * 0.34 * smoothstep(-0.15, 0.15, sweep - relAng);
        }

        float dotMask = 0.0;
        float dotGlow = 0.0;
        if (drawCenterDot) {
            dotMask = 1.0 - smoothstep(dotR - 0.65, dotR + 0.65, dist);
            dotGlow = exp(-max(dist - dotR, 0.0) * (1.0 / 3.0)) * 0.36;
        }

        float trackAlpha = trackMask * 0.18;
        float activeAlpha = clamp(activeCore + ringGlow + dotMask + dotGlow, 0.0, 1.0);
        float maxA = max(trackAlpha, activeAlpha);
        float totalAlpha = clamp(maxA * baseColor.a, 0.0, 1.0);
        if (totalAlpha <= 0.002) discard;

        vec3 trackRgb = vec3(0.42);
        vec3 activeRgb = mix(baseColor.rgb, vec3(1.0), (activeCore * 0.22 + dotMask * 0.35));
        vec3 finalRgb = mix(trackRgb, activeRgb, clamp(activeAlpha / max(maxA, 0.001), 0.0, 1.0));

        fragColor = vec4(clamp(finalRgb, 0.0, 1.0), totalAlpha);
        return;
    }

    // =========================================================================
    // MODE 5: Seamless Borderless Pharos Liquid ArrayList Frosted Row (video2.mp4)
    // =========================================================================
    if (mode == 5) {
        vec2 q = abs(vLocalPos) - vHalfSize;
        float d = max(q.x, q.y);
        float mask = 1.0 - smoothstep(-0.35, 0.35, d);
        if (mask <= 0.002) discard;

        vec3 backdrop = texture(Sampler0, clamp(vScreen, 0.001, 0.999)).rgb;
        backdrop = boostFrostVibrance(backdrop, 1.06);

        // Seamless frosted glass wash with zero top/bottom seams so rows merge continuously
        vec3 glassRgb = mix(backdrop * 0.88, baseColor.rgb, 0.26 * paramA);

        // Whisper-soft outer right glass edge luminescence (matches video2.mp4 k001/k004)
        if (paramB > 0.001) {
            float distRight = max(vHalfSize.x - vLocalPos.x, 0.0);
            float rightSheen = exp(-distRight * (1.0 / 4.2)) * paramB * 0.16;
            glassRgb += vec3(0.90, 0.95, 1.0) * rightSheen;
        }
        glassRgb += vec3(frostMicroGrain(gl_FragCoord.xy) * 0.008);

        float outAlpha = clamp(mask * baseColor.a, 0.0, 1.0);
        if (outAlpha <= 0.002) discard;
        fragColor = vec4(clamp(glassRgb, 0.0, 1.0), outAlpha);
        return;
    }

    discard;
}
