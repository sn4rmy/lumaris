#ifndef AMBER_WATER_GLSL
#define AMBER_WATER_GLSL
#include "shaders/atmosphere.glsl"
#include "shaders/view.glsl"

// The view from under water. Water takes the red out of light first and scatters the rest, so far things sink into its colour, and it gets
// darker and bluer with depth. Both the light of the sky and that of the sun fall off evenly with depth, and the water ends at a flat
// surface: the light gathered along a ray then has a closed form. What is the same for the whole frame is worked out by sky_now.comp.
// The sun shafts are the one part that needs samples: scattering.frag tells which share of the sunlight along a ray is really there.

const vec3 WATER_HUE = vec3(0.055, 0.290, 0.360);  // what it makes of white light, in the open sea
const float WATER_CLEAR = 2.2;   // how much of it (optical depth) lies in front of what the game's fog just hides
const float WATER_FAR = 96.0;    // where that is in the open sea, once the eye is used to the water
const float WATER_SURFACE = 0.4; // how much of the murk there is right under the surface, or the picture jumps on the way in and out
const float WATER_FULL = 4.0;    // and how deep down all of it
const float WATER_DARK = 0.026;  // optical depth per block of depth
const float WATER_SKY = 1.5, WATER_SUN = 0.75;  // how much of either it scatters
const float WATER_REACH = 400.0;

bool underWater() {
    return frame.cameraFluid == FLUID_WATER;
}

// The game's fog under water has a colour in every biome: how far it is from that of the open sea turns the pack's colour the same way.
vec3 waterHue() {
    vec3 game = frame.fogColor.rgb;
    float most = max(game.r, max(game.g, game.b));
    vec3 off = most > 0.004 ? game / most - vec3(0.1, 0.1, 1.0) : vec3(0.0);
    // brown water, as in swamps, is darker too
    return max(WATER_HUE + off * vec3(0.10, 0.20, 0.85), vec3(0.01)) * (1.0 - 0.45 * max(off.r, 0.0));
}

// Where the sunlight in the water comes from. A low sun still sends its beams down.
vec3 waterSunWay() {
    vec3 l = frame.shadowLightDirection.xyz;
    return normalize(vec3(l.x, max(l.y, 0.25), l.z));
}

#ifdef READS_NOW
float waterDepthAt(vec3 relative) {
    return max(airNow.water.a - relative.y, 0.0);
}

// How much of the sky a place under water sees, 0..1: the game's sky light loses a step with every block of water, and is gone after 15.
// Deeper down it says nothing any more, and what is over the camera has to do.
float waterOpen(float skyLight, float depth) {
    float open = min(skyLight + depth / 15.0, 1.0);
    return mix(open, airNow.waterSky.a, smoothstep(0.1, 0.0, skyLight) * smoothstep(12.0, 15.0, depth));
}

// What is left at a depth of the light of the sky, and of the sun.
vec3 skyThroughWater(float depth) {
    return exp(-depth * airNow.waterDark.rgb);
}
vec3 sunThroughWater(float depth) {
    return exp(-depth * airNow.waterSun.a * airNow.waterDark.rgb);
}

// Light scattered into a way of length `far`: the water takes `lost` per block of the way and `dark` per block of depth, and it goes up by
// `rise` per block. Times the light at its start.
vec3 waterGathers(vec3 lost, vec3 dark, float rise, float far) {
    vec3 x = (lost - dark * rise) * far;
    vec3 even = (1.0 - exp(-x)) / mix(x, vec3(1.0), lessThan(abs(x), vec3(1e-3)));
    return lost * far * mix(even, 1.0 - 0.5 * x, lessThan(abs(x), vec3(1e-3)));
}

// The light of the water along `dir` over `far` blocks, from a point at this depth. sunlit: how much of the sun is there (sunInAir).
vec3 waterLight(vec3 dir, float depth, float far, float sunlit) {
    float mu = dot(dir, waterSunWay());
    float phase = 0.65 + 0.35 * hgPhase(mu, 0.5);  // brightest around the sun
    vec3 dark = airNow.waterDark.rgb, down = dark * airNow.waterSun.a;
    return airNow.waterSky.rgb * exp(-depth * dark) * waterGathers(airNow.water.rgb, dark, dir.y, far)
         + airNow.waterSun.rgb * (phase * sunlit) * exp(-depth * down) * waterGathers(airNow.water.rgb, down, dir.y, far);
}

// How far the water goes on along `dir`, at most `far`.
float waterWay(vec3 dir, float far) {
    return min(dir.y > 1e-3 ? min(far, airNow.water.a / dir.y) : far, WATER_REACH);
}

// Towards the end of the render distance things melt into the water, as they do into the sky above it.
float waterFar(vec3 relative) {
    float edge = clamp((max(length(relative.xz), abs(relative.y)) - frame.fogRange.x) / max(frame.fogRange.y - frame.fogRange.x, 1e-3), 0.0, 1.0);
    return length(relative) / max(1.0 - edge, 1e-3);
}

// The water between the camera and what is `far` blocks away: the light it adds, and what it leaves of the light from there (left).
vec3 waterInFront(vec3 dir, float far, float sunlit, out vec3 left) {
    float way = waterWay(dir, far);
    left = exp(-way * airNow.water.rgb);
    return waterLight(dir, airNow.water.a, way, sunlit);
}

vec3 seenThroughWater(vec3 color, vec3 dir, float far, float sunlit) {
    vec3 left;
    vec3 light = waterInFront(dir, far, sunlit, left);
    return color * left + light;
}
#endif

// The waves gather the sunlight into beams: how much of it goes through a place of the surface, 1 on average. Waves of two to four blocks, whole
// ones on 1024 blocks and whole swings an hour, like those of waves.glsl.
float waterBeams(vec2 p) {
    p *= 6.2831853 / 1024.0;
    float t = frame.time * 6.2831853 / 3600.0;
    vec2 q = p + 6.2831853 / 1024.0 * vec2(1.3 * sin(p.y * 97.0 + t * 311.0), 1.3 * sin(p.x * 113.0 - t * 287.0));
    float a = sin(q.x * 269.0 + t * 263.0) + sin(q.y * 311.0 - t * 229.0) + sin((q.x - q.y) * 225.0 + t * 347.0);
    float b = sin(q.x * 631.0 - t * 401.0) + sin(q.y * 701.0 + t * 443.0) + sin((q.x + q.y) * 479.0 + t * 389.0);
    return (0.15 + 1.85 * exp(-1.3 * a * a)) * (0.5 + 1.1 * exp(-1.3 * b * b));
}
#endif
