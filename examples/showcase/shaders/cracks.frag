#version 460
#include <lumaris_entity.glsl>
// Goes over the colour of the block as in the game, twice the product of both, before the block is lit.

in vec2 uv;

out vec4 outAlbedo;

void main() {
    outAlbedo = texture(entityTexture, uv);
    if (outAlbedo.a < entityAlphaCutout) {
        discard;
    }
}
