#version 460
#include <lumaris.glsl>

uniform sampler2D lit;
uniform sampler2D layer;        // water and glass, colour times alpha
uniform sampler2D scene_color;  // what the game drew over our world

#include "shaders/lib.glsl"

out vec4 picture;

void main() {
    ivec2 pixel = ivec2(gl_FragCoord.xy);
    vec4 over = texelFetch(layer, pixel, 0);
    vec3 color = toSrgb(texelFetch(lit, pixel, 0).rgb * (1.0 - over.a) + over.rgb);

    vec4 game = texelFetch(scene_color, pixel, 0);
    picture = vec4(color * (1.0 - game.a) + game.rgb, 1.0);
}
