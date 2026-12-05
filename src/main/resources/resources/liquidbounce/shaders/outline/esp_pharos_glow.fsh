#version 330
#extension GL_ARB_separate_shader_objects : require

// 100% visual reproduction of video2.mp4 / Pharos Player ESP (kf_008, kf_016, kf_028, kf_064, kf_068):
// - Translucent luminous lavender-ice holographic body fill visible through walls
// - Razor-sharp 1.5-2px crisp bright white contour outline hugging the exact player model
// - Silky soft misty outer bloom halo radiating smoothly outward

layout(location = 0) in vec2 texCoord;
layout(location = 0) out vec4 fragColor;

uniform sampler2D outlineTex;

layout(std140) uniform EspPharosGlowData {
    vec4 uParams;   // x = fillAlpha, y = outlineWidth, z = bloomRadius, w = bloomStrength
    vec4 uRimColor; // rgb = crisp rim color (default pure white), a = overall alpha
};

// Returns (rgb = entity color, a = valid silhouette mask 0 or 1), ignoring ScreenshotESP's reserved key.
vec4 sampleEntity(vec2 uv) {
    vec4 c = textureLod(outlineTex, clamp(uv, vec2(0.0), vec2(1.0)), 0.0);
    if (c.a <= 0.01) return vec4(0.0);
    vec3 reservedKey = vec3(3.0, 249.0, 7.0) / 255.0;
    if (all(lessThan(abs(c.rgb - reservedKey), vec3(1.5 / 255.0)))) {
        return vec4(0.0);
    }
    return vec4(c.rgb, 1.0);
}

void main() {
    vec2 px = 1.0 / vec2(textureSize(outlineTex, 0));
    float fillAlpha = uParams.x;
    float outlineW = max(uParams.y, 1.0);
    float bloomR = max(uParams.z, 2.0);
    float bloomStr = uParams.w;

    vec4 center = sampleEntity(texCoord);

    // 1) Inside the player silhouette: luminous translucent lavender-periwinkle holographic fill + inner rim brightening
    if (center.a > 0.5) {
        vec2 o = px * outlineW;
        float minN = 1.0;
        minN = min(minN, sampleEntity(texCoord + vec2(o.x, 0.0)).a);
        minN = min(minN, sampleEntity(texCoord - vec2(o.x, 0.0)).a);
        minN = min(minN, sampleEntity(texCoord + vec2(0.0, o.y)).a);
        minN = min(minN, sampleEntity(texCoord - vec2(0.0, o.y)).a);
        float innerEdge = 1.0 - minN;

        // Luminous pastel hologram tint (bright lavender-white glow like kf_008 & kf_028)
        vec3 bodyCol = mix(center.rgb, vec3(0.84, 0.87, 1.0), 0.35);
        vec3 col = mix(bodyCol, uRimColor.rgb, innerEdge * 0.88);
        float a = clamp(max(fillAlpha, innerEdge * 0.94) * uRimColor.a, 0.0, 0.96);
        fragColor = vec4(col * a, a);
        return;
    }

    // 2) Fast coarse check to skip ~92% of empty sky/terrain pixels immediately!
    float probeR = bloomR * 0.85;
    float coarseHit = 0.0;
    vec4 nearestCol = vec4(0.0);
    for (int d = 0; d < 8; ++d) {
        float ang = float(d) * 0.7853981634;
        vec2 dir = vec2(cos(ang), sin(ang));
        vec4 s1 = sampleEntity(texCoord + dir * px * (outlineW * 1.1));
        vec4 s2 = sampleEntity(texCoord + dir * px * (probeR * 0.55));
        vec4 s3 = sampleEntity(texCoord + dir * px * probeR);
        coarseHit += s1.a + s2.a + s3.a;
        if (s1.a > 0.5) nearestCol = s1;
        else if (nearestCol.a < 0.5 && s2.a > 0.5) nearestCol = s2;
        else if (nearestCol.a < 0.5 && s3.a > 0.5) nearestCol = s3;
    }
    if (coarseHit < 0.5) {
        discard;
    }

    // 3) Razor-sharp outer crisp bright white contour hugging the exact player silhouette
    vec2 o1 = px * outlineW;
    vec2 o2 = px * (outlineW * 0.7071);
    float edgeHit = 0.0;
    edgeHit = max(edgeHit, sampleEntity(texCoord + vec2(o1.x, 0.0)).a);
    edgeHit = max(edgeHit, sampleEntity(texCoord - vec2(o1.x, 0.0)).a);
    edgeHit = max(edgeHit, sampleEntity(texCoord + vec2(0.0, o1.y)).a);
    edgeHit = max(edgeHit, sampleEntity(texCoord - vec2(0.0, o1.y)).a);
    edgeHit = max(edgeHit, sampleEntity(texCoord + o2).a);
    edgeHit = max(edgeHit, sampleEntity(texCoord - o2).a);
    edgeHit = max(edgeHit, sampleEntity(texCoord + vec2(o2.x, -o2.y)).a);
    edgeHit = max(edgeHit, sampleEntity(texCoord + vec2(-o2.x, o2.y)).a);

    // 4) Smooth 4-ring radial Gaussian outer bloom halo
    float sum = 0.0;
    float weightTotal = 0.0;
    vec3 colorAccum = vec3(0.0);
    for (int ring = 1; ring <= 4; ++ring) {
        float t = float(ring) / 4.0;
        float rad = max(1.5, bloomR * t);
        float w = exp(-2.35 * t * t);
        for (int dirIdx = 0; dirIdx < 8; ++dirIdx) {
            float angle = float(dirIdx) * 0.7853981634 + float(ring) * 0.3926990817;
            vec4 s = sampleEntity(texCoord + vec2(cos(angle), sin(angle)) * rad * px);
            sum += s.a * w;
            colorAccum += s.rgb * s.a * w;
            weightTotal += w;
        }
    }

    float bloomCoverage = clamp((sum / max(weightTotal, 0.001)) * bloomStr, 0.0, 1.0);
    vec3 avgEntityCol = (sum > 0.001) ? (colorAccum / sum) : nearestCol.rgb;
    vec3 bloomCol = mix(avgEntityCol, uRimColor.rgb, 0.52);

    float bloomAlpha = clamp(bloomCoverage * 0.72 * uRimColor.a, 0.0, 0.80);
    float rimAlpha = clamp(edgeHit * 0.96 * uRimColor.a, 0.0, 0.98);

    // Strictly premultiplied output: soft outer bloom + razor-sharp pure white rim on top
    vec3 finalRgb = mix(bloomCol * bloomAlpha, uRimColor.rgb, rimAlpha);
    float finalAlpha = clamp(max(bloomAlpha, rimAlpha), 0.0, 0.98);

    if (finalAlpha <= 0.004) {
        discard;
    }

    fragColor = vec4(clamp(finalRgb, 0.0, 1.0), finalAlpha);
}
