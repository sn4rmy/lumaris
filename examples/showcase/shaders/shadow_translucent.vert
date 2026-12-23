#version 460
#include <lumaris.glsl>
#include <lumaris_terrain.glsl>
#include "shaders/common.glsl"

// Translucent layer of the shadow pass (stained glass, water, ice): same placement as the opaque layers.

out vec2 uv;
out vec3 tint;

void main() {
    TerrainVertex v = terrainVertex();
    gl_Position = terrainClipPosition(v.position);
    uv = v.uv;
    tint = v.tint;
    if (v.blockId == block_water) {
        // water casts no coloured shadow in this pack: outside the clip volume, it costs no rasterisation
        gl_Position = vec4(2.0, 2.0, 2.0, 1.0);
    }
}
