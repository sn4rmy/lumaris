#version 460
#include <lumaris.glsl>
#include <lumaris_terrain.glsl>
in vec2 uv;
void main() {
    if (terrainAlphaCutout > 0.0 && textureLod(terrainAtlas, uv, 0.0).a < terrainAlphaCutout) {
        discard;
    }
}
