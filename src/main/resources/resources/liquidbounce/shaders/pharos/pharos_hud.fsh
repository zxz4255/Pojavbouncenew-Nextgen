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

vec3 sampleBackdropRefracted(vec2 screenUv, vec2 normal, float bezel, float dispersion) {
    vec2 refrUv = clamp(screenUv + normal * bezel, vec2(0.002), vec2(0.998));
    vec2 disp = normal * dispersion;
    float r = texture(Sampler0, clamp(refrUv + disp, vec2(0.002), vec2(0.998))).r;
    float g = texture(Sampler0, refrUv).g;
    float b = texture(Sampler0, clamp(refrUv - disp, vec2(0.002), vec2(0.998))).b;
    return vec3(r, g, b);
}

// Wrap signed angular distance into [-PI, +PI]
float angleDelta(float a, float b) {
    return mod(a - b + PI, TWO_PI) - PI;
}

// Smooth analytical 2-mode domain-warped fluid heightfield (zero grainy noise; seamlessly periodic in phase!)
// Produces the exact broad silky chrome-silver liquid reflections from video2.mp4.
float pharosFluidHeight(vec2 pos, float phase) {
    vec2 u = vec2(pos.x * 0.026, pos.y * 0.042);
    float cp = cos(phase);
    float sp = sin(phase);
    vec2 w = vec2(
        u.x + 0.48 * sin(u.y * 1.15 + u.x * 0.55 + phase) + 0.22 * cp,
        u.y + 0.48 * cos(u.x * 0.95 - u.y * 0.65 - phase) + 0.22 * sp
    );
    float h1 = sin(w.x * 1.20 + w.y * 0.80 + phase);
    float h2 = 0.55 * sin(w.x * 0.78 - w.y * 1.45 - phase);
    return h1 + h2;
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
    //   paramB < 0.5 : Standard dark dual-layer elevation shadow (DarkGlass / Classic)
    //   paramB >= 0.5: Luminous cool-pearl ambient outer bloom halo (video2.mp4 LiquidGlass!)
    //                  paramC = fillRatio (concentrates bloom along filled half + softly around card)
    // =========================================================================
    if (mode == 0) {
        float spread = max(paramA * 32.0, 1.0);
        float dBody = sdCssRoundedBox(vLocalPos, vHalfSize, radius, radius, radius, radius);

        if (paramB >= 0.5) {
            float dOut = max(dBody, 0.0);
            float sigma = max(spread * 0.46, 3.0);
            float haloGlow = exp(-(dOut * dOut) / (2.0 * sigma * sigma)) * 0.62
                           + exp(-dOut / max(spread * 0.54, 3.0)) * 0.38;
            float outsideMask = smoothstep(-2.0, 2.0, dBody);

            float width = max(vHalfSize.x * 2.0, 1.0);
            float normX = clamp((vLocalPos.x + vHalfSize.x) / width, 0.0, 1.0);
            float fillRatio = paramC;
            float fillWeight = (fillRatio >= 0.985)
                ? 1.0
                : (0.30 + 0.70 * (1.0 - smoothstep(fillRatio - 0.08, fillRatio + 0.16, normX)));

            float dither = bayerDither4x4(gl_FragCoord.xy) * (1.0 / 255.0);
            float outAlpha = clamp(baseColor.a * haloGlow * outsideMask * fillWeight + dither * step(0.003, haloGlow), 0.0, 1.0);
            if (outAlpha <= 0.002) discard;

            fragColor = vec4(baseColor.rgb, outAlpha);
            return;
        }

        vec2 shiftedPos = vLocalPos - vec2(0.0, min(spread * 0.20, 4.0));
        float dShifted = sdCssRoundedBox(shiftedPos, vHalfSize, radius, radius, radius, radius);

        float shadowFactor = evalGlassElevationShadow(dShifted, dBody, spread);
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
        float height = max(vHalfSize.y * 2.0, 1.0);
        float edgeDist = clamp(-d, 0.0, 26.0);
        float normY = vLocalPos.y / max(vHalfSize.y, 1.0);
        float phase = paramC * TWO_PI;

        // Smooth curved bezel refraction + micro chromatic dispersion
        float bezelZone = exp(-edgeDist * 0.36);
        vec3 backdrop = sampleBackdropRefracted(
            vScreen,
            n,
            bezelZone * 0.0062,
            bezelZone * 0.0011
        );
        backdrop = boostFrostVibrance(backdrop, 1.06);

        float fillRatio = paramA;
        float topSheen = exp(-max(vLocalPos.y + vHalfSize.y, 0.0) / 11.0) * 0.055;
        float grain = frostMicroGrain(gl_FragCoord.xy) * 0.009;

        bool isWaveProgress = (fillRatio > 0.015 && fillRatio < 0.985);
        bool isFullMeniscusPill = (fillRatio >= 0.985 && paramB >= 0.45);

        vec3 glassRgb;
        float glassAlpha;

        if (isWaveProgress || isFullMeniscusPill) {
            // Analytical fluid surface normal via central finite difference
            float eps = 1.5;
            float dhdx = (pharosFluidHeight(vLocalPos + vec2(eps, 0.0), phase)
                        - pharosFluidHeight(vLocalPos - vec2(eps, 0.0), phase)) / (2.0 * eps);
            float dhdy = (pharosFluidHeight(vLocalPos + vec2(0.0, eps), phase)
                        - pharosFluidHeight(vLocalPos - vec2(0.0, eps), phase)) / (2.0 * eps);
            vec3 fluidN = normalize(vec3(-dhdx * 14.0, -dhdy * 14.0, 1.0));

            // Smooth studio-chrome specular ribbons + dark slate valleys (exact video2.mp4 liquid mercury sheen!)
            float envProj = dot(fluidN, vec3(0.72, 0.54, 0.42));
            float ribbon1 = exp(-pow((envProj - 0.56) / 0.21, 2.0));
            float ribbon2 = exp(-pow((envProj + 0.10) / 0.17, 2.0)) * 0.45;
            float valley  = smoothstep(0.12, 0.72, envProj);

            // Smooth low-frequency organic meniscus wave curve
            float slosh = 1.8 + paramB * 3.6;
            float wavePx = sin(normY * 2.55 + phase) * slosh
                         + sin(normY * 5.00 - phase * 2.0) * (slosh * 0.30);

            float fillCenterX = isFullMeniscusPill
                ? (vHalfSize.x - 3.2 - (normY * normY) * 2.0)
                : (-vHalfSize.x + width * fillRatio);
            float waveX = fillCenterX + wavePx * (isFullMeniscusPill ? 0.28 : 1.0);
            float dxWave = vLocalPos.x - waveX;

            // Crisp liquid cutoff at wave boundary
            float liquidMask = 1.0 - smoothstep(-0.85, 1.25, dxWave);

            // Subtle refraction warp of backdrop inside the flowing liquid
            vec3 liquidBackdrop = sampleBackdropRefracted(
                vScreen,
                n * bezelZone + fluidN.xy * 0.45,
                0.0050,
                0.0009
            );
            liquidBackdrop = boostFrostVibrance(liquidBackdrop, 1.06);

            // FILLED LEFT HALF:
            // Pixel-measured match to both dark sky (Saturation ~60/255) & bright sky (Speed/53 Blocks ~0.78x sky)
            vec3 smokyBase = mix(
                liquidBackdrop * 0.56 + vec3(0.068, 0.084, 0.112),
                vec3(0.185, 0.220, 0.280),
                0.24
            );

            // Keep left ~40% calm & legible behind icon/text; smoothly build liquid-chrome swirls toward meniscus!
            float fillU = clamp((vLocalPos.x + vHalfSize.x) / max(waveX + vHalfSize.x, 1.0), 0.0, 1.0);
            float swirlEnv = smoothstep(0.16, 0.88, fillU);

            vec3 filledCol = smokyBase * (1.0 - swirlEnv * 0.26 * (1.0 - valley));
            filledCol += vec3(0.82, 0.88, 0.96) * ((ribbon1 * 0.26 + ribbon2 * 0.13) * swirlEnv);

            // Smooth bright silver approach ramp leading into the incandescent meniscus lip
            float distLeft = max(-dxWave, 0.0);
            float distRight = max(dxWave, 0.0);
            float rampW = clamp(width * 0.09, 9.0, 16.0);
            float approach = exp(-distLeft / rampW);
            filledCol = mix(filledCol, vec3(0.84, 0.90, 0.98), approach * 0.34);
            filledCol += vec3(topSheen * 0.65);

            // UNFILLED RIGHT HALF:
            // Pixel-measured match to video2.mp4: ultra-clear softly blurred translucent glass (ZERO dark box!)
            vec3 unfilledCol = backdrop * 0.98 + vec3(0.024, 0.032, 0.046) + vec3(topSheen * 0.35);

            glassRgb = mix(unfilledCol, filledCol, liquidMask);

            // RAZOR-THIN INCANDESCENT PURE-WHITE MENISCUS SPECULAR LIP (1.4-2.2px glowing white curve!)
            float crestCore  = exp(-pow((dxWave + 0.75) / 1.35, 2.0)) * smoothstep(1.6, -0.25, dxWave);
            float crestLip   = exp(-distLeft / 5.5) * smoothstep(1.0, -0.7, dxWave) * 0.34;
            float rightSpill = exp(-distRight / 3.6) * 0.26;
            float shimmer    = 0.88 + 0.12 * sin(normY * 3.6 - phase + ribbon1 * 2.0);
            glassRgb += vec3(0.96, 0.985, 1.0) * (crestCore * 1.18 + crestLip + rightSpill) * shimmer;

            // Subtle inner glass thickness along outer left/top/bottom of filled liquid (borderless!)
            float innerDepth = exp(-edgeDist * 0.28) * 0.15 * liquidMask * (1.0 - clamp(crestCore, 0.0, 1.0));
            glassRgb *= (1.0 - innerDepth);

            glassAlpha = mix(0.70, 0.95, liquidMask) * baseColor.a;
        } else if (fillRatio >= 0.985) {
            // SOFT FROSTED FULL CARD (Music Card, Watermark, Scoreboard, Armor Dock):
            // 100% silky-clean borderless frosted glass + signature graceful sweeping curved C-arc reflection!
            vec2 uvCard = vLocalPos / max(vHalfSize, vec2(1.0));
            float arcR = length(vec2((uvCard.x - 0.12) * 0.95, (uvCard.y + 0.06) * 1.15));
            float cArc = exp(-pow((arcR - (0.72 + 0.04 * sin(phase))) / 0.19, 2.0))
                       * smoothstep(-0.65, 0.30, uvCard.x + 0.25);

            float luma = dot(backdrop, vec3(0.299, 0.587, 0.114));
            vec3 coolFrost = backdrop * 0.72 + vec3(luma * 0.22) + vec3(0.045, 0.062, 0.095);
            glassRgb = coolFrost + vec3(0.85, 0.90, 0.98) * (cArc * 0.13 + topSheen * 0.85);
            glassAlpha = baseColor.a * 0.88;
        } else {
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
        float spec = 0.26 + pow(max(dot(n, vec2(-0.55, -0.83)), 0.0), 2.0) * 0.65;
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

        float dArc = abs(d - 0.35);
        float coreLine = 1.0 - smoothstep(strokeW * 0.35, strokeW * 0.95, dArc);
        float softGlow = exp(-dArc / max(strokeW * 2.4, 2.2)) * 0.42;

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
        float thickRatio = float(rawC & 127) / 127.0;
        float strokeW = mix(1.4, rOuter * 0.36, thickRatio);
        float rMid = rOuter - strokeW * 0.5;

        float dist = length(vLocalPos);
        float dRing = abs(dist - rMid);

        float trackMask = 1.0 - smoothstep(strokeW * 0.45, strokeW * 0.55 + 0.85, dRing);

        float ang = mod(atan(vLocalPos.x, -vLocalPos.y) + TWO_PI, TWO_PI);
        float startAng = paramA * TWO_PI;
        float sweep = clamp(paramB, 0.0, 1.0) * TWO_PI;
        float relAng = mod(ang - startAng + TWO_PI, TWO_PI);

        float arcMask = 0.0;
        if (paramB >= 0.992) {
            arcMask = 1.0;
        } else if (sweep > 0.001) {
            float inside = step(relAng, sweep);
            vec2 capStart = vec2(sin(startAng), -cos(startAng)) * rMid;
            vec2 capEnd   = vec2(sin(startAng + sweep), -cos(startAng + sweep)) * rMid;
            float dCap = min(length(vLocalPos - capStart), length(vLocalPos - capEnd));
            float capMask = 1.0 - smoothstep(strokeW * 0.44, strokeW * 0.56 + 0.75, dCap);
            arcMask = max(inside * trackMask, capMask);
        }

        float activeCore = (paramB >= 0.992) ? trackMask : arcMask;
        float ringGlow = exp(-dRing / max(strokeW * 1.45, 2.0)) * 0.34 * ((paramB >= 0.992) ? 1.0 : smoothstep(-0.15, 0.15, sweep - relAng));

        float dotMask = 0.0;
        float dotGlow = 0.0;
        if (drawCenterDot) {
            float dotR = rMid * 0.38;
            dotMask = 1.0 - smoothstep(dotR - 0.65, dotR + 0.65, dist);
            dotGlow = exp(-max(dist - dotR, 0.0) / 3.0) * 0.36;
        }

        float trackAlpha = trackMask * 0.18;
        float activeAlpha = clamp(activeCore + ringGlow + dotMask + dotGlow, 0.0, 1.0);
        float totalAlpha = clamp(max(trackAlpha, activeAlpha) * baseColor.a, 0.0, 1.0);
        if (totalAlpha <= 0.002) discard;

        vec3 trackRgb = vec3(1.0) * 0.42;
        vec3 activeRgb = mix(baseColor.rgb, vec3(1.0), (activeCore * 0.22 + dotMask * 0.35));
        vec3 finalRgb = mix(trackRgb, activeRgb, clamp(activeAlpha / max(max(trackAlpha, activeAlpha), 0.001), 0.0, 1.0));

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
        float distRight = max(vHalfSize.x - vLocalPos.x, 0.0);
        float rightSheen = exp(-distRight / 4.2) * paramB * 0.16;
        glassRgb += vec3(0.90, 0.95, 1.0) * rightSheen;
        glassRgb += vec3(frostMicroGrain(gl_FragCoord.xy) * 0.008);

        float outAlpha = clamp(mask * baseColor.a, 0.0, 1.0);
        if (outAlpha <= 0.002) discard;
        fragColor = vec4(clamp(glassRgb, 0.0, 1.0), outAlpha);
        return;
    }

    discard;
}
