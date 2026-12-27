#version 330 core

layout(location = 0) in vec3 aPos;
layout(location = 1) in vec4 aUV;
layout(location = 2) in vec3 aColor;
layout(location = 3) in vec3 aNormal;

uniform mat4 uLightSpaceMatrix;
uniform float uTime;
uniform int uIsFoliage;
uniform int uM5FoliageEnabled;
uniform float uWindStrength;

out vec2 vUV;
out vec2 vTileBase;

void main() {
    vec3 worldPos = aPos;

    // Must match chunk_vertex.glsl M5 wind displacement verbatim so foliage shadows stay locked.
    if (uIsFoliage == 1 && uM5FoliageEnabled == 1 && uWindStrength > 0.001) {
        float foliageType = aColor.g;
        float weight = aColor.b;
        if (weight > 0.001) {
            const vec2 windDir = vec2(0.860, 0.510);
            const vec2 crossDir = vec2(-0.510, 0.860);

            float gustWave = 0.5 + 0.5 * sin(dot(aPos.xz, vec2(0.055, 0.038)) - uTime * 0.58);
            float globalWind = (0.68 + 0.32 * sin(uTime * 0.37) + 0.42 * gustWave * gustWave) * uWindStrength;

            float phase = dot(aPos, vec3(0.73, 0.41, 0.59));
            float swayPrimary = sin(uTime * 1.45 + phase);
            float swayFlutter = sin(uTime * 2.85 + phase * 1.7 + aPos.x * 0.43 - aPos.z * 0.37);

            float amp;
            float leanBias;
            if (foliageType >= 0.95) {
                amp = 0.088;
                leanBias = 0.032;
            } else if (foliageType >= 0.82) {
                amp = 0.052;
                leanBias = 0.018;
            } else if (foliageType >= 0.65) {
                amp = 0.042;
                leanBias = 0.012;
            } else if (foliageType >= 0.45) {
                amp = 0.032;
                leanBias = 0.009;
            } else if (foliageType >= 0.25) {
                amp = 0.024;
                leanBias = 0.007;
            } else {
                amp = 0.018;
                leanBias = 0.005;
            }

            float along = (leanBias + swayPrimary * amp * 0.68 + swayFlutter * amp * 0.32) * globalWind * weight;
            float across = swayFlutter * amp * 0.28 * globalWind * weight;

            worldPos.xz += windDir * along + crossDir * across;

            if (foliageType >= 0.82) {
                worldPos.y -= min(0.035, abs(along) * 0.22) * weight;
            } else {
                worldPos.y += sin(uTime * 1.95 + phase * 1.3) * (amp * 0.16) * globalWind * weight;
            }
        }
    }

    vUV = aUV.xy;
    vTileBase = aUV.zw;
    gl_Position = uLightSpaceMatrix * vec4(worldPos, 1.0);
}
