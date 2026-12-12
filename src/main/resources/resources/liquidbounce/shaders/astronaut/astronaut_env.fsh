#version 330
#extension GL_ARB_separate_shader_objects : require

// Pixel-faithful reproduction of video5.mp4's Astronaut dark global environment:
//   - Dark obsidian-slate block albedo desaturation & contrast compression ("包括方块")
//   - Silky wet-block micro-texture smoothing + horizontal normal glaze & dark planar reflections
//   - 12-tap depth-reconstructed Screen-Space Ambient Occlusion (SSAO) in block corners/crevices
//   - Overcast slate sky (#35383F zenith -> #4A4D54 horizon mist) & exponential distance fog
//   - Subtle slanted rain streaks in world depth
//   - Depth-gated nearby entity preservation so players/armor/glint remain vibrant

layout(location = 0) in vec2 texCoord;
layout(location = 0) out vec4 fragColor;

uniform sampler2D SceneSampler;
uniform sampler2D BlurSampler;
uniform sampler2D DepthSampler;

layout(std140) uniform AstronautEnvData {
    vec4 uInverse0;    // col 0 of inverse(Proj * ViewRot)
    vec4 uInverse1;    // col 1
    vec4 uInverse2;    // col 2
    vec4 uInverse3;    // col 3
    vec4 uVp0;         // col 0 of (Proj * ViewRot)
    vec4 uVp1;         // col 1
    vec4 uVp2;         // col 2
    vec4 uVp3;         // col 3
    vec4 uCamWorld;    // xyz = mod(camPos, 1024.0), w = timeSec
    vec4 uDepthConv;   // x = clipZScale, y = clipZBias, z = reversedZ (>0.5), w = proj[2][2]
    vec4 uProjPixel;   // x = proj[3][2], y = 1/fullW, z = 1/fullH, w = entityCount (0..4)
    vec4 uEnvParams;   // x = blockDarkness, y = blockDesat, z = wetStrength, w = aoStrength
    vec4 uFogParams;   // x = fogStart, y = fogEnd, z = rainStrength, w = blockSmooth
    vec4 uSkyZenith;   // rgb = zenith sky color (#35383F), a = skyOverride (0..1)
    vec4 uHorizonFog;  // rgb = horizon mist color (#4A4D54), a = wetRipples (0..1)
    vec4 uEntityRect0; // minU, minV, maxU, maxV
    vec4 uEntityRect1;
    vec4 uEntityRect2;
    vec4 uEntityRect3;
    vec4 uEntityDepth; // x..w = center eyeDepth of entities 0..3
};

bool isSkyRaw(float d) {
    return (uDepthConv.z > 0.5) ? (d <= 0.000001) : (d >= 0.999999);
}

float linearDepthAt(vec2 uv) {
    float d = textureLod(DepthSampler, uv, 0.0).r;
    if (isSkyRaw(d)) return 10000.0;
    float clipZ = d * uDepthConv.x + uDepthConv.y;
    float denom = abs(clipZ + uDepthConv.w);
    if (denom < 0.00001) return 10000.0;
    return abs(uProjPixel.x) / denom;
}

vec3 worldRelAt(vec2 uv, float rawDepth, mat4 invVp) {
    float zNdc = rawDepth * uDepthConv.x + uDepthConv.y;
    vec4 p = invVp * vec4(uv * 2.0 - 1.0, zNdc, 1.0);
    return p.xyz / max(abs(p.w), 0.00001) * sign(p.w + 0.000001);
}

float hash12(vec2 p) {
    vec3 p3 = fract(vec3(p.xyx) * 0.1031);
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.x + p3.y) * p3.z);
}

float vnoise(vec2 p) {
    vec2 i = floor(p);
    vec2 f = fract(p);
    f = f * f * (3.0 - 2.0 * f);
    float a = hash12(i);
    float b = hash12(i + vec2(1.0, 0.0));
    float c = hash12(i + vec2(0.0, 1.0));
    float d = hash12(i + vec2(1.0, 1.0));
    return mix(mix(a, b, f.x), mix(c, d, f.x), f.y);
}

