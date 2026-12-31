#version 460
#include <lumaris.glsl>
#include <lumaris_entity.glsl>
#include "shaders/maps.glsl"

out vec3 position;
out vec3 normal;
out vec4 color;
out vec2 uv;
out vec2 light;
flat out ivec2 overlay;
flat out int entityId;
#ifdef AMBER_MAPS
flat out vec4 tangent;
#endif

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
#ifdef AMBER_MAPS
    tangent = entityTangent();
#endif
}
