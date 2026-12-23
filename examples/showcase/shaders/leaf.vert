#version 460
#include <lumaris.glsl>
#include <lumaris_terrain.glsl>
#include "shaders/leaves.glsl"
// One falling leaf per instance, a small rhombus (two triangles) turned by its yaw and tilt. Also the shadow pass's leaves.
layout(std430) readonly buffer leaf_list { LeafInstance leafInstances[]; };
out vec3 normal;
out vec2 light;
out vec2 local;
flat out vec3 colour;

void main() {
    const vec2 corners[6] = vec2[](vec2(0.0, 1.0), vec2(-0.42, 0.1), vec2(0.42, 0.1), vec2(0.42, 0.1), vec2(-0.42, 0.1), vec2(0.0, -0.75));
    LeafInstance leaf = leafInstances[gl_InstanceIndex];
    vec2 c = corners[gl_VertexIndex];
    float yaw = leaf.shape.x;
    float tilt = leaf.shape.y;
    vec3 across = vec3(cos(yaw), 0.0, sin(yaw));
    vec3 along = vec3(-sin(yaw) * cos(tilt), sin(tilt), cos(yaw) * cos(tilt));
    vec3 position = leaf.position.xyz + (across * c.x + along * c.y) * leaf.shape.z;
    normal = normalize(cross(across, along));
    light = vec2(0.0, leaf.position.w);
    local = c;
    colour = leafColour(leaf.colour);
    gl_Position = leaf.shape.z > 0.0 ? terrainClipPosition(position) : vec4(2.0, 2.0, 2.0, 1.0);
}
