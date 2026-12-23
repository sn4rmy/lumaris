#version 460
#include <lumaris.glsl>
#include "shaders/common.glsl"

uniform sampler2D sceneColor; // linear colour from the taa pass

in vec2 uv;
out vec4 outColor;

// Keeps only the bright part of the image, with a soft knee around the threshold.
vec3 prefilter(vec3 c) {
    float brightness = max(c.r, max(c.g, c.b));
    float knee = bloom_threshold * 0.5;
    float soft = clamp(brightness - bloom_threshold + knee, 0.0, 2.0 * knee);
    soft = soft * soft / (4.0 * knee + 1e-4);
    float contribution = max(soft, brightness - bloom_threshold) / max(brightness, 1e-4);
    return c * contribution;
}

void main() {
    // the output is half resolution: average a 2x2 block of the full-resolution scene
    vec2 texel = 1.0 / vec2(textureSize(sceneColor, 0));
    vec3 c = texture(sceneColor, uv + texel * vec2(-0.5, -0.5)).rgb
           + texture(sceneColor, uv + texel * vec2( 0.5, -0.5)).rgb
           + texture(sceneColor, uv + texel * vec2(-0.5,  0.5)).rgb
           + texture(sceneColor, uv + texel * vec2( 0.5,  0.5)).rgb;
    outColor = vec4(prefilter(c * 0.25), 1.0);
}
