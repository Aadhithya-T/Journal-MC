#version 330 core

in vec3 vWorldDir;

uniform vec3 uSunDir;
uniform vec3 uZenithColor;
uniform vec3 uMidSkyColor;
uniform vec3 uHorizonColor;
uniform vec3 uHorizonWarmColor;
uniform vec3 uAntiSolarColor;
uniform vec3 uSunColor;
uniform float uTimeOfDay; // 0.0 = Dawn (06:00), 0.25 = Noon (12:00), 0.5 = Sunset (18:00), 0.75 = Midnight (00:00)
uniform float uExposure;
uniform float uTime;
uniform int uStylizedSky; // 0 = M1 baseline verbatim, 1 = M2.1 stylized sky dome
uniform int uCloudsEnabled; // 0 = off, 1 = M2.2 analytical procedural drifting clouds
uniform int uAtmosphericFogEnabled; // 0 = M1 fog seam ramp, 1 = M2.3 matched directional horizon glow
// E5.2b Dynamic Atmosphere uniforms (exact M2.2 clear parity at cover=0.35, overcast=0, lightning=0)
uniform float uCloudCover;
uniform float uOvercast;
uniform vec2 uCloudOffset;
uniform float uLightningFlash;

out vec4 fragColor;

// M1 baseline pseudo-random hash (kept verbatim for exact pixel parity when uStylizedSky == 0)
float hashM1(vec3 p) {
    p = fract(p * 0.3183099 + 0.1);
    p *= 17.0;
    return fract(p.x * p.y * p.z * (p.x + p.y + p.z));
}

// Trig-free 3D hashes for isotropic pinpoint stars & subtle Milky Way structure
float hash31(vec3 p) {
    p = fract(p * 0.1031);
    p += dot(p, p.zyx + 31.32);
    return fract((p.x + p.y) * p.z);
}

vec3 hash33(vec3 p) {
    p = fract(p * vec3(0.1031, 0.1030, 0.0973));
    p += dot(p, p.yxz + 33.33);
    return fract((p.xxy + p.yxx) * p.zyx);
}

float noise3(vec3 p) {
    vec3 i = floor(p);
    vec3 f = fract(p);
    f = f * f * (3.0 - 2.0 * f);

    float n000 = hash31(i + vec3(0.0, 0.0, 0.0));
    float n100 = hash31(i + vec3(1.0, 0.0, 0.0));
    float n010 = hash31(i + vec3(0.0, 1.0, 0.0));
    float n110 = hash31(i + vec3(1.0, 1.0, 0.0));
    float n001 = hash31(i + vec3(0.0, 0.0, 1.0));
    float n101 = hash31(i + vec3(1.0, 0.0, 1.0));
    float n011 = hash31(i + vec3(0.0, 1.0, 1.0));
    float n111 = hash31(i + vec3(1.0, 1.0, 1.0));

    float nx00 = mix(n000, n100, f.x);
    float nx10 = mix(n010, n110, f.x);
    float nx01 = mix(n001, n101, f.x);
    float nx11 = mix(n011, n111, f.x);
    float nxy0 = mix(nx00, nx10, f.y);
    float nxy1 = mix(nx01, nx11, f.y);
    return mix(nxy0, nxy1, f.z);
}

float fbm3(vec3 p) {
    float v = 0.0;
    float amp = 0.5;
    for (int i = 0; i < 3; i++) {
        v += amp * noise3(p);
        p = p * 2.07 + vec3(13.1, 7.7, 19.3);
        amp *= 0.5;
    }
    return v;
}

float hash21(vec2 p) {
    vec3 p3 = fract(vec3(p.xyx) * 0.1031);
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.x + p3.y) * p3.z);
}

float noise2(vec2 p) {
    vec2 i = floor(p);
    vec2 f = fract(p);
    f = f * f * (3.0 - 2.0 * f);

    float a = hash21(i);
    float b = hash21(i + vec2(1.0, 0.0));
    float c = hash21(i + vec2(0.0, 1.0));
    float d = hash21(i + vec2(1.0, 1.0));
    return mix(mix(a, b, f.x), mix(c, d, f.x), f.y);
}

