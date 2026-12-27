#version 330 core

in vec3 vWorldPos;
in vec2 vUV;
in vec3 vColor;
in vec3 vNormal;

uniform sampler2D uTexture;
uniform vec3 uSunDir;
uniform vec3 uDirectLightColor;
uniform vec3 uSkyAmbientColor;
uniform vec3 uGroundAmbientColor;
uniform float uExposure;

out vec4 fragColor;

void main() {
    vec4 texColor = texture(uTexture, vUV);
    if (texColor.a < 0.1) discard;

    vec3 normal = normalize(vNormal);

    // Soft Half-Lambert wrap matching chunk_fragment.glsl
    float rawNdotL = clamp(dot(normal, normalize(uSunDir)), 0.0, 1.0);
    float halfNdotL = dot(normal, normalize(uSunDir)) * 0.5 + 0.5;
    float NdotL = mix(rawNdotL, halfNdotL * halfNdotL, 0.50);

    // Hemispherical ambient light (Sky vs Ground)
    float hemi = clamp(normal.y * 0.5 + 0.5, 0.0, 1.0);
    vec3 ambient = mix(uGroundAmbientColor, uSkyAmbientColor, hemi);

    vec3 totalLight = uDirectLightColor * NdotL + ambient;
    vec3 linearRadiance = texColor.rgb * totalLight;

    // Match chunk_fragment.glsl exposure + extended Reinhard (W = 1.8) + sRGB gamma
    vec3 exposed = linearRadiance * uExposure;
    const float W = 1.8;
    vec3 toneMapped = (exposed * (vec3(1.0) + exposed / (W * W))) / (exposed + vec3(1.0));
    vec3 displayColor = pow(max(toneMapped, vec3(0.0)), vec3(1.0 / 2.2));

    fragColor = vec4(displayColor, 1.0);
}
