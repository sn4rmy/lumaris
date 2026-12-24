#version 460
#include <lumaris.glsl>
#include <lumaris_terrain.glsl>
// Falling leaves and chips of blocks in the gbuffer (litter.glsl).
in vec3 normal;
in vec2 light;
in vec2 local;
flat in vec3 colour;
flat in int blockId;
flat in float flying;
out vec4 outAlbedo;
out vec4 outNormal;
out vec4 outMaterial;

void main() {
    if (blockId < 0) {
        // like a foliage block: the colour of the tree it fell from, a darker vein down the middle
        outAlbedo = vec4(colour * (0.82 + 0.18 * smoothstep(0.0, 0.06, abs(local.x))), 1.0);
        outNormal = vec4(gl_FrontFacing ? normal : -normal, 0.0);
        outMaterial = vec4(light, 1.0, float(block_foliage) / 65535.0);
        return;
    }
    vec4 texel = terrainSampleAtlas(local);
    if (texel.a < 0.1) discard;
    outAlbedo = vec4(texel.rgb * colour, 1.0);
    // 0.25 tells the upscaler that it moves on its own (upscale_input.frag)
    outNormal = vec4(normalize(normal), 0.25 * flying);
    // the block's group: chips of glowstone glow
    outMaterial = vec4(light, 1.0, float(blockId) / 65535.0);
}
