#version 460
#include <lumaris.glsl>
#include <lumaris_entity.glsl>
#include "shaders/sway.glsl"
// The cracks of a block being broken, also of leaves in the wind.

out vec2 uv;

void main() {
    EntityVertex v = entityVertex();
    uv = v.uv;
    vec3 p = v.position;
    if (waving_plants && sways(v.blockId)) {
        p += sway(v.blockId, p, clamp(p.y - entityBlockCenter().y + 0.5, 0.0, 1.0), entityFaceNormal(), v.light.y, frame.time);
        p *= 0.998;  // the light of the block's corners differs a little, and the wind with it: stay in front of the leaves
    }
    gl_Position = entityClipPosition(p);
}
