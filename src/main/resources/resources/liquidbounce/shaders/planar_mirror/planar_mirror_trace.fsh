#version 330
#extension GL_ARB_separate_shader_objects : require

layout(location = 0) in vec2 texCoord0;
layout(location = 0) out vec4 fragColor;

uniform sampler2D SceneColor;
uniform sampler2D SceneDepth;

layout(std140) uniform PlanarMirrorData {
    mat4 uInvViewProj;
    mat4 uViewProj;
    vec4 uCameraPos;      // xyz = camera world pos, w = time
    vec4 uMirrorParams;   // x = reflectivity, y = fresnelPower, z = baseReflectivity, w = maxDistance
    vec4 uRayParams;      // x = rayLength, y = marchSteps, z = thickness, w = roughness
    vec4 uTintColor;      // rgb = tint color, a = skyFallback (0 or 1)
    vec4 uSkyHorizon;     // rgb = sky horizon color, a = zZeroToOne (0 or 1)
    vec4 uSkyZenith;      // rgb = sky zenith color, a = normalThreshold
    vec4 uResolution;     // x = invFullW, y = invFullH, z = invTraceW, w = invTraceH
};

float ign(vec2 p) {
    return fract(52.9829189 * fract(dot(p, vec2(0.06711056, 0.00583715))));
}

vec3 reconstructRelPos(vec2 uv, float rawDepth) {
    float ndcZ = (uSkyHorizon.a > 0.5) ? rawDepth : (rawDepth * 2.0 - 1.0);
    vec4 clip = vec4(uv * 2.0 - 1.0, ndcZ, 1.0);
    vec4 rel = uInvViewProj * clip;
    return rel.xyz / rel.w;
}

bool projectRelPos(vec3 relPos, out vec2 outUv, out float outHwDepth) {
    vec4 clip = uViewProj * vec4(relPos, 1.0);
    if (clip.w <= 1e-4) {
        return false;
    }
    vec3 ndc = clip.xyz / clip.w;
    outUv = ndc.xy * 0.5 + 0.5;
    outHwDepth = (uSkyHorizon.a > 0.5) ? ndc.z : (ndc.z * 0.5 + 0.5);
    return outUv.x >= 0.0 && outUv.x <= 1.0 && outUv.y >= 0.0 && outUv.y <= 1.0;
}

// Edge-preserving geometric normal from reversed-Z depth (eliminates slab/step edge halos)
vec3 reconstructSurfaceNormal(vec2 uv, float dCenter, vec3 pCenter) {
    vec2 px = uResolution.xy;
    float dL = texture(SceneDepth, uv - vec2(px.x, 0.0)).r;
    float dR = texture(SceneDepth, uv + vec2(px.x, 0.0)).r;
    float dD = texture(SceneDepth, uv - vec2(0.0, px.y)).r;
    float dU = texture(SceneDepth, uv + vec2(0.0, px.y)).r;

    vec3 dx;
    if (abs(dR - dCenter) < abs(dCenter - dL) && dR > 1e-5) {
        dx = reconstructRelPos(uv + vec2(px.x, 0.0), dR) - pCenter;
    } else if (dL > 1e-5) {
        dx = pCenter - reconstructRelPos(uv - vec2(px.x, 0.0), dL);
    } else {
        return vec3(0.0, 0.0, 0.0);
    }

    vec3 dy;
    if (abs(dU - dCenter) < abs(dCenter - dD) && dU > 1e-5) {
        dy = reconstructRelPos(uv + vec2(0.0, px.y), dU) - pCenter;
    } else if (dD > 1e-5) {
        dy = pCenter - reconstructRelPos(uv - vec2(0.0, px.y), dD);
    } else {
        return vec3(0.0, 0.0, 0.0);
    }

    vec3 n = cross(dx, dy);
    float len2 = dot(n, n);
    if (len2 < 1e-10) {
        return vec3(0.0, 0.0, 0.0);
    }
    n *= inversesqrt(len2);
    // Orient normal to face camera
    if (dot(n, -pCenter) < 0.0) {
        n = -n;
    }
    return n;
}

float edgeFade(vec2 uv) {
    vec2 border = min(uv, 1.0 - uv);
    float fx = smoothstep(0.0, 0.06, border.x);
    float fy = smoothstep(0.0, 0.08, border.y);
    return fx * fy;
}

