#version 460
#include <lumaris.glsl>
#include "shaders/common.glsl"

uniform sampler2D sceneColor; // linear colour from the taa pass

in vec2 uv;
out vec4 outColor;

void main() {
    // the output is half resolution: average a 2x2 block of the full-resolution scene
    vec2 texel = 1.0 / vec2(textureSize(sceneColor, 0));
    vec3 c = texture(sceneColor, uv + texel * vec2(-0.5, -0.5)).rgb
           + texture(sceneColor, uv + texel * vec2( 0.5, -0.5)).rgb
           + texture(sceneColor, uv + texel * vec2(-0.5,  0.5)).rgb
           + texture(sceneColor, uv + texel * vec2( 0.5,  0.5)).rgb;
    outColor = vec4(brightPart(c * 0.25), 1.0);
}
