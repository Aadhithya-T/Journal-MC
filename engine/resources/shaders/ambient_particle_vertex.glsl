#version 330 core

// Static billboard quad vertices (6 vertices = 2 triangles)
layout (location = 0) in vec2 aQuadPos;
layout (location = 1) in vec2 aQuadUV;

// Per-instance attributes (divisor = 1)
layout (location = 2) in vec4 iPosSize;       // xyz = world position, w = world-space size
layout (location = 3) in vec4 iColorAlpha;    // rgb = linear HDR color, w = alpha
layout (location = 4) in vec3 iGlowShapeSpin; // x = glow boost [0..1], y = shape (0=mote, 1=leaf), z = spin radians

uniform mat4 uProjection;
uniform mat4 uView;
uniform float uTime;

out vec2 vUV;
out vec4 vColor;
out float vGlow;
out float vShape;
out float vFogDist;

void main() {
    vec2 local = aQuadPos;

    // Gentle rotational flutter for falling leaf flakes
    if (iGlowShapeSpin.y > 0.5) {
        float angle = iGlowShapeSpin.z + sin(uTime * 1.8 + iGlowShapeSpin.z * 2.0) * 0.35;
        float c = cos(angle);
        float s = sin(angle);
        local = vec2(local.x * c - local.y * s, local.x * s + local.y * c);
    }

    // Extract camera-facing billboard basis directly from view matrix (zero inverse)
    vec3 camRight = vec3(uView[0][0], uView[1][0], uView[2][0]);
    vec3 camUp    = vec3(uView[0][1], uView[1][1], uView[2][1]);

    vec3 worldPos = iPosSize.xyz + (camRight * local.x + camUp * local.y) * iPosSize.w;
    vec4 viewPos = uView * vec4(worldPos, 1.0);
    gl_Position = uProjection * viewPos;

    vUV = aQuadUV;
    vColor = iColorAlpha;
    vGlow = iGlowShapeSpin.x;
    vShape = iGlowShapeSpin.y;
    vFogDist = length(viewPos.xyz);
}
