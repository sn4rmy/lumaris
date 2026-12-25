#version 460
#include <lumaris.glsl>
#include <lumaris_entity.glsl>
// Models in the shadow map: no colour, and in the alpha of shadow_color the mark that this is one (0), for shadows by rays: the scene of the
// rays has no entities, their shadows come from here.
in vec2 uv;
in vec4 color;

out vec4 shadowColorOut;

void main() {
    if ((texture(entityTexture, uv) * color).a < entityAlphaCutout) discard;
    shadowColorOut = vec4(1.0, 1.0, 1.0, 0.0);
}
