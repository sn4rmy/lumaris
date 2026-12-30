#version 460
#include <lumaris.glsl>
#include <lumaris_entity.glsl>
out vec3 position;
out vec3 normal;
out vec4 color;
out vec2 uv;
out vec2 light;
flat out ivec2 overlay;
flat out int entityId;
flat out int blockId;
void main() {
    EntityVertex v = entityVertex();
    gl_Position = entityClipPosition(v.position);
    position = v.position;
    normal = v.normal;
    color = v.color;
    uv = v.uv;
    light = v.light;
    overlay = v.overlay;
    entityId = v.entityId;
    blockId = v.blockId;
}
