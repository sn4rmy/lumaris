#version 460
#define AMBER_WATER
#include <lumaris.glsl>
#include <lumaris_terrain.glsl>
#include "shaders/translucent.glsl"

in vec2 uv;
in vec3 tint;
in vec3 normal;
in vec2 light;
in vec3 position;
flat in int blockId;

void main() {
    vec4 albedo = terrainSampleAtlas(uv);
    if (albedo.a < terrainAlphaCutout || hidden()) {
        discard;
    }
    vec3 n = normalize(normal);
    vec3 base = srgbToLinear(albedo.rgb * tint);
    // back faces are culled, so a surface facing down is seen from below: the camera is in the water (the game draws the top of
    // water twice, facing up and facing down)
    outMask = vec4(0.0, blockId == block_water ? 0.25 : 0.0, 0.0, 0.0);
    if (blockId == block_water) {
        outColor = waterOutput(shadeWater(base, n, position, light, n.y < -0.5));
    } else if (block_reflections && blockId == block_ice) {
        outColor = shadeIce(base, albedo.a, n, position, light);
    } else if (blockId == block_nether_portal) {
        // shines by itself, the bright threads of its texture most
        vec3 own = vec3(1.0 + 9.0 * luminance(base));
        outColor = shadeTranslucent(base, albedo.a, n, position, light, airyLight(position, n, light.y, true) + own);
    } else {
        outColor = shadeTranslucent(base, albedo.a, n, position, light);
    }
}