// Rotated 4-octave value-noise FBM (eliminates axis-aligned tiling artifacts)
const mat2 CLOUD_ROT = mat2(0.80, -0.60, 0.60, 0.80);

float fbm2Cloud(vec2 p) {
    float v = 0.0;
    float amp = 0.50;
    for (int i = 0; i < 4; i++) {
        v += amp * noise2(p);
        p = CLOUD_ROT * p * 2.08 + vec2(11.3, 7.1);
        amp *= 0.48;
    }
    return v;
}

// Analytical drifting cloud density with macro coverage gaps and gentle domain warp
float sampleCloudDensity(vec2 uv, vec2 wind) {
    vec2 baseUV = uv * 0.62 + wind + vec2(1.4, 2.3);
    // Macro weather coverage keeps open sky breathing naturally between cloud banks
    float macro = noise2(baseUV * 0.45 + vec2(2.1, -1.7) + wind * 0.35);
    float warpX = noise2(baseUV * 0.90 + vec2(1.9, 5.2));
    float warpY = noise2(baseUV * 0.90 + vec2(-4.1, 2.8));
    vec2 warped = baseUV + (vec2(warpX, warpY) - 0.5) * 0.48;

    float detail = fbm2Cloud(warped);
    float density = detail * (0.76 + 0.46 * macro);
    // At neutral uCloudCover == 0.35, coverShift == 0.0 -> exact smoothstep(0.45, 0.64, density).
    float coverShift = (uCloudCover - 0.35) * 0.28;
    float lowEdge = clamp(0.45 - coverShift, 0.24, 0.68);
    float highEdge = clamp(0.64 - coverShift, lowEdge + 0.16, 0.88);
    return smoothstep(lowEdge, highEdge, density);
}

