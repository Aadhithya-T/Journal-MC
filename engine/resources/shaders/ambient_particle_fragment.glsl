#version 330 core

in vec2 vUV;
in vec4 vColor;
in float vGlow;
in float vShape;
in float vFogDist;

uniform vec3 uFogColor;
uniform float uFogStart;
uniform float uFogEnd;
uniform float uExposure;

out vec4 fragColor;

void main() {
    float mask;
    if (vShape > 0.5) {
        // Tapered stylized leaf flake silhouette (crisp yet softly anti-aliased)
        vec2 p = (vUV - 0.5) * vec2(2.2, 1.6);
        float dist = length(p) - 0.16 * abs(p.y);
        mask = 1.0 - smoothstep(0.58, 0.96, dist);
    } else {
        // Soft round mote (pollen, cave dust, desert dust, shore mist, firefly core)
        float d = length(vUV - 0.5) * 2.0;
        float core = pow(clamp(1.0 - d, 0.0, 1.0), 1.65);
        float halo = pow(clamp(1.0 - d, 0.0, 1.0), 3.0) * vGlow * 0.65;
        mask = clamp(core + halo, 0.0, 1.0);
    }

    float alpha = vColor.a * mask;
    if (alpha < 0.005) {
        discard;
    }

    vec3 linearRgb = vColor.rgb * (1.0 + vGlow * 1.45);

    // Distance fog matching chunk_fragment.glsl (softened slightly on glowing fireflies)
    float fogFactor = smoothstep(uFogStart, uFogEnd, vFogDist) * (1.0 - vGlow * 0.45);
    vec3 fogged = mix(linearRgb, uFogColor, clamp(fogFactor, 0.0, 1.0));

    // Match chunk_fragment.glsl exposure + extended Reinhard (W = 1.8) + sRGB gamma
    vec3 exposed = fogged * uExposure;
    const float W = 1.8;
    vec3 toneMapped = (exposed * (vec3(1.0) + exposed / (W * W))) / (exposed + vec3(1.0));
    vec3 displayColor = pow(max(toneMapped, vec3(0.0)), vec3(1.0 / 2.2));

    fragColor = vec4(displayColor, alpha);
}
