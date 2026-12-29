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
uniform int uIsFoliage;
uniform int uM5FoliageEnabled;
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
uniform int uM4StylizedWater;    // 0 = M1 baseline water, 1 = M4 stylized water overhaul
uniform int uCloudsEnabled;
uniform vec3 uZenithColor;
uniform vec3 uMidSkyColor;
uniform vec3 uHorizonColor;
uniform vec3 uWaterEdgeColor;
uniform vec3 uWaterFoamColor;
uniform vec3 uM4WaterShallowColor;
uniform vec3 uM4WaterMidColor;
uniform vec3 uM4WaterDeepColor;
uniform float uM4WaterFresnelF0;
uniform float uM4WaterAbsorptionMu;

// M6 Directional Shadow Map uniforms
uniform sampler2DShadow uShadowMap;
uniform mat4 uLightSpaceMatrix;
uniform int uShadowsEnabled;
uniform float uShadowFade;
uniform float uShadowStrength;
uniform float uShadowTexelSize;
uniform int uShadowPcfMode;
uniform float uShadowBiasMin;
uniform float uShadowBiasSlope;
uniform float uShadowNormalOffset;

// M7 Biome Atmosphere & Sky-Visibility Lighting uniforms
uniform sampler2DArray uBiomeTintMap;
uniform vec2 uBiomeMapOrigin;
uniform float uBiomeMapInvSpan;
uniform int uM7BiomeEnabled;
uniform int uM7SkyEnabled;
uniform float uCaveSkyFloor;
uniform float uCaveGroundFloor;
uniform float uSkyVisCurve;

// E5.2b Dynamic Atmosphere uniforms (exact 7-uniform contract shared with sky_fragment.glsl)
uniform float uCloudCover;
uniform float uOvercast;
uniform vec2 uCloudOffset;
uniform float uLightningFlash;
uniform float uMistStrength;
uniform float uMountainHaze;
uniform float uWeatherFogScale;

out vec4 fragColor;

float computeShadowVisibility(vec3 worldPos, vec3 norm, vec3 lightDir, float rawNdotL) {
    if (uShadowsEnabled == 0 || uShadowFade <= 0.001 || uShadowStrength <= 0.001) {
        return 1.0;
    }

    // Small receiver normal offset tightens contact shadows while suppressing self-shadow acne
    float normalScale = (uIsFoliage == 1) ? 0.45 : (1.0 - 0.50 * rawNdotL);
    vec3 offsetPos = worldPos + norm * (uShadowNormalOffset * normalScale);

    vec4 lightClip = uLightSpaceMatrix * vec4(offsetPos, 1.0);
    vec3 projCoords = lightClip.xyz / lightClip.w;
    projCoords = projCoords * 0.5 + 0.5;

    // Outside depth box -> fully lit
    if (projCoords.z > 1.0 || projCoords.z < 0.0
        || projCoords.x <= 0.0 || projCoords.x >= 1.0
        || projCoords.y <= 0.0 || projCoords.y >= 1.0) {
        return 1.0;
    }

    // Smoothly fade shadows out near the ortho frustum edge (zero hard rectangular boundary)
    float edgeDist = max(abs(projCoords.x - 0.5), abs(projCoords.y - 0.5));
    float edgeFade = 1.0 - smoothstep(0.41, 0.495, edgeDist);
    if (edgeFade <= 0.001) {
        return 1.0;
    }

    float baseBias = (uIsFoliage == 1)
        ? max(uShadowBiasMin * 3.0, uShadowBiasSlope * 0.85)
        : max(uShadowBiasSlope * (1.0 - rawNdotL), uShadowBiasMin);
    float compareDepth = projCoords.z - baseBias;

    float lit = 0.0;
    if (uShadowPcfMode == 0) {
        lit = texture(uShadowMap, vec3(projCoords.xy, compareDepth));
    } else if (uShadowPcfMode == 2) {
        // 5x5 hardware bilinear PCF (ultra-soft option)
        for (int y = -2; y <= 2; y++) {
            for (int x = -2; x <= 2; x++) {
                vec2 offset = vec2(float(x), float(y)) * uShadowTexelSize;
                lit += texture(uShadowMap, vec3(projCoords.xy + offset, compareDepth));
            }
        }
        lit /= 25.0;
    } else {
        // Default: 3x3 hardware bilinear PCF (balanced crispness & softness)
        for (int y = -1; y <= 1; y++) {
            for (int x = -1; x <= 1; x++) {
                vec2 offset = vec2(float(x), float(y)) * uShadowTexelSize;
                lit += texture(uShadowMap, vec3(projCoords.xy + offset, compareDepth));
            }
        }
        lit /= 9.0;
    }

    float effectiveWeight = uShadowFade * uShadowStrength * edgeFade;
    return mix(1.0, lit, effectiveWeight);
}

