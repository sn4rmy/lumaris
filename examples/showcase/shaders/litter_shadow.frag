#version 460
#include <lumaris.glsl>
#include <lumaris_terrain.glsl>
// Shadows of leaves and chips (litter.glsl): depth only, without the holes in the texture of a chip of glass.
in vec2 local;
flat in int blockId;

void main() {
    if (blockId >= 0 && textureLod(terrainAtlas, local, 0.0).a < 0.1) discard;
}
