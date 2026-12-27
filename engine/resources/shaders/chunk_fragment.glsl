#version 330 core

in vec3 vWorldPos;
in vec2 vUV;
in vec2 vTileBase;
in vec3 vColor;
in vec3 vNormal;
in float vFogDist;

uniform sampler2D uAtlas;
uniform vec3 uSunDir;
uniform vec3 uDirectLightColor;
uniform vec3 uSkyAmbientColor;
uniform vec3 uGroundAmbientColor;
uniform vec3 uFogColor;
uniform float uFogStart;
uniform float uFogEnd;
uniform vec3 uRawSunDir;
uniform vec3 uHorizonWarmColor;
uniform int uAtmosphericFogEnabled;
uniform int uFogFancy;
uniform int uFogOff;
uniform vec3 uCameraPos;
uniform float uTime;
uniform int uIsWater;
uniform int uIsCutout;
uniform int uIsUnderwater;
uniform float uExposure;
uniform int uDebugMode;

// Water parameters from RenderingConfig
uniform vec3 uWaterShallowColor;
uniform vec3 uWaterMidColor;
uniform vec3 uWaterDeepColor;
uniform float uWaterFresnelF0;
uniform float uWaterSpecularPower;
uniform float uWaterSpecularStrength;
uniform float uWaterAbsorptionMu;
uniform float uAoMinClamp;
uniform int uM3SurfaceVariation; // 0 = off, 1 = M3 analytical world-space tonal/strata variation

out vec4 fragColor;

