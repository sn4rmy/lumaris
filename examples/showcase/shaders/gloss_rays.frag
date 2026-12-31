#version 460
#define AMBER_WATER
#define AMBER_OWN_OUTPUTS
#define AMBER_PIXEL (2.0 * floor(gl_FragCoord.xy) + 1.5)  // of the screen; this image has half its size
#include <lumaris.glsl>
#include "shaders/translucent.glsl"
#include "shaders/gloss.glsl"
// What metals, ice, gems and polished stone mirror: a ray for 2x2 pixels, with the searches the water has.
uniform sampler2D gbufferAlbedo;
uniform sampler2D gbufferNormal;
uniform sampler2D gbufferMaterial;
#ifdef AMBER_MAPS
uniform readonly uimage2D surfaceImage;  // gbuffer_surface
uniform sampler2D handDepth;
#endif
out vec4 ray;  // rgb: the light from there, a: how far away it is, 0 where no ray went out

const float SKY_AWAY = 1000.0;

// The way of the ray: a rough surface is made of small mirrors that point here and there. face: the normal without bumps.
vec3 mirrorWay(vec3 v, vec3 n, vec3 face, float rough) {
    vec3 h = n;
    if (taa) {
        vec2 p = gl_FragCoord.xy + 5.588238 * float(frame.frameIndex & 63);
        float u = 0.85 * gradientNoise(p.yx + vec2(31.0, 17.0)), turn = 6.2831853 * gradientNoise(p);
        vec3 x = normalize(abs(n.y) < 0.9 ? vec3(n.z, 0.0, -n.x) : vec3(0.0, n.z, -n.y)), y = cross(n, x);
        h = normalize(n + rough * rough * sqrt(u / (1.0 - u)) * (cos(turn) * x + sin(turn) * y));
    }
    vec3 r = reflect(v, h);
    return r - 2.0 * min(dot(r, face), 0.0) * face;
}

// What the picture does not show there: the blocks in the voxels, or the sky.
vec4 elsewhere(vec3 relative, vec3 n, vec3 r, vec2 light, bool blocks) {
    WorldHit hit;
    if (blocks && traceWorldShapes(relative + 0.02 * n, r, 48.0, VOXEL_BLOCK, hit)) {
        return vec4(reflectedBlock(hit, relative + r * hit.distance), hit.distance);
    }
    // without the voxels nobody can tell what is there: under a roof something with the light of this place
    float open = blocks ? 1.0 : light.y * light.y * smoothstep(-0.1, 0.1, r.y);
    vec4 other = vec4(0.0, 0.0, 0.0, SKY_AWAY);
    if (open > 0.0) other.rgb = open * skyReflection(r);
    if (open < 1.0) other.rgb += (1.0 - open) * 0.4 * (skyOn(r, light.y) + torchLight(light.x));
    return other;
}

void main() {
    ray = vec4(0.0);
    ivec2 pixel = glossPixel(ivec2(gl_FragCoord.xy));
    vec4 albedo = texelFetch(gbufferAlbedo, pixel, 0);
    int group = surfaceId(albedo.a);
    vec3 n = unpackNormal(texelFetch(gbufferNormal, pixel, 0).xyz);
#ifdef AMBER_MAPS
    if (group < 0) return;
    Surface surface = unpackSurface(imageLoad(surfaceImage, pixel).xy);
    if (!shines(group, surface)) return;
    float hand = texelFetch(handDepth, pixel, 0).r;
    vec3 relative = hand > 0.0 ? handRelativePosition(screenPoint(), hand) : viewRelativePosition(screenPoint(), texelFetch(sceneDepth, pixel, 0).r);
    vec3 v = normalize(relative), bump = bumpInView(surface.n, -v);
    Gloss gloss = glossAt(group, srgbToLinear(albedo.rgb), surface);
#else
    if (!shines(group)) return;
    const float hand = 0.0;
    vec3 relative = viewRelativePosition(screenPoint(), texelFetch(sceneDepth, pixel, 0).r);
    vec3 v = normalize(relative), bump = n;
    Gloss gloss = glossAt(group, srgbToLinear(albedo.rgb));
#endif
    if (mirrorShare(gloss, dot(-v, bump)) < 0.01) return;

    vec3 r = mirrorWay(v, bump, n, gloss.rough);
    // a ray that comes back towards the camera sees the far sides of things, and those are not in the picture
    float away = 0.0;
    vec4 found = water_reflections != water_reflections_sky && hand == 0.0 && dot(r, v) > -0.2 ? screenReflection(relative + 0.01 * n, r, pixelNoise(), 5, away) : vec4(0.0);
    ray = vec4(found.rgb, away);
    if (found.a >= 1.0) return;

    vec2 light = texelFetch(gbufferMaterial, pixel, 0).rg;
    vec4 other = vec4(0.0);
#ifdef LUMARIS_RAYS
    if (water_reflections == water_reflections_rays) {
        RayHit met;
        float far = rayDistance();
        bool meets = traceRay(relative + 0.02 * n, r, far, REFLECTED, met);
        float beyond = meets ? smoothstep(0.75 * far, 0.95 * far, length(met.position)) : 1.0;
        if (beyond > 0.0) other = elsewhere(relative, n, r, light, true);
        if (beyond < 1.0) other = mix(vec4(reflectedHit(met), met.distance), other, beyond);
    } else
#endif
    other = elsewhere(relative, n, r, light, water_reflections == water_reflections_world || water_reflections == water_reflections_rays);
    ray = mix(other, ray, found.a);
}
