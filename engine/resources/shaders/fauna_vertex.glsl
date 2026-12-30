#version 330 core

layout (location = 0) in vec3 aPos;
layout (location = 1) in vec3 aNormal;
layout (location = 2) in vec3 aColor;
layout (location = 3) in float aEmissive;
layout (location = 4) in float aSkyVis;
layout (location = 5) in float aAlpha;

uniform mat4 uProjection;
uniform mat4 uView;
uniform vec3 uCameraPos;
uniform int uIsShadowPass;

out vec3 vWorldPos;
out vec3 vNormal;
out vec3 vColor;
out float vEmissive;
out float vSkyVis;
out float vAlpha;
out float vFogDist;

void main() {
    gl_Position = uProjection * uView * vec4(aPos, 1.0);
    vWorldPos = aPos;
    vNormal = aNormal;
    vColor = aColor;
    vEmissive = aEmissive;
    vSkyVis = aSkyVis;
    vAlpha = aAlpha;
    vFogDist = length(aPos - uCameraPos);
}
