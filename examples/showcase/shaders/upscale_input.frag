#version 460
#include <lumaris.glsl>
#include "shaders/common.glsl"
#include "shaders/gbuffer.glsl"
// What the upscaler has to know of each pixel. Only while upscaling, in place of taa.comp.
//
// color: the frame with all its layers.
//
// reactive: how little of earlier frames the upscaler should keep, per pixel: things that move on their own (particles, rain, waves, embers, chips),
// which have no motion vectors.
//
// motion: where it was last frame. The runtime's motion vectors are those of the opaque world; where glass or water hides more than half
// of it, the pixel moves with the glass, or its edges turn into steps when the camera goes past.
#include "shaders/frame_color.glsl"
uniform sampler2D translucentMask;
uniform sampler2D velocity;    // motion_vectors
uniform sampler2D sceneDepth;
uniform sampler2D translucentDepth;
uniform sampler2D handDepth;
uniform sampler2D gbufferNormal;
out vec3 color;
out float reactive;
out vec2 motion;

vec2 surfaceMotion(float depth) {
    vec2 uv = (gl_FragCoord.xy - frame.jitter.xy) * frame.screenSize.zw;
    vec4 at = frame.viewMatrixInverse * frame.projectionMatrixInverse * vec4(uv * 2.0 - 1.0, depth, 1.0);
    at.xyz += frame.cameraMotion.xyz * at.w;
    vec4 old = frame.prevProjectionMatrix * frame.prevViewMatrix * at;
    return old.w > 1e-6 ? old.xy / old.w * 0.5 + 0.5 - uv : vec2(0.0);
}

void main() {
    ivec2 p = ivec2(gl_FragCoord.xy);
    color = frameColor(p);

    vec4 layer = texelFetch(translucentLayer, p, 0);
    vec2 mask = texelFetch(translucentMask, p, 0).rg;
    float amount = max(mask.g, 0.5 * texelFetch(sceneColor, p, 0).a);
    if (layer.a == 0.0) {
        // embers only add light
        float glow = dot(layer.rgb, vec3(1.0));
        amount = max(amount, glow / (glow + dot(texelFetch(litColor, p, 0).rgb, vec3(1.0)) + 1e-4));
    }
    if (block_chips) {
        if (abs(texelFetch(gbufferNormal, p, 0).a - SURFACE_FLYING) < 0.1) amount = max(amount, 0.8);
    }
    // more than this makes the picture flicker
    reactive = min(amount, 0.9);

    motion = texelFetch(velocity, p, 0).xy;
    if (mask.r > 0.5 || texelFetch(handDepth, p, 0).r > 0.0 || frame.historyValid == 0) {
        return;
    }
    // the nearest such surface here or next to the pixel, so that the edge itself moves with it too
    vec2 before = vec2(p) * frame.screenSize.zw;
    vec2 after = vec2(p + 1) * frame.screenSize.zw;
    vec4 cover0 = textureGather(translucentLayer, before, 3);
    vec4 cover1 = textureGather(translucentLayer, after, 3);
    if (all(lessThanEqual(max(cover0, cover1), vec4(0.5)))) {
        return;
    }
    vec4 depth0 = textureGather(translucentDepth, before) * vec4(greaterThan(cover0, vec4(0.5)));
    vec4 depth1 = textureGather(translucentDepth, after) * vec4(greaterThan(cover1, vec4(0.5)));
    vec4 nearest = max(depth0, depth1);
    float surface = max(max(nearest.x, nearest.y), max(nearest.z, nearest.w));
    if (surface > texelFetch(sceneDepth, p, 0).r) {
        motion = surfaceMotion(surface);
    }
}
