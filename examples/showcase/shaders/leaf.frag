#version 460
#include <lumaris.glsl>
#include <lumaris_terrain.glsl>
#include "shaders/leaves.glsl"
// A falling leaf in the gbuffer, like a foliage block: the colour of the tree it fell from, a darker vein down the middle.
in vec3 normal;
in vec2 light;
in vec2 local;
flat in vec3 colour;
out vec4 outAlbedo;
out vec4 outNormal;
out vec4 outMaterial;

void main() {
    vec3 c = colour * (0.82 + 0.18 * smoothstep(0.0, 0.06, abs(local.x)));
    outAlbedo = vec4(c, 1.0);
    outNormal = vec4(gl_FrontFacing ? normal : -normal, 0.0);
    outMaterial = vec4(light, 1.0, float(block_foliage) / 65535.0);
}