void applyM2Clouds(inout vec3 skyColor, vec3 dir, vec3 sunDir, float dayAmt, float twilightAmt, float nightAmt) {
    float height = dir.y;
    if (height <= 0.012) return;

    float horizonFade = smoothstep(0.012, 0.19, height);
    // Gentle planetary curvature keeps distant clouds arching toward the horizon cleanly
    vec2 cloudUV = dir.xz / (height + 0.16);
    vec2 wind = uCloudOffset;

    float density = sampleCloudDensity(cloudUV, wind);

    // Subtle high-altitude wispy cirrus veil for atmospheric depth
    vec2 cirrusUV = CLOUD_ROT * (cloudUV * 0.72) + wind * 0.45 + vec2(7.3, -4.9);
    float cirrusRaw = fbm2Cloud(cirrusUV * vec2(1.5, 0.75));
    float cirrusAlpha = smoothstep(0.56, 0.80, cirrusRaw) * 0.22 * (1.0 - density * 0.75);

    float maxOpacity = mix(0.88, 0.97, clamp(uOvercast, 0.0, 1.0));
    float totalAlpha = clamp((density * mix(0.86, 0.98, clamp(uOvercast, 0.0, 1.0)) + cirrusAlpha) * horizonFade, 0.0, maxOpacity);
    if (totalAlpha <= 0.001) return;

    // Single-tap directional thickness sample toward sun/moon (zero ray marching)
    vec2 lightXZ = (sunDir.y >= -0.05) ? sunDir.xz : -sunDir.xz;
    vec2 lightStep = normalize(lightXZ + vec2(1e-5, 0.0)) * 0.12;
    float towardLight = sampleCloudDensity(cloudUV + lightStep, wind);
    // Soft bright rims along thinner edges (softened under heavy overcast)
    float overcastAmt = clamp(uOvercast, 0.0, 1.0);
    float reliefScale = mix(1.65, 0.48, overcastAmt);
    float litFactor = clamp(0.58 + (density - towardLight) * reliefScale, 0.0, 1.0);
    float edgeRim = smoothstep(0.0, 0.55, 1.0 - density) * 0.35 * (1.0 - overcastAmt * 0.72);
    float sunDot = dot(dir, sunDir);
    float moonDot = dot(dir, -sunDir);
    float silverLining = pow(max(sunDot, 0.0), 5.0) * smoothstep(-0.12, 0.08, sunDir.y) * edgeRim;
    float moonSilver = pow(max(moonDot, 0.0), 6.0) * smoothstep(-0.05, 0.12, -sunDir.y) * edgeRim;

    // Time-of-day cloud palette (calibrated for uExposure + extended Reinhard W=1.8)
    vec3 dayLit = vec3(1.42, 1.40, 1.35);
    vec3 dayShade = vec3(0.38, 0.58, 0.92);
    vec3 sunsetLit = vec3(1.52, 0.66, 0.22);
    vec3 sunsetShade = vec3(0.20, 0.12, 0.26);
    vec3 nightLit = vec3(0.030, 0.044, 0.082);
    vec3 nightShade = vec3(0.009, 0.015, 0.032);

    vec3 litCol = dayLit * dayAmt + sunsetLit * twilightAmt + nightLit * nightAmt;
    vec3 shadeCol = dayShade * dayAmt + sunsetShade * twilightAmt + nightShade * nightAmt;

    // Overcast & storm decks shift smoothly to cool steel-slate undersides while preserving astronomical brightness
    vec3 overcastLit = litCol * vec3(0.56, 0.60, 0.67);
    vec3 overcastShade = shadeCol * vec3(0.46, 0.50, 0.58);
    litCol = mix(litCol, overcastLit, overcastAmt * 0.82);
    shadeCol = mix(shadeCol, overcastShade, overcastAmt * 0.82);

    vec3 cloudColor = mix(shadeCol, litCol, clamp(litFactor + cirrusAlpha * 0.85, 0.0, 1.0));
    cloudColor += mix(vec3(0.95, 0.88, 0.72), vec3(1.45, 0.68, 0.24), twilightAmt) * silverLining * (0.65 + 0.75 * twilightAmt);
    cloudColor += vec3(0.10, 0.14, 0.24) * moonSilver * nightAmt;

    // Distant sheet-lightning illumination inside cloud bellies (zero when uLightningFlash == 0)
    if (uLightningFlash > 0.001) {
        cloudColor += vec3(0.55, 0.68, 0.95) * (uLightningFlash * (0.28 + 0.45 * density));
    }

    // Slight atmospheric perspective tinting on clouds near the horizon
    vec3 horizonHaze = mix(uHorizonColor, uHorizonWarmColor, pow(max(dot(normalize(dir.xz + vec2(1e-5, 0.0)), normalize(sunDir.xz + vec2(1e-5, 0.0))) * 0.5 + 0.5, 0.0), 2.2) * twilightAmt * 0.55 * (1.0 - overcastAmt * 0.75));
    cloudColor = mix(horizonHaze, cloudColor, smoothstep(0.02, 0.28, height));

    // Subtle attenuation at night keeps stars and Milky Way clear behind wispy night clouds
    float nightFade = mix(1.0, mix(0.36, 0.82, overcastAmt), nightAmt);
    skyColor = mix(skyColor, cloudColor, totalAlpha * nightFade);
}

void buildBasis(vec3 forward, out vec3 right, out vec3 up) {
    vec3 refUp = abs(forward.y) > 0.98 ? vec3(0.0, 0.0, 1.0) : vec3(0.0, 1.0, 0.0);
    right = normalize(cross(forward, refUp));
    up = cross(right, forward);
}

