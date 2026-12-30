#version 460
#include <lumaris.glsl>
#include "shaders/common.glsl"
#include "shaders/gbuffer.glsl"
#include "shaders/view.glsl"
#include "shaders/sway.glsl"
// How the wind has moved plants since the last frame, added to motion_vectors. Whoever looks back at the last frame then finds them.
uniform sampler2D sceneDepth;
uniform sampler2D handDepth;
uniform sampler2D gbufferAlbedo;
uniform sampler2D gbufferNormal;
uniform sampler2D gbufferMaterial;
out vec2 motion;

vec2 lastUv(vec3 relative) {
    vec4 clip = frame.prevProjectionMatrix * (frame.prevViewMatrix * vec4(relative + frame.cameraMotion.xyz, 1.0));
    return clip.xy / max(clip.w, 1e-6) * 0.5;
}

void main() {
    ivec2 pixel = ivec2(gl_FragCoord.xy);
    int id = surfaceId(texelFetch(gbufferAlbedo, pixel, 0).a);
    if (!sways(id) || frame.historyValid == 0 || texelFetch(handDepth, pixel, 0).r > 0.0) discard;
    vec4 normal = texelFetch(gbufferNormal, pixel, 0);
    if (normal.a != SURFACE_TERRAIN) discard;  // a leaf on the ground
    vec3 relative = pointAt((gl_FragCoord.xy - frame.jitter.xy) * frame.screenSize.zw, texelFetch(sceneDepth, pixel, 0).r);
    if (length(relative) > SWAY_END) discard;
    float up = fract(frame.cameraFract.y + relative.y), skyLight = texelFetch(gbufferMaterial, pixel, 0).g;
    vec3 n = unpackNormal(normal.xyz);
    vec3 since = sway(id, relative, up, n, skyLight, frame.time) - sway(id, relative, up, n, skyLight, frame.time - frame.deltaTime);
    motion = lastUv(relative - since) - lastUv(relative);
}
