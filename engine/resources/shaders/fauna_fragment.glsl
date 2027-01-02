#version 330 core

in vec3 vWorldPos;
in vec3 vNormal;
in vec3 vColor;
in float vEmissive;
in float vSkyVis;
in float vAlpha;
in float vFogDist;

uniform vec3 uSunDir;
uniform vec3 uDirectLightColor;
uniform vec3 uSkyAmbientColor;
uniform vec3 uGroundAmbientColor;
uniform float uLightningFlash;
uniform vec3 uFogColor;
uniform float uFogStart;
uniform float uFogEnd;
uniform float uWeatherFogScale;
uniform int uAtmosphericFogEnabled;
uniform int uFogOff;
uniform float uExposure;
uniform int uIsShadowPass;
uniform vec3 uCameraPos;

// M6 Directional Terrain Shadow Map uniforms (F-15)
uniform sampler2DShadow uShadowMap;
uniform mat4 uLightSpaceMatrix;
uniform int uShadowsEnabled;
uniform float uShadowFade;
uniform float uShadowStrength;
uniform float uShadowTexelSize;
uniform float uShadowBiasMin;
uniform float uShadowBiasSlope;
uniform float uShadowNormalOffset;

out vec4 fragColor;

float computeShadowVisibility(vec3 worldPos, vec3 norm, float rawNdotL) {
    if (uShadowsEnabled == 0 || uShadowFade <= 0.001 || uShadowStrength <= 0.001) {
        return 1.0;
    }
    vec3 offsetPos = worldPos + norm * (uShadowNormalOffset * (1.0 - 0.50 * rawNdotL));
    vec4 lightClip = uLightSpaceMatrix * vec4(offsetPos, 1.0);
    vec3 projCoords = (lightClip.xyz / lightClip.w) * 0.5 + 0.5;
    if (projCoords.z > 1.0 || projCoords.z < 0.0
        || projCoords.x <= 0.0 || projCoords.x >= 1.0
        || projCoords.y <= 0.0 || projCoords.y >= 1.0) {
        return 1.0;
    }
    float edgeDist = max(abs(projCoords.x - 0.5), abs(projCoords.y - 0.5));
    float edgeFade = 1.0 - smoothstep(0.41, 0.495, edgeDist);
    if (edgeFade <= 0.001) {
        return 1.0;
    }
    float baseBias = max(uShadowBiasSlope * (1.0 - rawNdotL), uShadowBiasMin);
    float compareDepth = projCoords.z - baseBias;
    float lit = 0.0;
    for (int y = -1; y <= 1; y++) {
        for (int x = -1; x <= 1; x++) {
            vec2 offset = vec2(float(x), float(y)) * uShadowTexelSize;
            lit += texture(uShadowMap, vec3(projCoords.xy + offset, compareDepth));
        }
    }
    lit /= 9.0;
    return mix(1.0, lit, uShadowFade * uShadowStrength * edgeFade);
}

float computeFogFactor() {
    if (uFogOff == 1) {
        return 0.0;
    } else if (uAtmosphericFogEnabled == 1) {
        float wFogScale = max(uWeatherFogScale, 1.0);
        float effStart = (uFogStart * 0.85) / wFogScale;
        float effEnd = uFogEnd / (1.0 + (wFogScale - 1.0) * 0.55);
        float t = clamp((vFogDist - effStart) / max(effEnd - effStart, 1.0), 0.0, 1.0);
        float expCurve = (1.0 - exp(-2.8 * t * t)) / (1.0 - exp(-2.8));
        return clamp(mix(expCurve, smoothstep(0.0, 1.0, t), 0.25), 0.0, 1.0);
    } else {
        return smoothstep(uFogStart, max(uFogEnd, uFogStart + 0.001), vFogDist);
    }
}

void main() {
    float fogFactor = computeFogFactor();

    if (uIsShadowPass == 1) {
        float r2 = dot(vNormal.xy, vNormal.xy);
        if (r2 > 1.0) {
            discard;
        }
        float soft = 1.0 - r2;
        soft = soft * soft;
        vec3 shadowCol = vec3(0.015, 0.02, 0.03);
        float shadowAlpha = vAlpha * soft * (1.0 - fogFactor);
        if (shadowAlpha < 0.004) {
            discard;
        }
        fragColor = vec4(shadowCol, shadowAlpha);
        return;
    }

    vec3 N = (length(vNormal) > 1e-4) ? normalize(vNormal) : vec3(0.0, 1.0, 0.0);
    float sunLen = length(uSunDir);
    vec3 L = (sunLen > 1e-4) ? (uSunDir / sunLen) : vec3(0.0, 1.0, 0.0);
    float skyVis = clamp(vSkyVis, 0.0, 1.0);

    // Hemisphere ambient lighting scaled by sky visibility
    float upFactor = 0.5 + 0.5 * N.y;
    vec3 ambient = mix(uGroundAmbientColor, uSkyAmbientColor, upFactor) * mix(0.32, 1.0, skyVis);

    // Wrapped Lambert direct sun lighting attenuated by directional terrain shadow map
    float rawDot = dot(N, L);
    float NdotL = max(0.0, rawDot);
    float wrapL = max(0.0, (rawDot + 0.35) / 1.35);
    float shadowVis = computeShadowVisibility(vWorldPos, N, NdotL);
    float directScale = mix(0.25, 1.0, skyVis) * shadowVis;
    vec3 lit = vColor * (ambient + uDirectLightColor * mix(NdotL, wrapL, 0.35) * directScale);

    // Subtle sky rim light on grazing edges so dark silhouettes (moor_raven, storm_wolf) read crisply
    vec3 toCam = uCameraPos - vWorldPos;
    float viewLen = length(toCam);
    vec3 V = (viewLen > 1e-4) ? (toCam / viewLen) : vec3(0.0, 0.0, 1.0);
    float fresnel = pow(1.0 - clamp(abs(dot(N, V)), 0.0, 1.0), 3.0);
    float rimMask = smoothstep(-0.35, 0.55, N.y) * mix(0.25, 1.0, skyVis);
    float backWeight = 0.45 + 0.55 * (1.0 - NdotL);
    lit += (uSkyAmbientColor * 0.30 + vec3(0.03, 0.035, 0.045) * skyVis) * (fresnel * rimMask * backWeight);

    // Lightning flash fill
    float flash = max(uLightningFlash, 0.0);
    if (flash > 0.001) {
        lit += vColor * ((uSkyAmbientColor * 0.2 + vec3(0.75 * skyVis)) * flash);
    }

    // Bioluminescent emissive glow (lantern_moth eyespots, wolf/owl eyes)
    float emissive = max(vEmissive, 0.0);
    lit += vColor * (emissive * 1.45);

    // Match precipitation_fragment.glsl atmospheric fog (gently softened on glowing emissive accents)
    float emissiveFogDamp = 1.0 - clamp(emissive * 0.15, 0.0, 0.25);
    vec3 sceneLinear = mix(lit, uFogColor, fogFactor * emissiveFogDamp);

    // Match chunk_fragment.glsl & precipitation_fragment.glsl exposure + extended Reinhard (W = 1.8) + sRGB gamma
    vec3 exposed = max(sceneLinear * max(uExposure, 0.0), vec3(0.0));
    const float W = 1.8;
    vec3 toneMapped = (exposed * (vec3(1.0) + exposed / (W * W))) / (exposed + vec3(1.0));
    vec3 displayColor = pow(max(toneMapped, vec3(0.0)), vec3(1.0 / 2.2));

    fragColor = vec4(displayColor, clamp(vAlpha, 0.0, 1.0));
}