void main() {
    // 1. Texture Sample with Greedy Sub-Tile Atlas Wrapping & Seam-free Mipmapping
    vec4 texColor;
    if (vTileBase.x <= 0.00001 && vTileBase.y <= 0.00001) {
        texColor = texture(uAtlas, vUV);
    } else {
        vec2 localUV = fract(vUV);
        // Clamp strictly to inner tile bounds to eliminate bleeding into adjacent atlas tiles
        const float eps = 0.5 / 512.0;
        const float tileSpan = (1.0 / 8.0) - 2.0 * eps;
        vec2 atlasUV = vTileBase + clamp(localUV, 0.0, 1.0) * tileSpan;
        texColor = textureGrad(uAtlas, atlasUV, dFdx(vUV) * (1.0 / 8.0), dFdy(vUV) * (1.0 / 8.0));
    }
    
    // Strict Alpha Cutout for Foliage / Leaves (Binary 0 or 255 alpha)
    // Opaque Solid pass (uIsCutout == 0) disables discard to enable Hardware Early-Z
    if (uIsCutout == 1 && texColor.a < 0.5) {
        discard;
    }

    vec3 norm = length(vNormal) > 0.1 ? normalize(vNormal) : vec3(0.0, 1.0, 0.0);
    vec3 lightDir = normalize(uSunDir);

    // 2. Physical Linear Lighting Calculations
    // Soft Half-Lambert wrap for gentle stylized lighting without crushing shadowed faces
    float rawNdotL = clamp(dot(norm, lightDir), 0.0, 1.0);
    float halfNdotL = dot(norm, lightDir) * 0.5 + 0.5;
    float NdotL = mix(rawNdotL, halfNdotL * halfNdotL, 0.50);
    vec3 directIllum = uDirectLightColor * NdotL;

    // Environmental Hemisphere Sky Light (Normals pointing up get sky color, down get ground bounce)
    float upFactor = clamp(norm.y * 0.5 + 0.5, 0.0, 1.0);
    vec3 ambientIllum = mix(uGroundAmbientColor, uSkyAmbientColor, upFactor);

    // Total incident lighting (un-occluded)
    vec3 totalIllum = directIllum + ambientIllum;

    // Baked Ambient Occlusion (vColor carries pure vertex AO for solid: 0.42 to 1.0 -> scaled so corners never crush to zero)
    vec3 clampedAO = (uIsWater == 1) ? vec3(1.0) : mix(vec3(uAoMinClamp), vec3(1.0), vColor);
    vec3 finalLight = totalIllum * clampedAO;

    vec3 linearAlbedo = texColor.rgb;

    // M3 analytical world-space tonal & geological strata variation (fast trig, zero atlas/vertex cost)
    // Replaces 16-tap 3D value noise (which cost ~0.70ms/frame) with cheap continuous sine harmonics.
    if (uM3SurfaceVariation == 1 && uIsWater == 0) {
        float nMacro = clamp(0.5 + 0.28 * sin(vWorldPos.x * 0.075 + vWorldPos.z * 0.048)
                                 + 0.22 * cos(vWorldPos.z * 0.105 - vWorldPos.x * 0.058 + vWorldPos.y * 0.07), 0.0, 1.0);
        float nMid = clamp(0.5 + 0.26 * sin(vWorldPos.x * 0.24 - vWorldPos.z * 0.19 + 1.4)
                               + 0.24 * cos(vWorldPos.z * 0.28 + vWorldPos.y * 0.21 - 0.8), 0.0, 1.0);
        float combined = nMacro * 0.65 + nMid * 0.35;

        // Restrained painterly value drift (~ +-9.5%)
        float valueMod = 0.905 + combined * 0.190;

        // Subtle horizontal geological strata on steep/vertical cliff faces
        float cliffMask = 1.0 - smoothstep(0.25, 0.65, abs(norm.y));
        float strataWave = sin(vWorldPos.y * 0.46 + nMacro * 3.2);
        float strataMod = 1.0 + strataWave * 0.090 * cliffMask;

        // Gentle warm/cool mineral tint drift (~ +-4.5%)
        vec3 tintDrift = mix(vec3(0.950, 0.985, 1.045), vec3(1.050, 1.005, 0.940), nMacro);

        // Subtle sunlit/lush variation on greenish meadow & canopy foliage
        float greenMask = smoothstep(0.01, 0.055, linearAlbedo.g - linearAlbedo.r * 1.15);
        vec3 grassShift = mix(vec3(0.92, 0.98, 1.08), vec3(1.12, 1.03, 0.84), nMid);
        tintDrift = mix(tintDrift, grassShift, greenMask * 0.55);

        linearAlbedo *= valueMod * strataMod * tintDrift;
    }
    vec3 linearRadiance;
    float waterAlpha = 1.0;
    float waterDepth = 0.0;
    float transmission = 1.0;
    float fresnel = 0.0;
    vec3 specularReflection = vec3(0.0);
    vec3 waterBodyColor = vec3(0.0);

    // 3. Water Optical Shading (Beer-Lambert Absorption, 3-Stop Depth Gradient, Fresnel Reflection, Specular)
    if (uIsWater == 1) {
        // vColor.r = physical water column depth in normalized 8-block units (0.0 to 2.0)
        // vColor.g = shoreline adjacency factor (1.0 at shore, 0.0 in open water)
        waterDepth = clamp(vColor.r * 8.0, 0.4, 16.0);
        float shorelineFactor = vColor.g;

        // A. Subtle Organic World-Space Surface Wave Normal (Continuous world coords: NO UV grid artifacts!)
        vec2 waveCoord1 = vWorldPos.xz * 0.16 + vec2(uTime * 0.06, uTime * 0.04);
        vec2 waveCoord2 = vWorldPos.zx * 0.22 - vec2(uTime * 0.04, uTime * 0.07);
        float waveN1 = sin(waveCoord1.x * 2.5 + waveCoord1.y * 3.0);
        float waveN2 = cos(waveCoord2.x * 3.0 - waveCoord2.y * 2.6);
        vec3 surfaceNorm = normalize(vec3(waveN1 * 0.040, 1.0, waveN2 * 0.040));

        // B. Beer-Lambert Optical Transmission / Transparency: T = exp(-mu * depth)
        // Shallow shoreline (depth ~ 0.4-1.0): transmission 0.65-0.84 -> alpha 0.38-0.52 (riverbed clearly visible)
        // Medium depth (depth ~ 2.5-4.0): transmission 0.18-0.35 -> alpha 0.68-0.78 (soft bottom visibility)
        // Deep lake/ocean (depth >= 6.0): transmission 0.01-0.08 -> alpha 0.88-0.92 (rich, saturated, dark absorption)
        transmission = exp(-uWaterAbsorptionMu * waterDepth);
        waterAlpha = mix(0.90, 0.38, transmission);

        // C. 3-Stop Chromatic Depth Gradient (Linear Space)
        // depth < 2.5: Shallow crystal cyan -> Mid natural cobalt blue
        // depth >= 2.5: Mid cobalt blue -> Deep saturated sapphire
        float depthFactor = clamp(waterDepth / 6.0, 0.0, 1.0);
        if (depthFactor < 0.45) {
            waterBodyColor = mix(uWaterShallowColor, uWaterMidColor, depthFactor / 0.45);
        } else {
            waterBodyColor = mix(uWaterMidColor, uWaterDeepColor, (depthFactor - 0.45) / 0.55);
        }

        // Shoreline soft transition (subtle turquoise clarity at land edge)
        if (shorelineFactor > 0.1) {
            waterBodyColor = mix(waterBodyColor, uWaterShallowColor * 1.10, shorelineFactor * 0.25);
        }

        // D. Schlick's Fresnel Surface Reflection (F0 = 0.02 for dielectric water)
        vec3 viewDir = normalize(uCameraPos - vWorldPos);
        float NdotV = clamp(dot(surfaceNorm, viewDir), 0.0, 1.0);
        fresnel = uWaterFresnelF0 + (1.0 - uWaterFresnelF0) * pow(1.0 - NdotV, 5.0);

        // Sky Reflection on surface (stronger at glancing angles, subtler at top-down view)
        vec3 skyReflectColor = mix(uGroundAmbientColor, uSkyAmbientColor, 0.90);
        vec3 waterSurface = mix(waterBodyColor * finalLight, skyReflectColor, fresnel * 0.48);

        // E. Subtle Sun/Moon Glisten Highlight
        vec3 halfDir = normalize(lightDir + viewDir);
        float spec = pow(max(0.0, dot(surfaceNorm, halfDir)), uWaterSpecularPower);
        specularReflection = uDirectLightColor * (spec * uWaterSpecularStrength);

        linearRadiance = waterSurface + specularReflection;
    } else {
        linearRadiance = linearAlbedo * finalLight;
    }

    // 4. Atmospheric & Underwater Perspective Fog (Linear HDR Space before Tone Mapping)
    float fogFactor = smoothstep(uFogStart, uFogEnd, vFogDist);
    vec3 linearSceneColor;

    if (uIsUnderwater == 1) {
        // Dense aquatic depth fog and light absorption (M1 fix preserved verbatim)
        vec3 aquaticTintedRadiance = linearRadiance * vec3(0.65, 0.88, 1.10);
        linearSceneColor = mix(aquaticTintedRadiance, uFogColor, fogFactor);
    } else if (uAtmosphericFogEnabled == 1 && uFogOff == 0) {
        // M2.3 Atmospheric Distance Fog: normalized exp-squared aerial perspective,
        // subtle low-altitude valley mist, and directional sun/twilight in-scattering (Fancy mode).
        vec3 rawSunDir = normalize(uRawSunDir);
        float sunElev = clamp(rawSunDir.y, -1.0, 1.0);
        float dayAmt = smoothstep(0.04, 0.38, sunElev);
        float twilightAmt = smoothstep(-0.22, 0.05, sunElev) * (1.0 - smoothstep(0.08, 0.38, sunElev));
        float nightAmt = 1.0 - smoothstep(-0.22, 0.02, sunElev);

        float startDist = uFogStart * 0.85;
        float t = clamp((vFogDist - startDist) / max(uFogEnd - startDist, 1.0), 0.0, 1.0);
        float expCurve = (1.0 - exp(-2.8 * t * t)) / (1.0 - exp(-2.8));
        float aerialFog = mix(expCurve, smoothstep(0.0, 1.0, t), 0.25);

        float combinedFog = aerialFog;
        vec3 fogTint = uFogColor;

        if (uFogFancy == 1) {
            // Subtle low-altitude valley mist (starts well past midground so nearby/mid islands stay sharp)
            float mistHeight = exp(-max(vWorldPos.y - 56.0, 0.0) * 0.085);
            float mistDist = smoothstep(52.0, 165.0, vFogDist);
            float mistStrength = 0.09 * dayAmt + 0.15 * twilightAmt + 0.08 * nightAmt;
            float valleyMist = mistHeight * mistDist * mistStrength;
            combinedFog = clamp(aerialFog + valleyMist * (1.0 - aerialFog), 0.0, 1.0);

            // Directional sun/twilight in-scattering matching sky_fragment.glsl azimuthal Mie glow
            vec3 viewDirToFrag = normalize(vWorldPos - uCameraPos);
            vec2 vXZ = normalize(viewDirToFrag.xz + vec2(1e-5, 0.0));
            vec2 sXZ = normalize(rawSunDir.xz + vec2(1e-5, 0.0));
            float hAlign = dot(vXZ, sXZ);
            float sDot = dot(viewDirToFrag, rawSunDir);
            float dayScatter = (pow(max(sDot, 0.0), 4.0) * 0.10 + pow(max(hAlign, 0.0), 3.0) * 0.08) * dayAmt;
            float sunsetScatter = (pow(max(hAlign * 0.5 + 0.5, 0.0), 2.4) * 0.28 + pow(max(sDot, 0.0), 4.0) * 0.24) * twilightAmt;
            float scatterAmt = clamp(dayScatter + sunsetScatter, 0.0, 0.52);
            fogTint = mix(uFogColor, uHorizonWarmColor, scatterAmt * smoothstep(0.04, 0.85, combinedFog));
        }

        fogFactor = combinedFog;
        if (uIsWater == 1) {
            // Time-of-day aware marine water fog (keeps sunset/night oceans seamless without electric blue glow)
            vec3 deepMarine = mix(uWaterDeepColor * (0.28 + 0.72 * max(dayAmt, 0.20)), fogTint, 0.45);
            vec3 waterFogColor = mix(fogTint, deepMarine, 0.28 * dayAmt + 0.14 * twilightAmt + 0.10 * nightAmt);
            linearSceneColor = mix(linearRadiance, waterFogColor, combinedFog * 0.85);
        } else {
            linearSceneColor = mix(linearRadiance, fogTint, combinedFog);
        }
    } else if (uIsWater == 1) {
        // M1 baseline water fog
        vec3 waterFogColor = mix(uFogColor, vec3(0.015, 0.08, 0.32), 0.32);
        linearSceneColor = mix(linearRadiance, waterFogColor, fogFactor * 0.80);
    } else {
        // M1 baseline linear fog
        linearSceneColor = mix(linearRadiance, uFogColor, fogFactor);
    }

    // 5. Exposure Adaptation
    vec3 exposedColor = linearSceneColor * uExposure;

    // 6. Filmic / Soft-Shoulder Extended Reinhard Tone Mapping (HDR -> [0, 1] range)
    const float W = 1.8; // White point
    vec3 toneMapped = (exposedColor * (vec3(1.0) + exposedColor / (W * W))) / (exposedColor + vec3(1.0));

    // 7. Gamma Correction: Convert Linear RGB -> sRGB for Display Output
    vec3 finalDisplayColor = pow(toneMapped, vec3(1.0 / 2.2));

    // ==========================================
    // DEBUG VISUALIZATION SUITE (F1 - F9, F10 - F12)
    // ==========================================
    if (uDebugMode == 1) {
        // F2: Albedo Only
        fragColor = vec4(pow(linearAlbedo, vec3(1.0 / 2.2)), 1.0);
        return;
    } else if (uDebugMode == 2) {
        // F3: World Normals
        fragColor = vec4(norm * 0.5 + 0.5, 1.0);
        return;
    } else if (uDebugMode == 3) {
        // F4: Direct Sunlight Only
        fragColor = vec4(pow(directIllum, vec3(1.0 / 2.2)), 1.0);
        return;
    } else if (uDebugMode == 4) {
        // F5: Ambient Hemisphere Sky Light Only
        fragColor = vec4(pow(ambientIllum, vec3(1.0 / 2.2)), 1.0);
        return;
    } else if (uDebugMode == 5) {
        // F6: Baked Ambient Occlusion Only
        fragColor = vec4(clampedAO, 1.0);
        return;
    } else if (uDebugMode == 6) {
        // F7: Total Incident Lighting (Pre-Albedo)
        fragColor = vec4(pow(finalLight, vec3(1.0 / 2.2)), 1.0);
        return;
    } else if (uDebugMode == 7) {
        // F8: Linear HDR Pre-Tonemap
        fragColor = vec4(clamp(exposedColor, 0.0, 1.0), 1.0);
        return;
    } else if (uDebugMode == 8) {
        // F9: Fog Factor Grayscale
        fragColor = vec4(vec3(fogFactor), 1.0);
        return;
    } else if (uDebugMode == 11) {
        // F10: Water Albedo / Base Depth Color
        if (uIsWater == 1) fragColor = vec4(pow(waterBodyColor, vec3(1.0 / 2.2)), 1.0);
        else fragColor = vec4(0.1, 0.1, 0.1, 1.0);
        return;
    } else if (uDebugMode == 12) {
        // F11: Water Depth Map (0 to 8 blocks normalized)
        if (uIsWater == 1) fragColor = vec4(vec3(waterDepth / 8.0), 1.0);
        else fragColor = vec4(0.0, 0.0, 0.0, 1.0);
        return;
    } else if (uDebugMode == 13) {
        // F12: Beer-Lambert Transmission (T = exp(-mu * d))
        if (uIsWater == 1) fragColor = vec4(vec3(transmission), 1.0);
        else fragColor = vec4(0.0, 0.0, 0.0, 1.0);
        return;
    }

    float alpha = (uIsWater == 1) ? waterAlpha : 1.0;
    fragColor = vec4(finalDisplayColor, alpha);
}
