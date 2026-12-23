#version 460
#include <lumaris.glsl>
// The weather over the 2048 x 2048 blocks the cloud field repeats over, one texel per 4 x 4 blocks (cloud_field.glsl):
//   r: coverage, how much of the column the clouds fill;
//   g: type, how tall and how round they grow: 0 thin flat stratus, 0.5 stratocumulus, 1 cumulus towers;
//   b: thunderstorm cells, cumulonimbus that reach the top of the layer and spread there into an anvil;
//   a: rain falling from the column, which darkens the base.
// Regions of fair cumulus, flatter decks and clear sky alternate over a few hundred blocks; rain fills the sky with a low deck, and
// a thunderstorm builds towers inside it.
uniform sampler3D field;
in vec2 uv;
out vec4 weather_map;

float soft(vec2 p, float z) {
    return textureLod(field, vec3(p, z), 0.0).a;
}

void main() {
    float rain = cloud_weather == cloud_weather_auto ? frame.rain : float(cloud_weather != cloud_weather_fair);
    float storm = cloud_weather == cloud_weather_auto ? frame.thunder : float(cloud_weather == cloud_weather_storm);
    vec2 warp = vec2(soft(uv, 0.11), soft(uv, 0.61)) - 0.5;
    float large = soft(uv + 0.35 * warp, 0.29);         // regions of about 500 blocks
    float medium = soft(uv * 2.0 + 0.6 * warp, 0.83);   // and of 250
    float band = 0.5 + 0.5 * sin(6.283185 * (uv.x + uv.y + 0.9 * warp.x));
    float front = smoothstep(0.55, 0.9, 0.6 * band + 0.4 * large);
    float clear = smoothstep(0.30, 0.62, 0.7 * large + 0.3 * medium);
    float cover = clamp(0.16 + 0.50 * clear + 0.22 * front + 0.24 * (medium - 0.5), 0.0, 1.0);
    float type = clamp(0.55 + 0.9 * (soft(uv * 2.0 - 0.4 * warp, 0.47) - 0.5) + 0.25 * front, 0.15, 1.0);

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
