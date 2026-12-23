#version 460
#include <lumaris.glsl>
#include <lumaris_terrain.glsl>

out vec2 uv;
out vec3 tint;
out vec3 normal;
out vec2 light;
out float ao;
flat out int blockId;

// The game darkens faces by direction (up 1.0, down 0.5, north/south 0.8, east/west 0.6) and multiplies ambient occlusion in.
// Lighting is done in the lighting pass here, so divide the directional part back out and keep only the occlusion.
float gameFaceShade(vec3 n) {
    if (n.y > 0.5) return 1.0;
    if (n.y < -0.5) return 0.5;
    return abs(n.z) > abs(n.x) ? 0.8 : 0.6;
}

void main() {
    TerrainVertex v = terrainVertex();
    gl_Position = terrainClipPosition(v.position);
    uv = v.uv;
    tint = v.tint;
    normal = v.normal;
    light = v.light;
    ao = clamp(v.shade / gameFaceShade(v.normal), 0.0, 1.0);
    blockId = v.blockId;
}