vec2 wetRipple(vec2 wxz, float t) {
    vec2 sc = wxz * 1.65;
    vec2 cell = floor(sc);
    float seed = hash12(cell);
    vec2 center = 0.26 + 0.48 * vec2(seed, hash12(cell.yx + 19.7));
    vec2 delta = fract(sc) - center;
    float dist = length(delta);
    float phase = fract(t * 0.95 + seed);
    float front = dist - 0.46 * phase;
    float wave = cos(front * 68.0) * exp(-abs(front) * 28.0)
        * sin(phase * 3.14159265) * (1.0 - smoothstep(0.24, 0.46, dist));
    return (delta / max(dist, 0.002)) * wave * 0.022;
}

float entityMaskAt(vec2 uv, float linDist) {
    int count = int(uProjPixel.w + 0.5);
    if (count <= 0) return 0.0;
    float m = 0.0;
    vec4 rects[4] = vec4[4](uEntityRect0, uEntityRect1, uEntityRect2, uEntityRect3);
    float depths[4] = float[4](uEntityDepth.x, uEntityDepth.y, uEntityDepth.z, uEntityDepth.w);
    for (int i = 0; i < 4; i++) {
        if (i >= count) break;
        vec4 r = rects[i];
        if (uv.x >= r.x && uv.x <= r.z && uv.y >= r.y && uv.y <= r.w) {
            float dDiff = abs(linDist - depths[i]);
            float depthMatch = 1.0 - smoothstep(0.85, 1.85, dDiff);
            m = max(m, depthMatch);
        }
    }
    return m;
}

vec3 evalOvercastSky(vec3 dir) {
    float up = clamp(dir.y, -0.15, 1.0);
    float horizonBand = 1.0 - smoothstep(-0.04, 0.36, up);
    vec3 baseSky = mix(uSkyZenith.rgb * 1.04, uSkyZenith.rgb, smoothstep(0.08, 0.85, max(up, 0.0)));
    return mix(baseSky, uHorizonFog.rgb, horizonBand * 0.96);
}

float rainStreaksOverlay(vec2 uv, float rayDist, float timeSec) {
    // Subtle slanted dark-silver rain streaks matching video5.mp4 (frame_0060, frame_1135, frame_1980)
    float total = 0.0;
    for (int layer = 0; layer < 2; layer++) {
        float fl = float(layer);
        float layerDepth = 5.5 + fl * 9.0;
        if (rayDist < layerDepth) continue;
        vec2 ruv = uv;
        ruv.x += ruv.y * 0.14 + fl * 0.37;
        vec2 grid = vec2(ruv.x * (54.0 + fl * 34.0), ruv.y * (4.2 + fl * 1.8) + timeSec * (4.6 + fl * 1.4));
        vec2 cell = floor(grid);
        vec2 f = fract(grid);
        float rnd = hash12(cell + fl * 71.3);
        if (rnd > 0.84) {
            float xCenter = 0.25 + 0.50 * hash12(cell + 13.7);
            float dx = abs(f.x - xCenter);
            float streakX = 1.0 - smoothstep(0.015, 0.075, dx);
            float streakY = sin(f.y * 3.14159265) * smoothstep(0.05, 0.35, f.y);
            total += streakX * streakY * (0.11 - fl * 0.035);
        }
    }
    return total;
}