vec3 starLayer(vec3 dir, float scale, float threshold, float maxRadius, float intensity, float time) {
    vec3 p = dir * scale;
    vec3 cell = floor(p);
    vec3 local = fract(p);

    vec3 rnd = hash33(cell);
    if (rnd.x < threshold) return vec3(0.0);

    // Keep star center slightly away from cell borders to avoid clipping
    vec3 center = mix(vec3(0.24), vec3(0.76), rnd.yzx);
    float d = length(local - center);

    float brightness = (rnd.x - threshold) / (1.0 - threshold);
    float radius = mix(maxRadius * 0.45, maxRadius, brightness);
    float disc = smoothstep(radius, radius * 0.12, d);
    if (disc <= 0.001) return vec3(0.0);

    // Subtle spectral star temperature: ice-blue -> crisp white -> warm gold
    vec3 coolTint = vec3(0.66, 0.84, 1.00);
    vec3 whiteTint = vec3(1.00, 0.99, 0.96);
    vec3 warmTint = vec3(1.00, 0.82, 0.58);
    vec3 tint = (rnd.y < 0.45)
        ? mix(coolTint, whiteTint, rnd.y / 0.45)
        : mix(whiteTint, warmTint, (rnd.y - 0.45) / 0.55);

    // Slow gentle twinkle (deterministic when uTime == 0.0)
    float phase = rnd.z * 6.2831853 + rnd.x * 37.0;
    float speed = 0.9 + rnd.y * 1.4;
    float twinkle = 0.78 + 0.22 * sin(time * speed + phase);

    return tint * disc * (0.35 + 0.65 * brightness * brightness) * intensity * twinkle;
}

vec3 renderM1Sky(vec3 dir, vec3 sunDir) {
    float height = dir.y;
    vec3 skyColor;
    if (height > 0.0) {
        float hFactor = clamp(height, 0.0, 1.0);
        skyColor = mix(uHorizonColor, uZenithColor, pow(hFactor, 0.65));
    } else {
        skyColor = mix(uHorizonColor, uHorizonColor * 0.65, clamp(-height * 2.5, 0.0, 1.0));
    }

    float sunElevation = uSunDir.y;
    if (sunElevation < 0.0 && height > 0.08) {
        float nightFactor = clamp((0.0 - sunElevation) / 0.25, 0.0, 1.0);
        vec3 starGrid = floor(dir * 220.0);
        float starVal = hashM1(starGrid);
        if (starVal > 0.988) {
            float twinkle = sin(starVal * 60.0 + dir.x * 20.0) * 0.3 + 0.7;
            skyColor += vec3(0.9, 0.95, 1.0) * (starVal - 0.988) * 60.0 * twinkle * nightFactor;
        }
    }

    float sunDot = dot(dir, sunDir);
    if (sunElevation > -0.15 && sunDot > 0.70) {
        float sunAngle = acos(clamp(sunDot, -1.0, 1.0));
        vec3 sunUp = vec3(0.0, 1.0, 0.0);
        vec3 sunRight = normalize(cross(sunDir, sunUp));
        sunUp = cross(sunRight, sunDir);
        float x = dot(dir, sunRight);
        float y = dot(dir, sunUp);
        if (abs(x) < 0.042 && abs(y) < 0.042 && sunDot > 0.99) {
            skyColor = uSunColor * 1.35;
        } else {
            float glow = exp(-sunAngle * 7.5) * 0.60;
            skyColor += uSunColor * glow;
        }
    }

    vec3 moonDir = -sunDir;
    float moonDot = dot(dir, moonDir);
    if (sunElevation < 0.20 && moonDot > 0.85) {
        vec3 moonUp = vec3(0.0, 1.0, 0.0);
        vec3 moonRight = normalize(cross(moonDir, moonUp));
        moonUp = cross(moonRight, moonDir);
        float mx = dot(dir, moonRight);
        float my = dot(dir, moonUp);
        if (abs(mx) < 0.038 && abs(my) < 0.038 && moonDot > 0.992) {
            skyColor = vec3(0.92, 0.95, 1.0);
        } else {
            float moonGlow = exp(-acos(clamp(moonDot, -1.0, 1.0)) * 9.0) * 0.25;
            skyColor += vec3(0.70, 0.80, 1.0) * moonGlow;
        }
    }

    return skyColor;
}

