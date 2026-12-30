#version 460
#include <lumaris.glsl>
#include <lumaris_entity.glsl>
#include "shaders/common.glsl"
// Cracks on glass and ice darken what is behind them. The layer is linear, the game's doubling is not.

in vec2 uv;

out vec4 outColor;

void main() {
    vec4 cracks = texture(entityTexture, uv);
    if (cracks.a < entityAlphaCutout) {
        discard;
    }
    outColor = vec4(vec3(0.0), 1.0 - luminance(srgbToLinear(min(2.0 * cracks.rgb, vec3(1.0)))));
}
