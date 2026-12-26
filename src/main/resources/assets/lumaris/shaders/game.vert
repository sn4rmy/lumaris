#version 460
#include <lumaris.glsl>
#include <lumaris_game.glsl>
out vec3 position;
out vec4 color;
out vec2 uv;
out vec2 light;
out vec3 normal;
flat out int particleId;
flat out int blockId;
void main() {
    GameVertex v = gameVertex();
    gl_Position = gameClipPosition(v.position);
    position = v.position;
    color = v.color * gameDraw.colorModulator;
    uv = v.uv;
    light = v.light;
    normal = v.normal;
    particleId = v.particleId;
    blockId = v.blockId;
}
