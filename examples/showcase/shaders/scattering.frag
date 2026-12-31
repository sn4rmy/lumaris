#version 460
#include <lumaris.glsl>
#include <lumaris_shadow.glsl>
#define READS_NOW
#include "shaders/atmosphere.glsl"
#include "shaders/water.glsl"
#include "shaders/cloud_shade.glsl"
#include "shaders/random.glsl"
#include "shaders/view.glsl"

// Sun shafts: light the air scatters towards the camera, where the shadow map (and the clouds' shadow) lets the sun through. Up to
// eight samples per half-resolution pixel along the first SHAFTS_REACH blocks of the ray, placed differently in every pixel and frame: the taa
// pass averages them. A near wall needs fewer, and so does the air away from the sun, which glows much less. g: the part of that way on
// which the sun reaches the air at all, for the glow of the haze (sunInAir).
// Under water only g: how much of the sunlight along the ray is really there, with the beams that the waves make of it (water.glsl).

uniform sampler2D depth;
uniform sampler2DArrayShadow shadowMap;
in vec2 uv;
out vec2 radiance;

const int BEAM_STEPS = 8;
const float BEAM_CONTRAST = 1.6;  // a ray goes through many beams, and their average is flat

float beamsAlong(vec3 dir, float far, float shift) {
    vec3 sun = waterSunWay();
    float way = waterWay(dir, far);
    // more samples where more light comes from
    float lost = max(airNow.water.g - airNow.waterDark.g * airNow.waterSun.a * dir.y, 0.01);
    float all_ = 1.0 - exp(-lost * way);
    float sum = 0.0;
    for (int i = 0; i < BEAM_STEPS; i++) {
        float d = -log(1.0 - all_ * (float(i) + shift) / float(BEAM_STEPS)) / lost;
        vec3 p = dir * d;
        int c = shadowCascadeFor(p, frame.shadowMapSize.z);
        float lit = airNow.waterSky.a;
        if (c >= 0) {
            vec3 s = shadowCascadeCoord(p, c);
            lit = texture(shadowMap, vec4(s.xy, float(c), s.z));
        }
        float depth = waterDepthAt(p);
        sum += lit * mix(1.0, waterBeams(wrappedPoint(p) + sun.xz / sun.y * depth), exp(-depth / 40.0));
    }
    float mean = sum / float(BEAM_STEPS);
    // towards the sun it goes along one beam all the way, and that would be a broad white band
    float contrast = mix(BEAM_CONTRAST, 0.6, smoothstep(0.75, 0.98, dot(dir, sun)));
    return max(mix(1.0, mean, contrast), 0.25 * mean) * cloudSun(dir * min(way, 8.0));
}

void main() {
    radiance = vec2(0.0);
    if (underWater()) {
        float z = texture(depth, uv).r;
        vec2 st = uv - frame.jitter.xy * frame.screenSize.zw;
        vec3 at = pointAt(st, z);
        radiance.g = beamsAlong(viewRay(st), z > 0.0 ? waterFar(at) : WATER_REACH, fract(gradientNoise(gl_FragCoord.xy) + 0.618034 * float(frame.frameIndex & 31)));
        return;
    }
    if (fog == fog_volumetric) return;
    if (frame.dayFactor < 0.01 || frame.rain > 0.99) return;
    // The lighting pass adds the shafts to surfaces only. All 4x4 pixels that take something from this one are sky: nobody would see it.
    vec2 px = frame.screenSize.zw;
    vec4 near = max(max(textureGather(depth, uv + px * vec2(-1.0, -1.0)), textureGather(depth, uv + px * vec2(1.0, -1.0))),
                    max(textureGather(depth, uv + px * vec2(-1.0, 1.0)), textureGather(depth, uv + px * vec2(1.0, 1.0))));
    if (all(equal(near, vec4(0.0)))) return;
    vec3 relative = pointAt(uv - frame.jitter.xy * frame.screenSize.zw, texture(depth, uv).r);
    float reach = length(relative);
    vec3 dir = relative / reach;
    float extent = min(reach, SHAFTS_REACH);
    float angle = max(dot(dir, frame.sunDirection.xyz), 0.0);
    float shift = fract(gradientNoise(gl_FragCoord.xy) + 0.618034 * float(frame.frameIndex & 31));
    float glow = pow(angle, 6.0);
    int steps = clamp(int(extent / 8.0) + 3, 3, 8);
    if (glow < 0.04) steps = (steps + 1) / 2;
    float stride = extent / float(steps);
    float sum = 0.0, lit = 0.0, known = 0.0;
    for (int i = 0; i < steps; i++) {
        float d = (float(i) + shift) * stride;
        vec3 p = dir * d;
        int c = shadowCascadeFor(p, frame.shadowMapSize.z);
        if (c >= 0) {
            vec3 s = shadowCascadeCoord(p, c);
            float sun = texture(shadowMap, vec4(s.xy, float(c), s.z));
            lit += sun;
            known += 1.0;
            sum += exp(-SHAFTS_FADE * d) * sun * cloudSun(p);
        }
    }
    // the morning mist catches the low sun
    float air = 1.0 + 1.5 * morningMist();
    radiance.r = sum * stride * (0.00067 + 0.0043 * glow) * air * frame.dayFactor * (1.0 - frame.rain);
    // with the sun below the horizon the map is that of the moon
    radiance.g = lit / max(known, 1.0) * smoothstep(0.0, 0.04, frame.sunDirection.y);
}
