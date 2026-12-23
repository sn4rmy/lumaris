#version 460
#include <lumaris.glsl>
#include "shaders/cloud_march.glsl"
// Without cloud_tiling: every texel of cloud_trace marches its pixel of cloud_light.
in vec2 uv;
out vec4 cloud_trace;
out vec2 cloud_trace_range;

void main() {
    ivec2 pixel = cloudTracePixel(ivec2(gl_FragCoord.xy));
    ivec2 size = cloudLightSize();
    cloud_trace = vec4(0.0);
    cloud_trace_range = vec2(0.0, -1.0);
    if (all(lessThan(pixel, size))) {
        marchClouds(cloudViewRay((vec2(pixel) + 0.5) / vec2(size)), cloudJitter(pixel), cloud_trace, cloud_trace_range);
    }
}