vec3 renderM2StylizedSky(vec3 dir, vec3 sunDir) {
    float height = dir.y;
    float h = max(height, 0.0);
    float sunElev = clamp(sunDir.y, -1.0, 1.0);

    // Phase weights synced to authoritative WorldClock solar elevation
    float dayAmt = smoothstep(0.04, 0.38, sunElev);
    float twilightAmt = smoothstep(-0.22, 0.05, sunElev) * (1.0 - smoothstep(0.08, 0.38, sunElev));
    float nightAmt = 1.0 - smoothstep(-0.22, 0.02, sunElev);

    // 1. Multi-Stop Atmospheric Sky Gradient (Horizon -> Mid -> Zenith)
    // At dir.y == 0.0, base sky matches uHorizonColor verbatim to preserve M1 fog-seam parity.
    vec3 skyColor;
    if (height >= 0.0) {
        float lowCurve = pow(clamp(h / 0.28, 0.0, 1.0), 0.72);
        float lowMix = smoothstep(0.0, 1.0, lowCurve);
        float highMix = pow(clamp((h - 0.16) / 0.82, 0.0, 1.0), 0.80);

        skyColor = mix(uHorizonColor, uMidSkyColor, lowMix);
        skyColor = mix(skyColor, uZenithColor, highMix);
    } else {
        float downFade = smoothstep(0.0, 0.45, -height);
        skyColor = mix(uHorizonColor, uHorizonColor * 0.62, downFade);
    }

    // 2. Azimuthal Scattering: Solar Mie Glow & Anti-Solar Belt of Venus
    vec2 dirXZ = normalize(dir.xz + vec2(1e-5, 0.0));
    vec2 sunXZ = normalize(sunDir.xz + vec2(1e-5, 0.0));
    float horizAlign = dot(dirXZ, sunXZ);
    float sunDot = dot(dir, sunDir);
    vec3 moonDir = -sunDir;
    float moonDot = dot(dir, moonDir);

    // When M2.3 atmospheric fog supplies matching directional in-scattering, blend seamlessly
    // closer to dir.y == 0; otherwise keep the softer M2.1 horizon ramp.
    float horizonRampBase = (uAtmosphericFogEnabled == 1) ? 0.65 : 0.28;
    float horizonRamp = mix(horizonRampBase, 1.0, smoothstep(0.0, 0.045, h));

    if (height > -0.02) {
        float aboveFade = smoothstep(-0.02, 0.03, height);

        // Daytime subtle crisp solar haze
        float dayHaze = pow(max(sunDot, 0.0), 5.0) * 0.14 + pow(max(horizAlign, 0.0), 3.0) * exp(-h * 5.0) * 0.12;
        skyColor = mix(skyColor, uHorizonWarmColor, clamp(dayHaze * dayAmt * horizonRamp * aboveFade, 0.0, 0.35));

        // Sunset / Sunrise glowing apricot-gold horizon arch + rosy-violet opposite horizon (Belt of Venus)
        float sunAzimuthGlow = pow(max(horizAlign * 0.5 + 0.5, 0.0), 2.4);
        float sunsetBand = exp(-h * 4.4) * (0.28 + 0.72 * sunAzimuthGlow);
        float sunsetFocus = pow(max(sunDot, 0.0), 4.0) * exp(-h * 2.8) * 0.52;
        skyColor = mix(skyColor, uHorizonWarmColor, clamp((sunsetBand * 0.42 + sunsetFocus) * twilightAmt * horizonRamp * aboveFade, 0.0, 0.72));

        float antiSolarMask = smoothstep(-0.15, -0.95, horizAlign);
        float beltBand = exp(-pow((h - 0.12) / 0.15, 2.0));
        skyColor = mix(skyColor, uAntiSolarColor, beltBand * antiSolarMask * twilightAmt * 0.45 * aboveFade);

        // Soft cool silvery atmospheric glow around the moon at night
        float nightMoonVeil = pow(max(moonDot, 0.0), 4.5) * 0.45 * smoothstep(-0.05, 0.15, moonDir.y);
        skyColor += uHorizonWarmColor * (nightMoonVeil * nightAmt * aboveFade);
    }

    // 3. Natural Night Sky: Subtle Milky Way Ribbon & Two-Tier Pinpoint Multi-Spectral Stars
    // Stars fade in strictly after sun dips below horizon (zero sunset stars).
    float overcastVeil = 1.0 - clamp(uOvercast, 0.0, 1.0) * 0.90;
    float starFade = smoothstep(0.02, -0.22, sunElev) * overcastVeil;
    if (starFade > 0.001 && height > 0.01) {
        float horizonExtinction = smoothstep(0.03, 0.24, h);
        float moonGlareFade = 1.0 - 0.82 * smoothstep(0.86, 0.99, moonDot) * smoothstep(-0.05, 0.12, moonDir.y);
        float starMask = starFade * horizonExtinction * moonGlareFade;

        // Subtle tilted Milky Way dust band (oriented diagonally across the night sky)
        vec3 galNormal = normalize(vec3(0.28, 0.62, -0.73));
        float galDist = abs(dot(dir, galNormal));
        float galRibbon = exp(-galDist * galDist * 11.0);
        float galRift = 0.0;
        if (galRibbon > 0.04) {
            float galDust = fbm3(dir * 4.8 + vec3(2.3, -1.7, 4.1));
            galRift = smoothstep(0.30, 0.78, galDust);
            vec3 milkyColor = mix(vec3(0.0045, 0.0080, 0.0220), vec3(0.0175, 0.0250, 0.0560), galRift);
            skyColor += milkyColor * galRibbon * starFade * horizonExtinction * 0.95;
        }

        // Layer 1: sparse crisp hero stars (sized to avoid sub-pixel dropout at 1280x720)
        vec3 stars = starLayer(dir, 46.0, 0.952, 0.22, 1.55, uTime);
        // Layer 2: delicate fainter background starfield (slightly richer inside Milky Way core)
        float dustThreshold = mix(0.915, 0.855, galRibbon * galRift);
        stars += starLayer(dir + vec3(0.37, 0.19, 0.53), 86.0, dustThreshold, 0.21, 0.52, uTime * 0.7);

        skyColor += stars * starMask;
    }

    // 4. Stylized Sun Disc (anti-aliased voxel-friendly square with warm rim & layered corona)
    float sunVis = smoothstep(-0.10, 0.04, sunElev) * (1.0 - clamp(uOvercast, 0.0, 1.0) * 0.78);
    if (sunVis > 0.001 && sunDot > 0.25) {
        float sunAngle = acos(clamp(sunDot, -1.0, 1.0));
        vec3 sunRight, sunUp;
        buildBasis(sunDir, sunRight, sunUp);
        float sx = abs(dot(dir, sunRight));
        float sy = abs(dot(dir, sunUp));
        float boxDist = max(sx, sy);

        // Dual-layer corona: broad golden halo + crisp inner solar aureole
        float innerGlow = exp(-sunAngle * 14.0) * (0.48 + 0.30 * twilightAmt);
        float outerGlow = exp(-sunAngle * 4.2) * (0.18 + 0.26 * twilightAmt);
        vec3 glowTint = mix(uSunColor, uHorizonWarmColor, 0.35 + 0.45 * twilightAmt);
        skyColor += glowTint * (innerGlow + outerGlow) * sunVis;

        // Softly anti-aliased square disc with warm golden rim & luminous ivory core
        float discMask = (1.0 - smoothstep(0.036, 0.041, boxDist)) * smoothstep(0.97, 0.985, sunDot);
        if (discMask > 0.001) {
            float coreMix = 1.0 - smoothstep(0.012, 0.037, boxDist);
            vec3 sunRim = mix(uSunColor * 1.15, vec3(1.55, 0.78, 0.24), twilightAmt * 0.75);
            vec3 sunCore = mix(vec3(1.75, 1.68, 1.48), vec3(1.78, 1.28, 0.74), twilightAmt * 0.65);
            vec3 discColor = mix(sunRim, sunCore, coreMix);
            skyColor = mix(skyColor, discColor, discMask * sunVis);
        }
    }

    // 5. Stylized Moon Disc (anti-aliased square with subtle lunar maria & cool silvery halo)
    float moonVis = smoothstep(-0.08, 0.08, moonDir.y) * smoothstep(0.28, -0.02, sunElev) * (1.0 - clamp(uOvercast, 0.0, 1.0) * 0.78);
    if (moonVis > 0.001 && moonDot > 0.35) {
        float moonAngle = acos(clamp(moonDot, -1.0, 1.0));
        vec3 moonRight, moonUp;
        buildBasis(moonDir, moonRight, moonUp);
        float mxRaw = dot(dir, moonRight);
        float myRaw = dot(dir, moonUp);
        float mBoxDist = max(abs(mxRaw), abs(myRaw));

        float moonInnerHalo = exp(-moonAngle * 11.5) * 0.14;
        float moonOuterHalo = exp(-moonAngle * 3.8) * 0.045;
        skyColor += vec3(0.45, 0.60, 0.95) * (moonInnerHalo + moonOuterHalo) * moonVis;

        float moonDisc = (1.0 - smoothstep(0.034, 0.039, mBoxDist)) * smoothstep(0.975, 0.988, moonDot);
        if (moonDisc > 0.001) {
            // Subtle voxel-quantized lunar maria across a 7x7 grid on the moon face
            vec2 faceUV = clamp((vec2(mxRaw, myRaw) / 0.037) * 0.5 + 0.5, 0.0, 1.0);
            vec2 moonCell = floor(faceUV * 7.0);
            float maria = hash31(vec3(moonCell, 5.1));
            float craterShade = smoothstep(0.32, 0.78, maria);
            vec3 moonColor = mix(vec3(0.38, 0.44, 0.56), vec3(0.68, 0.74, 0.86), craterShade);
            skyColor = mix(skyColor, moonColor, moonDisc * moonVis);
        }
    }

    return skyColor;
}