void main() {
    mat4 invVp = mat4(uInverse0, uInverse1, uInverse2, uInverse3);
    mat4 vp = mat4(uVp0, uVp1, uVp2, uVp3);
    vec2 pixel = uProjPixel.yz;
    float timeSec = uCamWorld.w;

    vec3 sharp = textureLod(SceneSampler, texCoord, 0.0).rgb;
    vec3 softBlur = textureLod(BlurSampler, texCoord, 0.0).rgb;
    float rawDepth = textureLod(DepthSampler, texCoord, 0.0).r;

    // 1) Sky pixels: replace with exact measured video5.mp4 overcast dark slate sky (#35383F -> #4A4D54)
    if (isSkyRaw(rawDepth)) {
        float midZ = (uDepthConv.z > 0.5) ? (uDepthConv.y + uDepthConv.x * 0.5) : 0.0;
        vec4 farP = invVp * vec4(texCoord * 2.0 - 1.0, midZ, 1.0);
        vec3 rayDir = normalize(farP.xyz / max(abs(farP.w), 0.0001));
        vec3 overSky = evalOvercastSky(rayDir);
        vec3 skyOut = mix(sharp, overSky, clamp(uSkyZenith.a, 0.0, 1.0));
        if (uFogParams.z > 0.01) {
            float rain = rainStreaksOverlay(texCoord, 64.0, timeSec) * uFogParams.z;
            skyOut += vec3(0.56, 0.59, 0.65) * rain;
        }
        fragColor = vec4(clamp(skyOut, 0.0, 1.0), 1.0);
        return;
    }

    vec3 relPos = worldRelAt(texCoord, rawDepth, invVp);
    float worldDist = length(relPos);
    float linDist = linearDepthAt(texCoord);
    float entKeep = entityMaskAt(texCoord, linDist);

    // 2) Reconstruct world-space surface normal from neighbor depths (edge-aware)
    vec2 dx = vec2(pixel.x, 0.0);
    vec2 dy = vec2(0.0, pixel.y);
    float dL = textureLod(DepthSampler, texCoord - dx, 0.0).r;
    float dR = textureLod(DepthSampler, texCoord + dx, 0.0).r;
    float dD = textureLod(DepthSampler, texCoord - dy, 0.0).r;
    float dU = textureLod(DepthSampler, texCoord + dy, 0.0).r;

    vec3 pL = isSkyRaw(dL) ? relPos : worldRelAt(texCoord - dx, dL, invVp);
    vec3 pR = isSkyRaw(dR) ? relPos : worldRelAt(texCoord + dx, dR, invVp);
    vec3 pD = isSkyRaw(dD) ? relPos : worldRelAt(texCoord - dy, dD, invVp);
    vec3 pU = isSkyRaw(dU) ? relPos : worldRelAt(texCoord + dy, dU, invVp);

    vec3 tangX = (length(pR - relPos) < length(relPos - pL)) ? (pR - relPos) : (relPos - pL);
    vec3 tangY = (length(pU - relPos) < length(relPos - pD)) ? (pU - relPos) : (relPos - pD);
    vec3 worldNormal = cross(tangX, tangY);
    float nLen = length(worldNormal);
    worldNormal = nLen > 1e-6 ? (worldNormal / nLen) : vec3(0.0, 1.0, 0.0);
    if (dot(worldNormal, -relPos) < 0.0) {
        worldNormal = -worldNormal;
    }

    // 3) 10-tap Screen-Space Ambient Occlusion (SSAO) in block corners, steps & arch crevices
    float ao = 1.0;
    float aoStr = uEnvParams.w * (1.0 - entKeep);
    if (aoStr > 0.01 && linDist < 52.0) {
        float radiusPx = clamp(22.0 / max(linDist, 1.4), 1.8, 13.0);
        float jitter = hash12(gl_FragCoord.xy) * 6.2831853;
        float occ = 0.0;
        for (int i = 0; i < 10; i++) {
            float fi = float(i) + 0.5;
            float ang = jitter + fi * 2.3999632; // golden angle
            float r = sqrt(fi / 10.0) * radiusPx;
            vec2 suv = texCoord + vec2(cos(ang), sin(ang)) * pixel * r;
            float sd = linearDepthAt(suv);
            float diff = linDist - sd;
            if (diff > 0.035 && diff < 2.35) {
                occ += (1.0 - diff / 2.35) * smoothstep(0.02, 0.14, diff);
            }
        }
        ao = clamp(1.0 - (occ / 10.0) * 1.65 * aoStr, 0.16, 1.0);
    }

    // 4) Dark Obsidian-Slate Block Albedo Transform ("暗黑全局环境，包括方块")
    //    Smooths noisy pixel micro-contrast, desaturates ~90%, and maps luminance to measured RGB(20,21,25)
    float smoothAmt = clamp(uFogParams.w, 0.0, 0.75) * (1.0 - smoothstep(0.08, 0.45, abs(linDist - linearDepthAt(texCoord + dx * 2.0))));
    vec3 blockSrc = mix(sharp, softBlur, smoothAmt);
    float luma = dot(blockSrc, vec3(0.299, 0.587, 0.114));
    vec3 desat = mix(blockSrc, vec3(luma), clamp(uEnvParams.y, 0.0, 1.0));

    float darkStrength = clamp(uEnvParams.x, 0.0, 1.0);
    float darkScale = mix(1.0, 0.215, darkStrength);
    vec3 obsidianTint = vec3(0.86, 0.90, 1.05);
    // Preserve bright emissive light sources (sea lanterns, fire, glowstone) subtly while darkening blocks
    float emissiveKeep = smoothstep(0.78, 0.99, max(sharp.r, max(sharp.g, sharp.b))) * 0.42;
    vec3 darkBlock = mix(pow(max(desat, vec3(0.0)), vec3(1.18)) * darkScale * obsidianTint, blockSrc * 0.65, emissiveKeep);
    darkBlock *= ao;

    // 5) Wet Blocks Glaze & Dark Planar Floor Reflection (`Wet Blocks` in video5.mp4)
    float upness = smoothstep(0.62, 0.90, worldNormal.y) * (1.0 - entKeep);
    float wetAmt = clamp(uEnvParams.z, 0.0, 1.5) * upness;
    if (wetAmt > 0.01 && worldDist < 42.0) {
        vec2 wxz = relPos.xz + uCamWorld.xz;
        float puddleNoise = vnoise(wxz * 0.28) * 0.65 + vnoise(wxz * 0.74 + 11.3) * 0.35;
        float wetPool = smoothstep(0.26, 0.68, puddleNoise);

        vec2 rip = (uHorizonFog.a > 0.01) ? wetRipple(wxz, timeSec) * uHorizonFog.a * (1.0 - smoothstep(10.0, 34.0, worldDist)) : vec2(0.0);
        vec3 viewDir = relPos / max(worldDist, 0.001);
        vec3 wetN = normalize(vec3(rip.x, 1.0, rip.y));
        float cosV = clamp(dot(-viewDir, wetN), 0.0, 1.0);
        float fresnel = 0.06 + 0.58 * pow(1.0 - cosV, 3.4);

        // Project reflected ray onto upper scene/arches/entities for dark wet mirror reflection
        vec3 reflDir = normalize(vec3(viewDir.x + rip.x * 1.6, max(-viewDir.y, 0.04), viewDir.z + rip.y * 1.6));
        vec3 reflTarget = relPos + reflDir * clamp(worldDist * 0.85 + 6.0, 4.0, 28.0);
        vec4 rClip = vp * vec4(reflTarget, 1.0);
        vec3 wetRefl = evalOvercastSky(reflDir) * 0.42;
        if (rClip.w > 1.5) {
            vec2 ruv = (rClip.xy / rClip.w) * 0.5 + 0.5 + rip * 0.45;
            if (ruv.x > 0.02 && ruv.x < 0.98 && ruv.y > texCoord.y + 0.03 && ruv.y < 0.98) {
                vec2 b = min(ruv, vec2(1.0) - ruv);
                float edgeW = smoothstep(0.02, 0.12, b.x) * smoothstep(0.02, 0.12, b.y);
                vec3 samp = textureLod(BlurSampler, ruv, 0.0).rgb;
                float sampLuma = dot(samp, vec3(0.299, 0.587, 0.114));
                vec3 darkSamp = mix(vec3(sampLuma) * 0.34 * obsidianTint, samp * 0.58, smoothstep(0.45, 0.90, sampLuma));
                wetRefl = mix(wetRefl, darkSamp, edgeW * 0.85);
            }
        }

        // Smooth overcast sky sheen strip along wet walkway (measured RGB 25,25,29 in frame_0556)
        vec3 sheen = uHorizonFog.rgb * (0.28 + 0.24 * wetPool) * fresnel;
        darkBlock = mix(darkBlock, wetRefl * (0.45 + 0.40 * wetPool) + sheen, clamp(fresnel * wetAmt * (0.55 + 0.45 * wetPool), 0.0, 0.72));
    }

    // Blend between untouched vibrant entity pixels and dark obsidian-slate block pixels
    vec3 worldColor = mix(darkBlock, sharp, entKeep);

    // 6) Exponential-Squared Overcast Mist Fog (#4A4D54) matching frame_0376 / frame_0556 / frame_1940
    float fStart = max(uFogParams.x, 0.0);
    float fSpan = max(uFogParams.y - fStart, 4.0);
    float dNorm = max(worldDist - fStart, 0.0) / fSpan;
    float fogFactor = clamp(1.0 - exp(-pow(dNorm * 1.48, 1.42)), 0.0, 0.96);
    // Slight ground mist thickening near horizon plane
    float horizonFogWeight = fogFactor * (1.0 - entKeep * 0.55);
    vec3 fogged = mix(worldColor, uHorizonFog.rgb, horizonFogWeight);

    // 7) Subtle slanted rain streaks in front of distant terrain
    if (uFogParams.z > 0.01) {
        float rain = rainStreaksOverlay(texCoord, worldDist, timeSec) * uFogParams.z;
        fogged += vec3(0.54, 0.57, 0.63) * rain;
    }

    fragColor = vec4(clamp(fogged, 0.0, 1.0), 1.0);
}
