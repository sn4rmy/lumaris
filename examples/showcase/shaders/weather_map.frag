#version 460
#include <lumaris.glsl>
#define CLOUD_LAYER_ONLY
#include "shaders/cloud_field.glsl"
// The weather over the 4096 x 4096 blocks the cloud field repeats over, one texel per 8 x 8 blocks (cloud_field.glsl):
//   r: coverage, how much of the column the clouds fill;
//   g: type, how tall and how round they grow: 0 thin flat stratus, 0.5 stratocumulus, 1 cumulus towers;
//   b: thunderstorm cells, cumulonimbus that reach the top of the layer and spread there into an anvil;
//   a: rain falling from the column, which darkens the base.
// Big heaps of fair cumulus with clear sky between them, more in some regions and fewer in others; rain fills the sky with a low deck, and
// a thunderstorm builds towers inside it.
uniform sampler3D field;
in vec2 uv;
out vec4 weather_map;

float soft(vec2 p, float z) {
    return textureLod(field, vec3(p, z), 0.0).a;
}

void main() {
    float rain = cloudRain();
    float storm = cloudStorm();
    vec2 warp = vec2(soft(uv, 0.11), soft(uv, 0.61)) - 0.5;
    float large = soft(uv + 0.35 * warp, 0.29);         // regions of about 1000 blocks
    float medium = soft(uv * 2.0 + 0.6 * warp, 0.83);   // and of 500
    // separate heaps with clear sky between them, about 500 blocks from one to the next, small puffs around them; in some regions more of
    // both, in others fewer
    vec2 at = uv + 0.10 * warp;
    float room = smoothstep(0.32, 0.66, 0.75 * large + 0.25 * medium) - 0.5;
    float heap = smoothstep(0.58, 0.98, textureLod(field, vec3(at, 0.37), 0.0).g + 0.5 * room);
    float puff = smoothstep(0.55, 0.95, textureLod(field, vec3(at * 2.0 + 0.3, 0.71), 0.0).g + 0.25 * room);
    float cover = max(0.95 * heap, 0.62 * puff);
    // a heap is tallest in its middle
    float type = clamp(mix(0.42, 1.0, heap) + 0.35 * (medium - 0.5), 0.2, 1.0);

    // rain: a low deck over nearly all of the sky, flat and grey
    cover = mix(cover, 0.80 + 0.18 * medium, rain);
    type = mix(type, 0.32 + 0.25 * medium, rain);
    // thunderstorms: cells of towering cumulonimbus inside the deck
    float cells = smoothstep(0.50, 0.70, 0.65 * medium + 0.35 * large) * storm;
    cover = mix(cover, 1.0, cells);
    type = mix(type, 1.0, cells);
    float wet = rain * (0.55 + 0.45 * smoothstep(0.4, 0.9, cover)) * (0.6 + 0.4 * cells);
    weather_map = vec4(cover, type, cells, wet);
}
