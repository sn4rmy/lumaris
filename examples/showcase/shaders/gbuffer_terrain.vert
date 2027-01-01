#version 460
#include <lumaris.glsl>
#include <lumaris_terrain.glsl>
#include "shaders/common.glsl"
#include "shaders/sway.glsl"
#include "shaders/plants.glsl"
#include "shaders/maps.glsl"

out vec2 uv;
out vec3 tint;
out vec3 normal;
out vec2 light;
out float ao;
out float distance_;
flat out int blockId;
#ifdef AMBER_MAPS
flat out vec4 tangent;
flat out vec4 piece;  // the face's piece of the atlas: its corner and its size
out vec3 position;
out float whole;      // 1 all over a face that is a whole side of a block
#endif

const float FAR_PLANT = 0.72;  // in sRGB, half the light

void main() {
    TerrainVertex v = terrainVertex();
    gl_Position = terrainClipPosition(swayed(v));
    uv = v.uv;
    tint = v.tint;
#ifdef LUMARIS_FAR
    // out there a flower or a tuft of grass is a box that covers its whole block, in the colour of its petals, and meadows were full of bright spots
    if (isPlant(v.blockId) && v.normal.y > 0.5) tint *= FAR_PLANT;
#endif
    normal = v.normal;
    light = v.light;
    ao = clamp(v.shade / gameFaceShade(v.normal), 0.0, 1.0);
    blockId = v.blockId;
    distance_ = max(length(v.position.xz), abs(v.position.y));
#ifdef AMBER_MAPS
    position = v.position;
    tangent = terrainTangent();
    vec2 half_ = abs(v.uv - v.midUv);
    piece = vec4(v.midUv - half_, 2.0 * half_);
    vec3 out_ = v.position - terrainBlockCenter();
    vec2 far = abs(vec2(dot(out_, tangent.xyz), dot(out_, cross(tangent.xyz, v.normal))));
    whole = all(lessThan(abs(far - 0.5), vec2(0.01))) ? 1.0 : 0.0;
#endif
}