void main() {
    vec3 dir = normalize(vWorldDir);
    vec3 sunDir = normalize(uSunDir);

    vec3 skyColor = (uStylizedSky == 1)
        ? renderM2StylizedSky(dir, sunDir)
        : renderM1Sky(dir, sunDir);

    // M2.2 Independent Procedural Analytical Clouds (layered over sky, sun, moon & stars)
    if (uCloudsEnabled == 1) {
        float sunElev = clamp(sunDir.y, -1.0, 1.0);
        float dayAmt = smoothstep(0.04, 0.38, sunElev);
        float twilightAmt = smoothstep(-0.22, 0.05, sunElev) * (1.0 - smoothstep(0.08, 0.38, sunElev));
        float nightAmt = 1.0 - smoothstep(-0.22, 0.02, sunElev);
        applyM2Clouds(skyColor, dir, sunDir, dayAmt, twilightAmt, nightAmt);
    }

    // Distant sheet-lightning sky flash (strictly zero when uLightningFlash == 0)
    if (uLightningFlash > 0.001) {
        skyColor += vec3(0.32, 0.42, 0.68) * (uLightningFlash * smoothstep(-0.05, 0.45, dir.y));
    }

    // Match chunk_fragment.glsl exposure + extended Reinhard tone mapping (W = 1.8) + gamma
    // so horizon fog blends seamlessly into the sky directly behind it.
    vec3 exposedSky = skyColor * uExposure;
    const float W = 1.8;
    vec3 toneMappedSky = (exposedSky * (vec3(1.0) + exposedSky / (W * W))) / (exposedSky + vec3(1.0));
    vec3 displaySky = pow(max(toneMappedSky, vec3(0.0)), vec3(1.0 / 2.2));
    fragColor = vec4(displaySky, 1.0);
}