void main() {
    vec2 uv = texCoord0;
    float rawDepth = texture(SceneDepth, uv).r;
    if (rawDepth <= 1e-5) {
        fragColor = vec4(0.0);
        return;
    }

    vec3 relPos = reconstructRelPos(uv, rawDepth);
    float distToCam = length(relPos);
    float maxDist = uMirrorParams.w;
    if (distToCam > maxDist || distToCam < 0.15) {
        fragColor = vec4(0.0);
        return;
    }

    vec3 normal = reconstructSurfaceNormal(uv, rawDepth, relPos);
    float threshold = uSkyZenith.a;
    float upMask = smoothstep(threshold - 0.06, threshold + 0.04, normal.y);
    if (upMask <= 0.005) {
        fragColor = vec4(0.0);
        return;
    }

    // Animated world-space wet-floor water micro-ripples matching video2.mp4 (kf_028 / kf_072)
    vec3 worldPos = relPos + uCameraPos.xyz;
    float wt = uCameraPos.w * 1.45;
    float ripX = sin(worldPos.x * 2.7 + worldPos.z * 1.3 + wt) * 0.60
               + sin(worldPos.x * 5.8 - worldPos.z * 3.9 - wt * 1.35) * 0.40;
    float ripZ = cos(worldPos.z * 2.9 - worldPos.x * 1.6 + wt * 0.92) * 0.60
               + cos(worldPos.z * 6.1 + worldPos.x * 3.4 - wt * 1.20) * 0.40;
    float rippleAmp = (0.008 + uRayParams.w * 0.036) * (1.0 - smoothstep(18.0, maxDist * 0.85, distToCam));
    vec3 baseUp = normalize(mix(normal, vec3(0.0, 1.0, 0.0), 0.92));
    vec3 mirrorN = normalize(baseUp + vec3(ripX * rippleAmp, 0.0, ripZ * rippleAmp));
    vec3 viewDir = relPos / distToCam; // from camera to surface
    vec3 reflDir = reflect(viewDir, mirrorN);

    if (reflDir.y <= 0.005) {
        fragColor = vec4(0.0);
        return;
    }

    // Raymarch in camera-relative 3D space with adaptive stride + 5-step binary refinement
    int maxSteps = clamp(int(uRayParams.y + 0.5), 16, 80);
    float maxRayLen = uRayParams.x;
    float baseThickness = uRayParams.z;
    float jitter = ign(gl_FragCoord.xy);

    // Lift ray origin slightly above floor to prevent self-intersection
    vec3 rayOrigin = relPos + vec3(0.0, 0.025 + distToCam * 0.0018, 0.0);
    float stepSize = clamp(maxRayLen / float(maxSteps) * 0.42, 0.08, 0.65);
    float tPrev = 0.0;
    float tCurr = stepSize * (0.35 + 0.65 * jitter);

    bool hit = false;
    vec2 hitUv = vec2(0.0);
    float hitDist = 0.0;
    bool hitSky = false;

    for (int i = 0; i < 80; i++) {
        if (i >= maxSteps || tCurr > maxRayLen) {
            break;
        }

        vec3 samplePos = rayOrigin + reflDir * tCurr;
        vec2 sampleUv;
        float rayHwDepth;
        if (!projectRelPos(samplePos, sampleUv, rayHwDepth)) {
            break;
        }

        float sceneHwDepth = texture(SceneDepth, sampleUv).r;
        // Reversed-Z: larger hardware depth means closer to camera (in front of the ray)
        if (sceneHwDepth > 1e-5 && sceneHwDepth > rayHwDepth) {
            vec3 sceneRel = reconstructRelPos(sampleUv, sceneHwDepth);
            float rayDist = length(samplePos);
            float sceneDist = length(sceneRel);
            float depthDelta = rayDist - sceneDist;
            float adaptiveThickness = baseThickness + stepSize * 0.9 + rayDist * 0.012;

            if (depthDelta >= -0.05 && depthDelta <= adaptiveThickness) {
                // Binary search refinement locks sharply onto player/entity & block silhouettes
                float lo = tPrev;
                float hi = tCurr;
                vec2 refinedUv = sampleUv;
                for (int b = 0; b < 5; b++) {
                    float mid = 0.5 * (lo + hi);
                    vec3 midPos = rayOrigin + reflDir * mid;
                    vec2 midUv;
                    float midRayD;
                    if (!projectRelPos(midPos, midUv, midRayD)) {
                        break;
                    }
                    float midSceneD = texture(SceneDepth, midUv).r;
                    if (midSceneD > 1e-5 && midSceneD > midRayD) {
                        hi = mid;
                        refinedUv = midUv;
                    } else {
                        lo = mid;
                    }
                }
                hit = true;
                hitUv = refinedUv;
                hitDist = hi;
                break;
            }
        } else if (sceneHwDepth <= 1e-5) {
            hitSky = true;
        }

        tPrev = tCurr;
        stepSize *= 1.065;
        tCurr += stepSize;
    }

    vec3 reflColor = vec3(0.0);
    float confidence = 0.0;

    if (hit) {
        reflColor = texture(SceneColor, hitUv).rgb;
        float distFade = 1.0 - smoothstep(maxRayLen * 0.65, maxRayLen, hitDist);
        confidence = edgeFade(hitUv) * distFade * upMask;
    }

    // Smooth sky fallback when ray misses or fades near screen edge (prevents dark/empty mirror patches)
    if (uTintColor.a > 0.5) {
        float skyGrad = pow(clamp(reflDir.y, 0.0, 1.0), 0.55);
        vec3 skyCol = mix(uSkyHorizon.rgb, uSkyZenith.rgb, skyGrad);
        if (!hit) {
            // Try sampling upper screen sky directly if ray projects onto sky pixel
            vec2 skyProjUv;
            float skyProjD;
            if (projectRelPos(rayOrigin + reflDir * maxRayLen, skyProjUv, skyProjD)) {
                float sd = texture(SceneDepth, skyProjUv).r;
                if (sd <= 1e-5) {
                    skyCol = mix(skyCol, texture(SceneColor, skyProjUv).rgb, edgeFade(skyProjUv));
                }
            }
            reflColor = skyCol;
            confidence = 0.72 * upMask;
        } else if (confidence < 0.72 * upMask) {
            float blendFactor = clamp(confidence / max(0.72 * upMask, 1e-4), 0.0, 1.0);
            reflColor = mix(skyCol, reflColor, blendFactor);
            confidence = mix(0.68 * upMask, confidence, blendFactor);
        }
    }

    float camDistFade = 1.0 - smoothstep(maxDist * 0.72, maxDist, distToCam);
    fragColor = vec4(reflColor, clamp(confidence * camDistFade, 0.0, 1.0));
}
