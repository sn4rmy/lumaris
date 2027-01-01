#ifndef AMBER_GBUFFER_GLSL
#define AMBER_GBUFFER_GLSL
#include "shaders/plants.glsl"
// What the terrain pass leaves for the others, in three images of 32 bits per pixel:
// gbuffer_albedo    rgb: the colour (sRGB-encoded), a: 0 where nothing was drawn, else the block's group (surfaceId)
// gbuffer_normal    rgb: the normal (packNormal), a: what it is, one of these four
// gbuffer_material  r: block light, g: light of the sky, b: ambient occlusion, a: 1 on blocks that hide the sky (hidesSky)
// flying: chips that move on their own; loose: chips that lie still and fallen leaves
const float SURFACE_TERRAIN = 0.0, SURFACE_FLYING = 1.0 / 3.0, SURFACE_LOOSE = 2.0 / 3.0, SURFACE_ENTITY = 1.0;

float packId(int blockId) {
    return float(blockId + 1) / 255.0;
}

// The id of the block's group, 0 for none; -1 where nothing was drawn.
int surfaceId(float a) {
    return int(a * 255.0 + 0.5) - 1;
}

// The distance is as the game's fog measures it. Farther away blocks fade into the sky, which has to be there then; behind nearer ones the
// sky pass leaves it out.
float hidesSky(float distance_) {
    return distance_ < frame.fogRange.x ? 1.0 : 0.0;
}

// Ten bits an axis. 0, 1 and -1 come back exactly: most faces look along an axis.
vec3 packNormal(vec3 n) {
    return (normalize(n) * 511.0 + 512.0) / 1023.0;
}

vec3 unpackNormal(vec3 c) {
    return normalize(round(c * 1023.0) - 512.0);
}

// Blocks that glow by themselves without a resource pack that says so.
bool isLamp(int id) {
    return id == block_emissive || id == block_azure;
}

// How far the sun shines into a crown or a tuft, in blocks: the leaves in front cast no shadow so near. Otherwise trees are black inside.
float throughLeaves(int id) {
    return id == block_leaves ? 0.6 : isPlant(id) ? 0.35 : 0.0;
}
#endif
