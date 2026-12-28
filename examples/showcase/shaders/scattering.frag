#version 460
#include <lumaris.glsl>
#include <lumaris_shadow.glsl>
#include "shaders/atmosphere.glsl"
#include "shaders/cloud_shade.glsl"
#include "shaders/random.glsl"
#include "shaders/view.glsl"

// Sun shafts: light the air scatters towards the camera, where the shadow map (and the clouds' shadow) lets the sun through. Up to
// eight samples per half-resolution pixel along the first 84 blocks of the ray, placed differently in every pixel and frame: the taa
// pass averages them. A near wall needs fewer, and so does the air away from the sun, which glows much less.

uniform sampler2D depth;
uniform sampler2DArrayShadow shadowMap;
in vec2 uv;
out float radiance;

void main() {
    radiance = 0.0;
    if (frame.dayFactor < 0.01 || frame.rain > 0.99) return;
    // The lighting pass adds the shafts to surfaces only. All 4x4 pixels that take something from this one are sky: nobody would see it.
    vec2 px = frame.screenSize.zw;
    vec4 near = max(max(textureGather(depth, uv + px * vec2(-1.0, -1.0)), textureGather(depth, uv + px * vec2(1.0, -1.0))),
                    max(textureGather(depth, uv + px * vec2(-1.0, 1.0)), textureGather(depth, uv + px * vec2(1.0, 1.0))));
    if (all(equal(near, vec4(0.0)))) return;
    vec3 relative = pointAt(uv - frame.jitter.xy * frame.screenSize.zw, texture(depth, uv).r);
    float reach = length(relative);
    vec3 dir = relative / reach;
    float extent = min(reach, 84.0);
    float angle = max(dot(dir, frame.sunDirection.xyz), 0.0);
    float shift = fract(gradientNoise(gl_FragCoord.xy) + 0.618034 * float(frame.frameIndex & 31));
    float glow = pow(angle, 6.0);
    int steps = clamp(int(extent / 8.0) + 3, 3, 8);
    if (glow < 0.04) steps = (steps + 1) / 2;
    float stride = extent / float(steps);
    float sum = 0.0;
    for (int i = 0; i < steps; i++) {
        float d = (float(i) + shift) * stride;
        vec3 p = dir * d;
        int c = shadowCascadeFor(p, frame.shadowMapSize.z);
        if (c >= 0) {
            vec3 s = shadowCascadeCoord(p, c);
            sum += exp(-0.018 * d) * texture(shadowMap, vec4(s.xy, float(c), s.z)) * cloudSun(p);
        }
    }
    // the morning mist catches the low sun
    float air = 1.0 + 1.5 * morningMist();
    radiance = sum * stride * (0.00067 + 0.0043 * glow) * air * frame.dayFactor * (1.0 - frame.rain);
}
