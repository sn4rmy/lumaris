#version 460
#include <lumaris.glsl>
#include <lumaris_terrain.glsl>
#include "shaders/common.glsl"
#include "shaders/sway.glsl"
// What the shadow map needs of the terrain, with plants where the wind has them.

out vec2 uv;

void main() {
    TerrainVertex v = terrainVertex();
    gl_Position = terrainClipPosition(swayed(v));
    uv = v.uv;
}
