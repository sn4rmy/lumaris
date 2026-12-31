#version 460
#include <lumaris.glsl>
#include <lumaris_terrain.glsl>
#include "shaders/gbuffer.glsl"
#include "shaders/maps.glsl"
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
#ifdef AMBER_MAPS
out uvec2 outSurface;
#endif

void main() {
#ifdef AMBER_MAPS
    outSurface = bareSurface(gl_FrontFacing ? normal : -normal);
#endif
    if (blockId < 0) {
        // like a foliage block: the colour of the tree it fell from, a darker vein down the middle
        outAlbedo = vec4(colour * (0.82 + 0.18 * smoothstep(0.0, 0.06, abs(local.x))), packId(block_foliage));
        outNormal = vec4(packNormal(gl_FrontFacing ? normal : -normal), SURFACE_LOOSE);
        outMaterial = vec4(light, 1.0, 0.0);
        return;
    }
    vec4 texel = terrainSampleAtlas(local);
    if (texel.a < 0.1) discard;
    outAlbedo = vec4(texel.rgb * colour, packId(blockId));  // the block's group: chips of glowstone glow
    outNormal = vec4(packNormal(normal), mix(SURFACE_LOOSE, SURFACE_FLYING, flying));
    outMaterial = vec4(light, 1.0, 0.0);
}
