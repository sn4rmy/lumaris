#version 460
#include <lumaris.glsl>
#include "shaders/gloss.glsl"
// One of the squares that gloss_tiles found.
layout(std430) readonly buffer gloss_tiles { uint vertexCount; uint tileCount; uint tiles[]; };

void main() {
    const vec2 corners[] = vec2[](vec2(0, 0), vec2(1, 0), vec2(0, 1), vec2(0, 1), vec2(1, 0), vec2(1, 1));
    uint tile = tiles[gl_InstanceIndex];
    vec2 pixel = (vec2(tile & 0xffffu, tile >> 16) + corners[gl_VertexIndex]) * float(GLOSS_TILE);
    gl_Position = vec4(pixel * frame.screenSize.zw * 2.0 - 1.0, 0.0, 1.0);
}
