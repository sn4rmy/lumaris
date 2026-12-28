#ifndef AMBER_AO_GLSL
#define AMBER_AO_GLSL
// Ambient occlusion on the screen: corners, the gap under a chest and the ground around a mob get less of the soft light. One texel of its images
// stands for 2x2 pixels.

// The pixel a texel stands for: one of its four, not their middle.
ivec2 aoPixel(ivec2 texel) {
    return min(2 * texel + 1, ivec2(frame.screenSize.xy) - 1);
}

// The way back, between the texels: a still camera has to find exactly the same texel again.
vec2 aoTexel(vec2 pixel) {
    return 0.5 * (pixel - 1.0);
}

// What a pixel shows, along the axes of the view.
vec3 aoPlace(ivec2 pixel, float depth) {
    return viewSpaceAt((vec2(pixel) + 0.5 - frame.jitter.xy) * frame.screenSize.zw, depth);
}

// How far texels lie from a surface. A place is a sum that changes evenly from texel to texel and with the depth, so most of the work is done
// once for all the texels around: x, y: per texel to the right and down, z: per depth, w: at the texel itself.
struct AoPlane { vec4 above, scale; };

AoPlane aoPlane(ivec2 cell, vec3 n) {
    vec2 ndc = (vec2(2 * cell + 1) + 0.5 - frame.jitter.xy) * frame.screenSize.zw * 2.0 - 1.0, next = 4.0 * frame.screenSize.zw;
    mat4 m = frame.projectionMatrixInverse;
    vec4 first = m * vec4(ndc, 0.0, 1.0);
    return AoPlane(vec4(next.x * dot(m[0].xyz, n), next.y * dot(m[1].xyz, n), dot(m[2].xyz, n), dot(first.xyz, n)),
        vec4(next.x * m[0].w, next.y * m[1].w, m[2].w, first.w));
}

// How high above the camera, along the normal of the plane, what the texel shows is.
float aoLevel(AoPlane plane, vec2 texel, float depth) {
    vec4 q = vec4(texel, depth, 1.0);
    return dot(plane.above, q) / max(dot(plane.scale, q), 1e-7);
}

// How much of the soft light is left in a corner on a surface of this colour: what a bright surface throws back lights the corner again
// (the fit of Jimenez and others, 2016).
vec3 aoOnColour(float open, vec3 base) {
    vec3 a = 2.0404 * base - 0.3324, b = -4.7951 * base + 0.6417, c = 2.7552 * base + 0.6903;
    return mix(vec3(open), max(vec3(open), ((open * a + b) * open + c) * open), 0.35);
}
#endif
