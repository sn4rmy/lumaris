#ifndef AMBER_LAMP_IMAGES_GLSL
#define AMBER_LAMP_IMAGES_GLSL
// What lamp_rays, lamp_resolve, lamp_filter and the lighting pass agree on: what the numbers in the images between them mean, and which
// pixels their texels stand for.

// lamp_rays, rgb: a channel no lamp gives the surface any light in. Answers lie around 0..1, corrected ones a little outside.
const float NO_LAMP = -8.0;
// lamp_rays, a: this pixel asked nothing in this frame. Otherwise it is the number of answers to average.
const float DID_NOT_ASK = -1.0;

bvec3 noLamp(vec3 answer) {
    return lessThan(answer, vec3(0.5 * NO_LAMP));
}

// lamp_sum, a: how much of the game's light the lamps explain (0..1) and how often the pixel asks (0..4, turnOf in lamp_rays), in one number.
float packExplained(float explained, float level) {
    return explained + 2.0 * level;
}

float explainedOf(float a) {
    return mod(a, 2.0);
}

float levelOf(float a) {
    return floor(a * 0.5);
}

// The pixel a texel stands for: one of its 2x2, not their middle.
ivec2 pixelOfTexel(ivec2 texel) {
    return min(texel * lamp_shadow_step + lamp_shadow_step / 2, ivec2(frame.screenSize.xy) - 1);
}

// The way back, between the texels: a still camera has to find exactly the same texel again.
vec2 texelOfPixel(vec2 pixel) {
    return (pixel - float(lamp_shadow_step / 2)) / float(lamp_shadow_step);
}

// How much each of the four texels around such a place counts. corner: 0 or 1, f: how far it is from the first to the last.
float cornerWeight(ivec2 corner, vec2 f) {
    return (corner.x == 1 ? f.x : 1.0 - f.x) * (corner.y == 1 ? f.y : 1.0 - f.y);
}
#endif
