#version 460
#include <lumaris.glsl>
#include <lumaris_entity.glsl>
in vec4 color;
in vec2 uv;
void main() {
    if (entityAlphaCutout > 0.0 && textureLod(entityTexture, uv, 0.0).a * color.a < entityAlphaCutout) {
        discard;
    }
}