void main() {
    // 1. Texture Sample with Greedy Sub-Tile Atlas Wrapping & Seam-free Mipmapping
    // Water skips atlas lookup (vTileBase.x carries M7 sky visibility on water vertices).
    vec4 texColor;
    if (uIsWater == 1) {
        texColor = vec4(1.0);
    } else if (vTileBase.x <= 0.00001 && vTileBase.y <= 0.00001) {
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

    // M7 decode per-vertex sky visibility & foliage species inside existing 52-byte layout
    float rawSkyVis = 1.0;
    int foliageSpecies = 2;
    if (uIsWater == 1) {
        rawSkyVis = clamp(vTileBase.x, 0.0, 1.0);
    } else if (uIsFoliage == 1) {
        foliageSpecies = int(floor(vColor.g * 0.5 + 0.001));
        rawSkyVis = clamp(vColor.g - float(foliageSpecies) * 2.0, 0.0, 1.0);
    } else {
        rawSkyVis = clamp(vColor.g, 0.0, 1.0);
    }
    float effectiveSkyVis = (uM7SkyEnabled == 1) ? rawSkyVis : 1.0;
    float skyCurve = pow(effectiveSkyVis, uSkyVisCurve);
    float skyAmbientScale = mix(uCaveSkyFloor, 1.0, skyCurve);
    float groundAmbientScale = mix(uCaveGroundFloor, 1.0, skyCurve);
    // Smoothly attenuate unshadowed direct sunlight in deeply enclosed caves beyond M6 cascade
    float caveDirectMask = (uM7SkyEnabled == 1) ? smoothstep(0.0, 0.28, effectiveSkyVis) : 1.0;

    // 2. Physical Linear Lighting Calculations
    // Soft Half-Lambert wrap for gentle stylized lighting without crushing shadowed faces
    float rawNdotL = clamp(dot(norm, lightDir), 0.0, 1.0);
    float halfNdotL = dot(norm, lightDir) * 0.5 + 0.5;
    float NdotL = mix(rawNdotL, halfNdotL * halfNdotL, 0.50);
    float shadowVis = computeShadowVisibility(vWorldPos, norm, lightDir, rawNdotL);
    vec3 directIllum = uDirectLightColor * NdotL * shadowVis * caveDirectMask;

    // Environmental Hemisphere Sky Light (Normals pointing up get sky color, down get ground bounce)
    // M7 reduces sky ambient substantially in caves/overhangs without darkening exposed terrain.
    float upFactor = clamp(norm.y * 0.5 + 0.5, 0.0, 1.0);
    vec3 ambientIllum = mix(uGroundAmbientColor * groundAmbientScale, uSkyAmbientColor * skyAmbientScale, upFactor);
    // E5.2b distant lightning fill attenuated by per-vertex sky visibility so caves remain dark.
    if (uIsUnderwater == 0 && uLightningFlash > 0.001) {
        ambientIllum += vec3(0.18, 0.24, 0.36) * (uLightningFlash * skyCurve);
    }

    // Total incident lighting (un-occluded)
    vec3 totalIllum = directIllum + ambientIllum;

    // Baked Ambient Occlusion:
    // - Solid blocks carry AO in vColor.r (0.42..1.0); vColor.g carries M7 sky visibility.
    // - Foliage cutouts pack (AO, speciesIdx * 2.0 + skyVis, windWeight) into vColor.
    vec3 clampedAO;
    float foliageAO = 1.0;
    if (uIsWater == 1) {
        clampedAO = vec3(1.0);
    } else if (uIsFoliage == 1) {
        if (uM5FoliageEnabled == 1) {
            foliageAO = mix(uAoMinClamp, 1.0, vColor.r);
            clampedAO = vec3(foliageAO);
        } else {
            clampedAO = vec3(1.0);
        }
    } else {
        clampedAO = mix(vec3(uAoMinClamp), vec3(1.0), vec3(vColor.r));
    }
    vec3 finalLight = totalIllum * clampedAO;

    vec3 linearAlbedo = texColor.rgb;

    // M7 smooth world-space biome tint lookup (zero vertex attributes, 48 KB texture array)
    vec2 biomeUV = clamp((vWorldPos.xz - uBiomeMapOrigin) * uBiomeMapInvSpan, 0.0, 1.0);
    vec3 biomeWaterTint = vec3(1.0);
    if (uM7BiomeEnabled == 1) {
        if (uIsWater == 1) {
            biomeWaterTint = texture(uBiomeTintMap, vec3(biomeUV, 2.0)).rgb + vec3(0.5);
        } else {
            // Restrict biome tint strictly to green grass/leaf/stem texels so dirt, sand, stone,
            // wood bark, poppy red petals, and dandelion yellow heads retain authentic colors.
            float biomeGreenMask = smoothstep(0.006, 0.038, linearAlbedo.g - max(linearAlbedo.r, linearAlbedo.b * 0.90) * 1.05);
            if (biomeGreenMask > 0.001) {
                float layer = (uIsFoliage == 1) ? 1.0 : 0.0;
                vec3 biomeTint = texture(uBiomeTintMap, vec3(biomeUV, layer)).rgb + vec3(0.5);
                linearAlbedo = mix(linearAlbedo, linearAlbedo * biomeTint, biomeGreenMask);
            }
        }
    }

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

    // 3. Water Optical Shading (M4 stylized water overhaul or M1 baseline when uM4StylizedWater == 0)
    if (uIsWater == 1 && uM4StylizedWater == 1) {
        // vColor.r = water column depth in 8-block units, vColor.g = symmetric shoreline factor,
        // vColor.b = soft overhang corner AO (0 fallback -> 1.0)
        waterDepth = clamp(vColor.r * 8.0, 0.25, 16.0);
        float shorelineFactor = clamp(vColor.g, 0.0, 1.0);
        float waterAO = (vColor.b > 0.01) ? vColor.b : 1.0;
        vec3 viewDir = normalize(uCameraPos - vWorldPos);
        bool isTopFace = (norm.y > 0.5);
        bool isUnderside = (norm.y < -0.5);

        vec3 rawSunDir = normalize(uRawSunDir);
        float sunElev = clamp(rawSunDir.y, -1.0, 1.0);
        float dayAmt = smoothstep(0.04, 0.38, sunElev);
        float twilightAmt = smoothstep(-0.22, 0.05, sunElev) * (1.0 - smoothstep(0.08, 0.38, sunElev));
        float nightAmt = 1.0 - smoothstep(-0.22, 0.02, sunElev);

        // A. Rotated 3-Octave Analytical Wave Heightfield Normals + Domain Warp + Distance/Grazing Anti-Aliasing
        // Eliminates both checkerboard moire and parallel horizon zebra stripes at low viewing angles.
        float distFadeFine = 1.0 - smoothstep(14.0, 42.0, vFogDist);
        float distFadeMid  = 1.0 - smoothstep(22.0, 68.0, vFogDist);
        float distFadeLow  = 1.0 - smoothstep(34.0, 102.0, vFogDist);
        float grazingCalm  = smoothstep(0.05, 0.34, clamp(viewDir.y, 0.0, 1.0));
        float shallowCalm  = mix(0.60, 1.0, smoothstep(0.4, 3.0, waterDepth));
        float normalScale  = shallowCalm * (0.20 + 0.80 * grazingCalm);

        vec2 wp = vWorldPos.xz;
        // Organic gentle cross-warp breaks straight infinite wave crests into curved natural swells
        float swellWarp = 0.85 * sin(dot(wp, vec2(-0.500, 0.866)) * 0.19 + uTime * 0.25);
        float ph1 = dot(wp, vec2(0.866, 0.500)) * 0.44 + swellWarp + uTime * 0.68;
        float ph2 = dot(wp, vec2(-0.530, 0.848)) * 0.82 - uTime * 0.90;
        float ph3 = dot(wp, vec2(0.292, -0.956)) * 1.54 + uTime * 1.24;

        vec2 grad = vec2(0.0);
        if (isTopFace || isUnderside) {
            grad += vec2(0.866, 0.500) * (cos(ph1) * 0.022 * distFadeLow);
            grad += vec2(-0.530, 0.848) * (cos(ph2) * 0.019 * distFadeMid);
            grad += vec2(0.292, -0.956) * (cos(ph3) * 0.015 * distFadeFine);
            grad *= normalScale;
        }
        vec3 surfaceNorm = isTopFace ? normalize(vec3(-grad.x, 1.0, -grad.y))
                         : isUnderside ? normalize(vec3(grad.x, -1.0, grad.y))
                         : norm;

        // B. Beer-Lambert Optical Transmission & 4-Stop Smooth Chromatic Depth Gradient
        transmission = exp(-uM4WaterAbsorptionMu * waterDepth);
        waterAlpha = mix(0.92, 0.30, transmission);

        float t1 = smoothstep(0.25, 1.35, waterDepth);
        float t2 = smoothstep(1.10, 3.40, waterDepth);
        float t3 = smoothstep(2.90, 7.20, waterDepth);
        vec3 edgeCol = uWaterEdgeColor * biomeWaterTint;
        vec3 shallowCol = uM4WaterShallowColor * biomeWaterTint;
        vec3 midCol = uM4WaterMidColor * biomeWaterTint;
        vec3 deepCol = uM4WaterDeepColor * biomeWaterTint;
        waterBodyColor = mix(edgeCol, shallowCol, t1);
        waterBodyColor = mix(waterBodyColor, midCol, t2);
        waterBodyColor = mix(waterBodyColor, deepCol, t3);

        // Gentle shallow shoreline turquoise clarity & subtle under-surface sunlight shimmer
        float shallowMask = (1.0 - smoothstep(0.5, 3.2, waterDepth));
        if (isTopFace && shallowMask > 0.01) {
            float shimmerWave = 0.5 + 0.5 * sin(ph2 * 1.35 + ph3 * 1.15);
            float shimmer = pow(shimmerWave, 2.2) * shallowMask * (0.24 * dayAmt + 0.12 * twilightAmt) * caveDirectMask;
            waterBodyColor = mix(waterBodyColor, edgeCol * (1.28 + 0.35 * shimmer), max(shorelineFactor * 0.32, shimmer * 0.48));
        }

        if (uIsUnderwater == 1 && isUnderside) {
            // Underwater underside: dreamy aquatic Snell-window glow softly blended into underwater fog
            float upCos = clamp(dot(vec3(0.0, -1.0, 0.0), viewDir), 0.0, 1.0);
            float snell = smoothstep(0.18, 0.78, upCos);
            vec3 skyUnder = mix(uFogColor * 0.95, uMidSkyColor * 0.38, snell * 0.65);
            linearRadiance = mix(waterBodyColor * 0.55, skyUnder, 0.28 + 0.42 * snell);
            waterAlpha = mix(0.68, 0.42, snell);
        } else {
            // C. Schlick Fresnel + Analytical Sky, Horizon & Subtle Cloud Reflection
            float NdotV = clamp(dot(surfaceNorm, viewDir), 0.0, 1.0);
            fresnel = uM4WaterFresnelF0 + (1.0 - uM4WaterFresnelF0) * pow(1.0 - NdotV, 4.5);

            vec3 reflDir = reflect(-viewDir, surfaceNorm);
            float rh = clamp(reflDir.y, 0.0, 1.0);
            float lowMix = smoothstep(0.0, 1.0, pow(clamp(rh / 0.28, 0.0, 1.0), 0.72));
            float highMix = pow(clamp((rh - 0.16) / 0.82, 0.0, 1.0), 0.80);
            vec3 skyReflect = mix(uHorizonColor, uMidSkyColor, lowMix);
            skyReflect = mix(skyReflect, uZenithColor, highMix);

            // Azimuthal solar horizon warmth matching M2 sky dome
            vec2 rXZ = normalize(reflDir.xz + vec2(1e-5, 0.0));
            vec2 sXZ = normalize(rawSunDir.xz + vec2(1e-5, 0.0));
            float rAlign = dot(rXZ, sXZ);
            float warmRefl = pow(max(rAlign * 0.5 + 0.5, 0.0), 2.4) * exp(-rh * 3.8) * (0.14 * dayAmt + 0.58 * twilightAmt);
            skyReflect = mix(skyReflect, uHorizonWarmColor, clamp(warmRefl, 0.0, 0.62));

            // Optional lightweight analytical cloud reflection synchronized with sky_fragment.glsl
            if (uCloudsEnabled == 1 && isTopFace && reflDir.y > 0.05) {
                float coverShift = (uCloudCover - 0.35) * 0.42;
                float overcastAmt = clamp(uOvercast, 0.0, 1.0);
                vec2 cUV = reflDir.xz / (reflDir.y + 0.28) * 0.48 + uCloudOffset;
                float cWave = 0.5 + 0.28 * sin(cUV.x * 2.0 + cUV.y * 1.2 + sin(cUV.y * 1.7))
                                  + 0.22 * cos(cUV.y * 2.4 - cUV.x * 1.5 + cos(cUV.x * 1.3));
                float cLow = clamp(0.62 - coverShift * 0.65, 0.12, 0.85);
                float cHigh = clamp(0.88 - coverShift * 0.65, cLow + 0.14, 0.98);
                float cMask = smoothstep(cLow, cHigh, cWave) * smoothstep(0.05, 0.26, reflDir.y) * (1.0 - smoothstep(42.0, 130.0, vFogDist));
                vec3 cCol = vec3(1.12, 1.10, 1.06) * dayAmt + vec3(1.32, 0.60, 0.24) * twilightAmt + vec3(0.022, 0.034, 0.068) * nightAmt;
                cCol *= mix(vec3(1.0), vec3(0.54, 0.59, 0.68), overcastAmt * 0.72);
                if (uLightningFlash > 0.001) {
                    cCol += vec3(0.45, 0.58, 0.88) * uLightningFlash;
                }
                float cOpacity = clamp((0.18 * dayAmt + 0.24 * twilightAmt + 0.09 * nightAmt) * mix(1.0, 1.55, overcastAmt), 0.0, 0.65);
                skyReflect = mix(skyReflect, cCol, cMask * cOpacity);
            }
            if (uLightningFlash > 0.001 && uIsUnderwater == 0) {
                skyReflect += vec3(0.28, 0.38, 0.62) * (uLightningFlash * smoothstep(0.02, 0.30, reflDir.y) * skyCurve);
            }

            // Cap reflection blend so water keeps its stylized voxel-adventure blue identity;
            // M7 attenuates sky reflection on sheltered underground cave water pools.
            float reflWeight = clamp(fresnel * 0.62 + 0.06, 0.0, 0.64) * (isTopFace ? 1.0 : 0.45) * skyCurve;
            vec3 waterBase = waterBodyColor * finalLight * waterAO;
            vec3 waterSurface = mix(waterBase, skyReflect, reflWeight);

            // D. Soft Dual-Lobe Sun/Moon Specular Highlight (distance-stabilized to prevent horizon flicker)
            vec3 halfDir = normalize(lightDir + viewDir);
            float NdotH = max(0.0, dot(surfaceNorm, halfDir));
            float broadSheen = pow(NdotH, 26.0) * (0.14 + 0.16 * twilightAmt);
            float coreSparkle = pow(NdotH, 96.0) * (0.42 + 0.26 * twilightAmt) * (0.35 + 0.65 * distFadeMid);
            vec3 glintTint = mix(uDirectLightColor, uHorizonWarmColor, twilightAmt * 0.45);
            specularReflection = glintTint * (broadSheen + coreSparkle) * (isTopFace ? 1.0 : 0.25) * shadowVis * caveDirectMask;

            linearRadiance = waterSurface + specularReflection;

            // E. Stylized Animated Shoreline Foam (top surfaces only, above water only, distance-faded)
            if (isTopFace && uIsUnderwater == 0 && shorelineFactor > 0.08) {
                float foamDistFade = 1.0 - smoothstep(55.0, 140.0, vFogDist);
                if (foamDistFade > 0.005) {
                    // Organic breakup warp using rotated multi-sine patterns (no rigid white outline or grid tiling)
                    float fWarp = sin(wp.x * 1.15 + wp.y * 0.85 + uTime * 0.65)
                                * cos(wp.y * 1.42 - wp.x * 0.78 - uTime * 0.48);
                    float fBreak = 0.5 + 0.28 * sin(wp.x * 2.35 - wp.y * 1.95 + fWarp * 1.8 + uTime * 0.42)
                                       + 0.22 * cos(wp.y * 2.85 + wp.x * 2.15 - fWarp * 1.4 - uTime * 0.35);

                    // Delicate contact lace hugging solid banks + wispy lapping ripple ribbon over shallow sand
                    float lap = 0.5 + 0.5 * sin(shorelineFactor * 11.5 - uTime * 1.55 + fWarp * 2.4);
                    float contactBand = smoothstep(0.75, 0.98, shorelineFactor) * (0.40 + 0.60 * fBreak);
                    float shallowRibbon = (1.0 - smoothstep(0.40, 1.75, waterDepth))
                                        * smoothstep(0.32, 0.86, shorelineFactor)
                                        * smoothstep(0.62, 0.90, lap * (0.55 + 0.60 * fBreak)) * 0.50;
                    float foamRaw = max(contactBand, shallowRibbon);
                    float foamAlpha = smoothstep(0.30, 0.82, foamRaw) * foamDistFade * 0.72;

                    if (foamAlpha > 0.005) {
                        vec3 foamLight = uSkyAmbientColor * (1.05 * skyAmbientScale)
                                       + uDirectLightColor * (0.65 * shadowVis * caveDirectMask)
                                       + uGroundAmbientColor * (0.22 * groundAmbientScale);
                        vec3 foamCol = uWaterFoamColor * foamLight * waterAO;
                        linearRadiance = mix(linearRadiance, foamCol, foamAlpha);
                        waterAlpha = max(waterAlpha, foamAlpha * 0.86);
                    }
                }
            }
        }
    } else if (uIsWater == 1) {
        // M1 baseline water optical shading (preserved verbatim when uM4StylizedWater == 0)
        // vColor.r = physical water column depth in normalized 8-block units (0.0 to 2.0)
        // vColor.g = shoreline adjacency factor (1.0 at shore, 0.0 in open water)
        waterDepth = clamp(vColor.r * 8.0, 0.4, 16.0);
        float shorelineFactor = vColor.g;

        vec2 waveCoord1 = vWorldPos.xz * 0.16 + vec2(uTime * 0.06, uTime * 0.04);
        vec2 waveCoord2 = vWorldPos.zx * 0.22 - vec2(uTime * 0.04, uTime * 0.07);
        float waveN1 = sin(waveCoord1.x * 2.5 + waveCoord1.y * 3.0);
        float waveN2 = cos(waveCoord2.x * 3.0 - waveCoord2.y * 2.6);
        vec3 surfaceNorm = normalize(vec3(waveN1 * 0.040, 1.0, waveN2 * 0.040));

        transmission = exp(-uWaterAbsorptionMu * waterDepth);
        waterAlpha = mix(0.90, 0.38, transmission);

        float depthFactor = clamp(waterDepth / 6.0, 0.0, 1.0);
        vec3 m1Shallow = uWaterShallowColor * biomeWaterTint;
        vec3 m1Mid = uWaterMidColor * biomeWaterTint;
        vec3 m1Deep = uWaterDeepColor * biomeWaterTint;
        if (depthFactor < 0.45) {
            waterBodyColor = mix(m1Shallow, m1Mid, depthFactor / 0.45);
        } else {
            waterBodyColor = mix(m1Mid, m1Deep, (depthFactor - 0.45) / 0.55);
        }

        if (shorelineFactor > 0.1) {
            waterBodyColor = mix(waterBodyColor, m1Shallow * 1.10, shorelineFactor * 0.25);
        }

        vec3 viewDir = normalize(uCameraPos - vWorldPos);
        float NdotV = clamp(dot(surfaceNorm, viewDir), 0.0, 1.0);
        fresnel = uWaterFresnelF0 + (1.0 - uWaterFresnelF0) * pow(1.0 - NdotV, 5.0);

        vec3 skyReflectColor = mix(uGroundAmbientColor * groundAmbientScale, uSkyAmbientColor * skyAmbientScale, 0.90);
        vec3 waterSurface = mix(waterBodyColor * finalLight, skyReflectColor, fresnel * 0.48 * skyCurve);

        vec3 halfDir = normalize(lightDir + viewDir);
        float spec = pow(max(0.0, dot(surfaceNorm, halfDir)), uWaterSpecularPower);
        specularReflection = uDirectLightColor * (spec * uWaterSpecularStrength * caveDirectMask);

        linearRadiance = waterSurface + specularReflection;
    } else {
        linearRadiance = linearAlbedo * finalLight;

        // M5 analytical leaf & plant translucency (subsurface sunlight transmission)
        // Subtle green-tinted warm glow when looking through canopies toward the sun/moon.
        if (uIsFoliage == 1 && uM5FoliageEnabled == 1) {
            vec3 viewToFrag = normalize(vWorldPos - uCameraPos);
            vec3 rawSunDir = normalize(uRawSunDir);
            float sunElev = clamp(rawSunDir.y, -1.0, 1.0);
            float dayAmt = smoothstep(0.02, 0.35, sunElev);
            float twilightAmt = smoothstep(-0.20, 0.05, sunElev) * (1.0 - smoothstep(0.08, 0.36, sunElev));

            float backLight = pow(clamp(dot(viewToFrag, lightDir), 0.0, 1.0), 3.6);
            float wrapRim = pow(clamp(dot(viewToFrag, lightDir) * 0.5 + 0.5, 0.0, 1.0), 3.0) * 0.08;
            float transAmount = (backLight + wrapRim) * (0.35 + 0.65 * foliageAO);

            float speciesScale;
            if (foliageSpecies >= 4) {
                speciesScale = 0.20; // Subtle glow on tall grass/flowers
            } else if (foliageSpecies == 3) {
                speciesScale = 0.44; // Airy translucent birch leaves
            } else if (foliageSpecies == 2) {
                speciesScale = 0.38; // Oak leaves
            } else if (foliageSpecies == 1) {
                speciesScale = 0.24; // Dense dark oak canopy
            } else {
                speciesScale = 0.28; // Spruce needles
            }

            float timeScale = 0.12 + 0.88 * dayAmt + 0.38 * twilightAmt;
            vec3 transTint = mix(linearAlbedo * vec3(1.12, 1.32, 0.62), vec3(0.42, 0.78, 0.24), 0.20);
            float transShadowMask = mix(0.32, 1.0, shadowVis) * caveDirectMask;
            linearRadiance += transTint * uDirectLightColor * (transAmount * speciesScale * timeScale * transShadowMask);
        }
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
        float wFogScale = max(uWeatherFogScale, 1.0);
        float effStart = startDist / wFogScale;
        float effEnd = uFogEnd / (1.0 + (wFogScale - 1.0) * 0.55);
        float t = clamp((vFogDist - effStart) / max(effEnd - effStart, 1.0), 0.0, 1.0);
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

            // E5.2b weather/biome valley mist & alpine mountain haze (cave-safe via sky visibility mask)
            float weatherSkyMask = (uM7SkyEnabled == 1) ? smoothstep(0.0, 0.20, effectiveSkyVis) : 1.0;
            float weatherMist = exp(-max(vWorldPos.y - 56.0, 0.0) * 0.075)
                              * smoothstep(42.0, 155.0, vFogDist)
                              * (uMistStrength * (0.45 * dayAmt + 0.65 * twilightAmt + 0.30 * nightAmt))
                              * weatherSkyMask;
            float mountainHazeAmt = smoothstep(82.0, 148.0, vWorldPos.y)
                                  * smoothstep(48.0, 180.0, vFogDist)
                                  * (uMountainHaze * (0.55 * dayAmt + 0.65 * twilightAmt + 0.25 * nightAmt))
                                  * weatherSkyMask;
            float extraMistHaze = max(valleyMist + weatherMist, mountainHazeAmt);
            combinedFog = clamp(aerialFog + extraMistHaze * (1.0 - aerialFog), 0.0, 1.0);

            // Directional sun/twilight in-scattering matching sky_fragment.glsl azimuthal Mie glow
            vec3 viewDirToFrag = normalize(vWorldPos - uCameraPos);
            vec2 vXZ = normalize(viewDirToFrag.xz + vec2(1e-5, 0.0));
            vec2 sXZ = normalize(rawSunDir.xz + vec2(1e-5, 0.0));
            float hAlign = dot(vXZ, sXZ);
            float sDot = dot(viewDirToFrag, rawSunDir);
            float dayScatter = (pow(max(sDot, 0.0), 4.0) * 0.10 + pow(max(hAlign, 0.0), 3.0) * 0.08) * dayAmt;
            float sunsetScatter = (pow(max(hAlign * 0.5 + 0.5, 0.0), 2.4) * 0.28 + pow(max(sDot, 0.0), 4.0) * 0.24) * twilightAmt;
            float scatterAmt = clamp(dayScatter + sunsetScatter, 0.0, 0.52) * (1.0 - clamp(uOvercast, 0.0, 1.0) * 0.78);
            fogTint = mix(uFogColor, uHorizonWarmColor, scatterAmt * smoothstep(0.04, 0.85, combinedFog));
            if (mountainHazeAmt > 0.001) {
                fogTint = mix(fogTint, fogTint * vec3(0.90, 0.96, 1.10), clamp(mountainHazeAmt * 1.35, 0.0, 0.45));
            }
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
