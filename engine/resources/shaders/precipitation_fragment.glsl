#version 330 core

in vec2 vUV;
in float vAlpha;
in float vKind;
in float vFogDist;
in float vCamDist;

// Pipeline-matched linear HDR lighting, fog, exposure & tone mapping uniforms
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

out vec4 fragColor;

void main() {
    float mask;
    vec3 baseAlbedo;
    float nearFade;
    float farFade;

    if (vKind < 0.5) {
        // Rain (0): crisp tapered streak aligned along velocity axis
        // vUV.y = 1.0 is the leading falling tip; vUV.y = 0.0 is the trailing upper tail.
        float xDist = abs(vUV.x - 0.5) * 2.0;
        float widthMask = 1.0 - smoothstep(0.18, 1.0, xDist);
        float tipMask = smoothstep(0.0, 0.38, vUV.y) * (1.0 - smoothstep(0.84, 1.0, vUV.y));
        mask = widthMask * tipMask;
        baseAlbedo = vec3(0.62, 0.72, 0.86);
        nearFade = smoothstep(0.9, 2.2, vCamDist);
        farFade = 1.0 - smoothstep(16.0, 24.0, vCamDist);
    } else if (vKind < 1.5) {
        // Sleet (1): icy pale slanted shard / compact diamond pellet
        vec2 p = abs(vUV - 0.5) * 2.0;
        float d = p.x * 1.15 + p.y * 0.85;
        mask = 1.0 - smoothstep(0.45, 0.98, d);
        baseAlbedo = vec3(0.78, 0.86, 0.96);
        nearFade = smoothstep(0.85, 2.0, vCamDist);
        farFade = 1.0 - smoothstep(15.0, 22.0, vCamDist);
    } else {
        // Snow (2): soft crystalline round flake with gentle luminous center
        float d = length(vUV - 0.5) * 2.0;
        float core = pow(clamp(1.0 - d, 0.0, 1.0), 1.45);
        float rim = smoothstep(0.85, 0.15, d) * 0.35;
        mask = clamp(core + rim, 0.0, 1.0);
        baseAlbedo = vec3(0.90, 0.94, 1.00);
        nearFade = smoothstep(0.8, 1.8, vCamDist);
        farFade = 1.0 - smoothstep(18.0, 26.0, vCamDist);
    }

    float alpha = vAlpha * mask * nearFade * farFade;
    if (alpha < 0.004) {
        discard;
    }

    // Match chunk_fragment.glsl linear HDR illumination scale & lightning fill verbatim
    vec3 envLight = mix(uGroundAmbientColor, uSkyAmbientColor, 0.72) + uDirectLightColor * 0.38;
    if (uLightningFlash > 0.001) {
        envLight += vec3(0.18, 0.24, 0.36) * uLightningFlash;
    }
    vec3 linearRadiance = baseAlbedo * envLight;

    // Match chunk_fragment.glsl fog curve verbatim (normalized exp-squared when atmospheric fog is active)
    vec3 linearSceneColor;
    if (uFogOff == 1) {
        linearSceneColor = linearRadiance;
    } else if (uAtmosphericFogEnabled == 1) {
        float wFogScale = max(uWeatherFogScale, 1.0);
        float effStart = (uFogStart * 0.85) / wFogScale;
        float effEnd = uFogEnd / (1.0 + (wFogScale - 1.0) * 0.55);
        float t = clamp((vFogDist - effStart) / max(effEnd - effStart, 1.0), 0.0, 1.0);
        float expCurve = (1.0 - exp(-2.8 * t * t)) / (1.0 - exp(-2.8));
        float fogFactor = mix(expCurve, smoothstep(0.0, 1.0, t), 0.25);
        linearSceneColor = mix(linearRadiance, uFogColor, clamp(fogFactor, 0.0, 1.0));
    } else {
        float fogFactor = smoothstep(uFogStart, max(uFogEnd, uFogStart + 0.001), vFogDist);
        linearSceneColor = mix(linearRadiance, uFogColor, fogFactor);
    }

    // Match chunk_fragment.glsl exposure + extended Reinhard (W = 1.8) + sRGB gamma verbatim
    vec3 exposed = max(linearSceneColor * max(uExposure, 0.0), vec3(0.0));
    const float W = 1.8;
    vec3 toneMapped = (exposed * (vec3(1.0) + exposed / (W * W))) / (exposed + vec3(1.0));
    vec3 displayColor = pow(max(toneMapped, vec3(0.0)), vec3(1.0 / 2.2));

    fragColor = vec4(displayColor, alpha);
}
