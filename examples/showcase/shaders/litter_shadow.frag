#version 460
#include <lumaris.glsl>
#include <lumaris_terrain.glsl>
// Shadows of leaves and chips (litter.glsl), without the holes in the texture of a chip of glass. Marked like models (shadow_entity.frag).
in vec2 local;
flat in int blockId;

out vec4 shadowColorOut;

void main() {
    if (blockId >= 0 && textureLod(terrainAtlas, local, 0.0).a < 0.1) discard;
    shadowColorOut = vec4(1.0, 1.0, 1.0, 0.0);
}
