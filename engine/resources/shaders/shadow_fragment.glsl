#version 330 core

in vec2 vUV;
in vec2 vTileBase;

uniform sampler2D uAtlas;
uniform int uIsCutout;

void main() {
    // Opaque pass skips texture fetch entirely for fast depth-only rendering.
    // Cutout pass samples mip level 0 so distant leaf canopies keep crisp silhouette shadows.
    if (uIsCutout == 1) {
        vec4 texColor;
        if (vTileBase.x <= 0.00001 && vTileBase.y <= 0.00001) {
            texColor = textureLod(uAtlas, vUV, 0.0);
        } else {
            vec2 localUV = fract(vUV);
            const float eps = 0.5 / 512.0;
            const float tileSpan = (1.0 / 8.0) - 2.0 * eps;
            vec2 atlasUV = vTileBase + clamp(localUV, 0.0, 1.0) * tileSpan;
            texColor = textureLod(uAtlas, atlasUV, 0.0);
        }
        if (texColor.a < 0.5) {
            discard;
        }
    }
}
