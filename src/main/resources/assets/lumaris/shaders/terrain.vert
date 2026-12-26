#version 460
#include <lumaris.glsl>
#include <lumaris_terrain.glsl>
out vec3 position;
out vec3 normal;
out vec3 tint;
out float shade;
out vec2 uv;
out vec2 midUv;
out vec2 light;
flat out int blockId;
out float visibility;
void main() {
    TerrainVertex v = terrainVertex();
    gl_Position = terrainClipPosition(v.position);
    position = v.position;
    normal = v.normal;
    tint = v.tint;
    shade = v.shade;
    uv = v.uv;
    midUv = v.midUv;
    light = v.light;
    blockId = v.blockId;
    visibility = v.visibility;
}
