#version 460
#include <lumaris.glsl>
#include <lumaris_terrain.glsl>
#include "shaders/common.glsl"
#include "shaders/sway.glsl"

out vec2 uv;
out vec3 tint;
out vec3 normal;
out vec2 light;
out float ao;
out float distance_;
flat out int blockId;

void main() {
    TerrainVertex v = terrainVertex();
    gl_Position = terrainClipPosition(swayed(v));
    uv = v.uv;
    tint = v.tint;
    normal = v.normal;
    light = v.light;
    ao = clamp(v.shade / gameFaceShade(v.normal), 0.0, 1.0);
    blockId = v.blockId;
    distance_ = max(length(v.position.xz), abs(v.position.y));
}
