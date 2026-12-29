#version 330 core

// Static centered quad vertices (6 vertices = 2 triangles)
layout (location = 0) in vec2 aQuadPos;
layout (location = 1) in vec2 aQuadUV;

// Per-instance attributes (divisor = 1, 11 floats = 44 bytes/instance)
layout (location = 2) in vec4 iPosWidth;       // xyz = world position, w = width / flake size
layout (location = 3) in vec4 iVelLen;         // xyz = 3D velocity vector, w = streak length (0 = camera-facing snow)
layout (location = 4) in vec3 iAlphaKindPhase; // x = alpha, y = kind (0=rain, 1=sleet, 2=snow), z = random phase

uniform mat4 uProjection;
uniform mat4 uView;
uniform vec3 uCameraPos;
uniform float uTime;

out vec2 vUV;
out float vAlpha;
out float vKind;
out float vFogDist;
out float vCamDist;

void main() {
    vec3 center = iPosWidth.xyz;
    float width = iPosWidth.w;
    float streakLen = iVelLen.w;
    float phase = iAlphaKindPhase.z;

    vec3 toCam = uCameraPos - center;
    float camDist = length(toCam);
    vec3 worldPos;

    if (streakLen <= 0.001) {
        // Snow: stable camera-facing billboard from orthonormal view matrix rows
        // (rotation/flutter depend solely on uTime + phase — zero camera-induced discontinuities).
        float angle = phase + uTime * 0.85 + sin(uTime * 1.45 + phase * 1.7) * 0.35;
        float ca = cos(angle);
        float sa = sin(angle);
        float tumbleX = 0.78 + 0.22 * cos(uTime * 1.9 + phase * 2.3);
        vec2 local = vec2(aQuadPos.x * tumbleX, aQuadPos.y);
        vec2 rot = vec2(local.x * ca - local.y * sa, local.x * sa + local.y * ca) * width;

        vec3 camRight = vec3(uView[0][0], uView[1][0], uView[2][0]);
        vec3 camUp    = vec3(uView[0][1], uView[1][1], uView[2][1]);
        worldPos = center + camRight * rot.x + camUp * rot.y;
    } else {
        // Rain / Sleet: velocity-aligned axial billboard with mathematically robust collinear fallback.
        vec3 axis = iVelLen.xyz;
        float axisLen = length(axis);
        axis = (axisLen > 1e-4) ? (axis / axisLen) : vec3(0.0, -1.0, 0.0);

        vec3 viewDir = (camDist > 1e-4) ? (toCam / camDist) : vec3(0.0, 0.0, 1.0);
        vec3 sideRaw = cross(axis, viewDir);
        float sideLen = length(sideRaw);
        if (sideLen < 1e-3) {
            // Camera looking nearly parallel to velocity: pick guaranteed non-collinear reference axis.
            vec3 refAxis = (abs(axis.x) < 0.9) ? vec3(1.0, 0.0, 0.0) : vec3(0.0, 0.0, 1.0);
            sideRaw = cross(axis, refAxis);
            sideLen = length(sideRaw);
        }
        vec3 side = sideRaw / max(sideLen, 1e-5);

        worldPos = center + side * (aQuadPos.x * width) + axis * (aQuadPos.y * streakLen);
    }

    vec4 viewPos = uView * vec4(worldPos, 1.0);
    gl_Position = uProjection * viewPos;

    vUV = aQuadUV;
    vAlpha = iAlphaKindPhase.x;
    vKind = iAlphaKindPhase.y;
    vFogDist = length(viewPos.xyz);
    vCamDist = camDist;
}
