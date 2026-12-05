#version 330
#extension GL_ARB_separate_shader_objects : require

layout(location = 0) in vec2 texCoord0;
layout(location = 0) out vec4 fragColor;

uniform sampler2D SceneColor;
uniform sampler2D SceneDepth;
uniform sampler2D ReflectionTex;

layout(std140) uniform PlanarMirrorData {
    mat4 uInvViewProj;
    mat4 uViewProj;
    vec4 uCameraPos;      // xyz = camera world pos, w = time
    vec4 uMirrorParams;   // x = reflectivity, y = fresnelPower, z = baseReflectivity, w = maxDistance
    vec4 uRayParams;      // x = rayLength, y = marchSteps, z = thickness, w = roughness
    vec4 uTintColor;      // rgb = tint color, a = skyFallback
    vec4 uSkyHorizon;     // rgb = sky horizon color, a = zZeroToOne
    vec4 uSkyZenith;      // rgb = sky zenith color, a = normalThreshold
    vec4 uResolution;     // x = invFullW, y = invFullH, z = invTraceW, w = invTraceH
};

vec3 reconstructRelPos(vec2 uv, float rawDepth) {
    float ndcZ = (uSkyHorizon.a > 0.5) ? rawDepth : (rawDepth * 2.0 - 1.0);
    vec4 clip = vec4(uv * 2.0 - 1.0, ndcZ, 1.0);
    vec4 rel = uInvViewProj * clip;
    return rel.xyz / rel.w;
}

vec3 reconstructFullNormal(vec2 uv, float dCenter, vec3 pCenter) {
    vec2 px = uResolution.xy;
    float dL = texture(SceneDepth, uv - vec2(px.x, 0.0)).r;
    float dR = texture(SceneDepth, uv + vec2(px.x, 0.0)).r;
    float dD = texture(SceneDepth, uv - vec2(0.0, px.y)).r;
    float dU = texture(SceneDepth, uv + vec2(0.0, px.y)).r;

    vec3 dx = (abs(dR - dCenter) < abs(dCenter - dL) && dR > 1e-5)
        ? (reconstructRelPos(uv + vec2(px.x, 0.0), dR) - pCenter)
        : (pCenter - reconstructRelPos(uv - vec2(px.x, 0.0), max(dL, 1e-5)));

    vec3 dy = (abs(dU - dCenter) < abs(dCenter - dD) && dU > 1e-5)
        ? (reconstructRelPos(uv + vec2(0.0, px.y), dU) - pCenter)
        : (pCenter - reconstructRelPos(uv - vec2(0.0, px.y), max(dD, 1e-5)));

    vec3 n = cross(dx, dy);
    float len2 = dot(n, n);
    if (len2 < 1e-10) return vec3(0.0);
    n *= inversesqrt(len2);
    if (dot(n, -pCenter) < 0.0) n = -n;
    return n;
}

void main() {
    vec2 uv = texCoord0;
    float rawDepth = texture(SceneDepth, uv).r;
    if (rawDepth <= 1e-5) {
        discard;
    }

    vec3 relPos = reconstructRelPos(uv, rawDepth);
    float distToCam = length(relPos);
    if (distToCam > uMirrorParams.w || distToCam < 0.15) {
        discard;
    }

    // Full-resolution upward-surface mask guarantees pixel-exact block & slab boundaries
    vec3 normal = reconstructFullNormal(uv, rawDepth, relPos);
    float threshold = uSkyZenith.a;
    float upMask = smoothstep(threshold - 0.05, threshold + 0.03, normal.y);
    if (upMask <= 0.005) {
        discard;
    }

    // Depth-aware anisotropic wet-floor gather (slightly vertically elongated like real wet reflections in video2.mp4!)
    float roughness = uRayParams.w;
    vec2 tapStep = uResolution.zw * vec2(1.0 + roughness * 2.6, 1.2 + roughness * 4.8);
    vec4 accum = vec4(0.0);
    float weightSum = 0.0;

    const vec2 kernel[5] = vec2[5](
        vec2(0.0, 0.0),
        vec2(1.0, 0.0),
        vec2(-1.0, 0.0),
        vec2(0.0, 1.0),
        vec2(0.0, -1.0)
    );
    const float kWeights[5] = float[5](0.40, 0.13, 0.13, 0.17, 0.17);

    for (int i = 0; i < 5; i++) {
        vec2 sampleUv = clamp(uv + kernel[i] * tapStep, vec2(0.001), vec2(0.999));
        float sd = texture(SceneDepth, sampleUv).r;
        float depthDiff = abs(sd - rawDepth) / max(rawDepth, 1e-4);
        float depthWeight = exp(-depthDiff * 18.0);
        vec4 rSample = texture(ReflectionTex, sampleUv);
        float w = kWeights[i] * depthWeight * (0.25 + 0.75 * rSample.a);
        accum += rSample * w;
        weightSum += w;
    }

    vec4 refl = accum / max(weightSum, 1e-4);
    if (refl.a <= 0.004) {
        discard;
    }

    // Physically-inspired Schlick Fresnel + subtle wet sheen boost for glossy rain-slicked water look
    vec3 viewToCam = normalize(-relPos);
    float ndotv = clamp(dot(vec3(0.0, 1.0, 0.0), viewToCam), 0.0, 1.0);
    float fresnel = mix(uMirrorParams.z, 1.0, pow(1.0 - ndotv, uMirrorParams.y));

    float finalAlpha = clamp(refl.a * fresnel * uMirrorParams.x * upMask, 0.0, 0.90);
    if (finalAlpha <= 0.003) {
        discard;
    }

    vec3 worldPos = relPos + uCameraPos.xyz;
    float wt = uCameraPos.w * 1.45;
    float sheenWave = 0.94 + 0.08 * sin(worldPos.x * 2.7 + worldPos.z * 1.3 + wt);
    vec3 tintedRefl = clamp(refl.rgb * uTintColor.rgb * sheenWave, 0.0, 1.0);
    fragColor = vec4(tintedRefl, finalAlpha);
}
