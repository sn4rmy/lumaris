#version 460
#include <lumaris.glsl>
#define READS_NOW
#include "shaders/water.glsl"
#define CLOUD_LAYER_ONLY
#include "shaders/cloud_field.glsl"
#include "shaders/lightning.glsl"
// Added to the translucent layer like the embers (fireflies.frag).
uniform sampler2D translucent_depth;
uniform sampler2D hand_depth;
uniform sampler2D cloudLayer;
uniform sampler2D cloudRange;
in vec3 place;
in vec2 across;
flat in float pieceLong;
flat in vec4 thick;
flat in float shine;
flat in vec2 ends;
out vec4 light;
out vec4 mask;

const vec3 CORE = vec3(8.0, 9.0, 11.0), GLOW_COLOUR = vec3(0.45, 0.58, 1.0);

// The light of a piece of the line around a point, spread `r` blocks wide: exp(-x^2) from every point of it, added up. Pieces that follow each
// other so make one line, with neither gaps nor knots.
float lineLight(float r) {
    vec2 y = vec2(across.y, across.y - pieceLong) * (1.2 / r);
    vec2 sum = tanh(y * (1.0 + 0.12 * y * y));  // close to the error function
    return exp(-across.x * across.x / (r * r)) * 0.5 * (sum.x - sum.y);
}

void main() {
    ivec2 p = ivec2(gl_FragCoord.xy);
    float behind = texelFetch(translucent_depth, p, 0).r;
    if (texelFetch(hand_depth, p, 0).r > 0.0 || gl_FragCoord.z < behind) discard;
    float core = thick.z > 0.0 ? thick.z * lineLight(thick.x) : 0.0;
    float glow = thick.w * lineLight(thick.y);
    if (thick.z == 0.0) {
        glow = 0.022 * lineLight(thick.x) + 0.009 * lineLight(thick.y);
        // the air it shines in does not end at the ground
        if (behind > 0.0) {
            vec2 st = (gl_FragCoord.xy - frame.jitter.xy) * frame.screenSize.zw;
            glow *= smoothstep(0.0, 2.0 * thick.x, length(pointAt(st, behind)) - length(place));
        }
    }
    vec3 c = CORE * core + GLOW_COLOUR * (12.0 * glow);

    // into the cloud it comes from, behind the clouds and the haze in front of it
    float left = shine * (1.0 - smoothstep(ends.x, ends.y, place.y)) * hazeTransmittance(place, 1.0);
    if (cloud_quality != cloud_quality_off) {
        vec2 st = gl_FragCoord.xy * frame.screenSize.zw;
        float first = nearestCloud(textureGather(cloudRange, st, 0)), mean = nearestCloud(textureGather(cloudRange, st, 1));
        if (mean > 0.0) left *= 1.0 - textureLod(cloudLayer, st, 0.0).a * smoothstep(first, max(mean, first + 2.0), length(place));
    }
    c *= left;
    light = vec4(c, 0.0);
    // it is there for a moment: averaged with the frames before, it would hardly show
    mask = vec4(max(c.r, c.b) > 0.3 ? 1.0 : 0.0, 0.0, 0.0, 0.0);
}
