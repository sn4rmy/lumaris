#version 460
#include <lumaris.glsl>
#include <lumaris_terrain.glsl>
#include "shaders/rain_drops.glsl"
// A splash: a quad standing on the ground, turned towards the camera. A falling drop: a thin streak.
layout(std430) readonly buffer rain_list { RainDrop rainDrops[]; };
out vec2 local;  // x -1..1, y 0..1
out vec3 position;
flat out vec4 look;
flat out float seed;

void main() {
    const vec2 corners[6] = vec2[](vec2(-1, 0), vec2(1, 0), vec2(-1, 1), vec2(-1, 1), vec2(1, 0), vec2(1, 1));
    RainDrop drop = rainDrops[gl_InstanceIndex];
    local = corners[gl_VertexIndex];
    look = drop.look;
    seed = drop.at.w;
    vec3 right = frame.viewMatrixInverse[0].xyz;
    vec3 up = vec3(0.0, 1.0, 0.0);
    float height = -look.x;
    if (look.x >= 0.0) {
        up = normalize(up + 0.8 * frame.viewMatrixInverse[1].xyz);  // still something to see from above
        height = 1.3 * look.y;
    }
    // never thinner than a pixel or so, or it flickers
    float width = max(look.y, 0.0011 * length(drop.at.xyz));
    position = drop.at.xyz + right * (local.x * width) + up * (local.y * height + 0.01);
    gl_Position = terrainClipPosition(position);
}
