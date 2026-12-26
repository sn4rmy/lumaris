#version 460
#include <lumaris.glsl>
#include <lumaris_shadow.glsl>
#include "shaders/atmosphere.glsl"
#include "shaders/cloud_shade.glsl"

// Sun shafts: light the air scatters towards the camera, where the shadow map (and the clouds' shadow) lets the sun through. Eight
// samples per half-resolution pixel along the first 84 blocks of the ray, placed differently in every pixel and frame: the taa
// pass averages them.

uniform sampler2D depth;
uniform sampler2DArrayShadow sunDepth;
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
    vec2 ndc = (uv - frame.jitter.xy * frame.screenSize.zw) * 2.0 - 1.0;
    vec4 view = frame.projectionMatrixInverse * vec4(ndc, texture(depth, uv).r, 1.0);
    vec3 dir = mat3(frame.viewMatrixInverse) * normalize(view.xyz);
    float extent = min(length(view.xyz) / max(view.w, 1e-6), 84.0);
    float angle = max(dot(dir, frame.sunDirection.xyz), 0.0);
    float shift = fract(52.9829189 * fract(dot(gl_FragCoord.xy, vec2(0.06711056, 0.00583715))) + 0.618034 * float(frame.frameIndex & 31));
    float sum = 0.0;
    for (int i = 0; i < 8; i++) {
        float d = (float(i) + shift) * extent / 8.0;
        vec3 p = dir * d;
        int c = shadowCascadeFor(p, frame.shadowMapSize.z);
        if (c >= 0) {
            vec3 s = shadowCascadeCoord(p, c);
            sum += exp(-0.018 * d) * texture(sunDepth, vec4(s.xy, float(c), s.z)) * cloudSun(p);
        }
    }
    // the morning mist catches the low sun
    float air = 1.0 + 1.5 * morningMist();
    radiance = sum * (extent / 8.0) * (0.00067 + 0.0043 * pow(angle, 6.0)) * air * frame.dayFactor * (1.0 - frame.rain);
}
