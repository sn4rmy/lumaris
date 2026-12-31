#version 460
#include <lumaris.glsl>
#include "shaders/translucent.glsl"
#include "shaders/gloss.glsl"
// Puts what gloss_rays has found on the blocks that shine. The lighting pass has lit them like any other block; a part of that gives way to the
// reflection. Goes under what the translucent pass and the puddles have drawn, as the puddles do.
uniform sampler2D gbufferAlbedo;
uniform sampler2D gbufferNormal;
uniform sampler2D gbufferMaterial;
uniform sampler2D glossRays;
#ifdef AMBER_MAPS
uniform readonly uimage2D surfaceImage;  // gbuffer_surface
uniform sampler2D handDepth;
#endif

// The light mirrored here: from the rays around this pixel on the same surface, the farther the rougher it is and the farther away what they
// met is.
vec3 mirrored(ivec2 pixel, float depth, vec3 relative, vec3 n, vec3 bump, float rough, bool hand) {
    ivec2 size = textureSize(glossRays, 0);
    vec2 at = 0.5 * (vec2(pixel) - 1.0);
    ivec2 middle = clamp(ivec2(round(at)), ivec2(0), size - 1);
    float dist = length(relative), away = texelFetch(glossRays, middle, 0).a;
    float wide = away > 0.0 ? away / (away + dist) : 0.5;
    // half the width of the lobe on the screen, in texels
    float radius = clamp(0.6 * rough * rough * wide * frame.projectionMatrix[1][1] * frame.screenSize.y * 0.25, 0.75, 7.0);
    float turn = taa ? 6.2831853 * pixelNoise() : 0.0;
    mat2 turned = radius * mat2(cos(turn), sin(turn), -sin(turn), cos(turn));
    // along a plane the depth changes evenly over the screen: by what share of it from pixel to pixel
    vec3 across = 2.0 * frame.screenSize.z * frame.projectionMatrixInverse[0].xyz, down = 2.0 * frame.screenSize.w * frame.projectionMatrixInverse[1].xyz;
    vec3 m = n * mat3(frame.viewMatrixInverse);
    vec2 slope = vec2(dot(m, across), dot(m, down)) / min(dot(n, wayThrough(screenPoint())), -1e-3);
    float loose = 1.0 / (0.004 + 0.02 / dist) * max(dot(-relative, n) / dist, 0.05);
    int rays = radius < 1.5 ? 4 : 6;
    if (hand) {
        // large on the screen and never still: more rays, from farther away
        radius = max(radius, 5.0);
        rays = 8;
        turned = radius * mat2(cos(turn), sin(turn), -sin(turn), cos(turn));
    }
    vec3 sum = vec3(0.0);
    float total = 0.0;
    for (int i = 0; i < rays; i++) {
        ivec2 o = clamp(ivec2(round(at + turned * SHADOW_DISK[i])), ivec2(0), size - 1);
        vec4 ray = texelFetch(glossRays, o, 0);
        if (ray.a <= 0.0) continue;
        ivec2 there = glossPixel(o);
        float off = texelFetch(sceneDepth, there, 0).r / depth - 1.0 - dot(slope, vec2(there - pixel));
        // those on another plane do not count, and one very bright ray not for more than all the others
        float same = max(1.0 - abs(off) * loose, 0.0);
#ifdef AMBER_MAPS
        if (hand) same = texelFetch(handDepth, there, 0).r > 0.0 ? 1.0 : 0.0;
        // the ray of a bump that looks elsewhere says little about this one
        float like = max(dot(unpackSurface(imageLoad(surfaceImage, there).xy).n, bump), 0.0);
        like *= like;
        like *= like;
        same *= like * like + 0.02;
#endif
        float w = same / (1.0 + luminance(ray.rgb)) + 1e-5;
        sum += w * ray.rgb;
        total += w;
    }
    return total > 0.0 ? sum / total : vec3(-1.0);
}

void main() {
    ivec2 pixel = ivec2(gl_FragCoord.xy);
    vec4 albedo = texelFetch(gbufferAlbedo, pixel, 0);
    int group = surfaceId(albedo.a);
    float depth = texelFetch(sceneDepth, pixel, 0).r;
    vec3 n = unpackNormal(texelFetch(gbufferNormal, pixel, 0).xyz);
    vec3 base = srgbToLinear(albedo.rgb);
#ifdef AMBER_MAPS
    if (group < 0) discard;
    Surface surface = unpackSurface(imageLoad(surfaceImage, pixel).xy);
    if (!shines(group, surface)) discard;
    float inHand = texelFetch(handDepth, pixel, 0).r;
    bool hand = inHand > 0.0;
    vec3 relative = hand ? handRelativePosition(screenPoint(), inHand) : viewRelativePosition(screenPoint(), depth);
    vec3 v = normalize(relative), bump = bumpInView(surface.n, -v);
    Gloss gloss = glossAt(group, base, surface);
    float pastRelief = surface.sun;
#else
    if (!shines(group)) discard;
    const bool hand = false;
    vec3 relative = viewRelativePosition(screenPoint(), depth);
    vec3 v = normalize(relative), bump = n;
    Gloss gloss = glossAt(group, base);
    const float pastRelief = 1.0;
#endif
    float share = mirrorShare(gloss, dot(-v, bump));
    if (share < 0.01) discard;
    vec3 color = mirrored(pixel, depth, relative, n, bump, gloss.rough, hand);
    if (color.r < 0.0) discard;  // no ray around it, on a rail thinner than two pixels
    vec2 light = texelFetch(gbufferMaterial, pixel, 0).rg;
    // the sun itself, too small for the rays: the microfacets that mirror it (GGX)
    vec3 sun = frame.shadowLightDirection.xyz;
    float facing = min(dot(bump, sun), dot(n, sun));
    if (facing > 0.0) {
        float a = gloss.rough * gloss.rough, h = max(dot(bump, normalize(sun - v)), 0.0);
        float d = a / (h * h * (a * a - 1.0) + 1.0);
        float glint = min(0.25 * d * d, 6.0) * smoothstep(0.0, 0.1, facing) * (1.0 - frame.rain);
        if (glint > 0.01) color += sunColor() * glint * pastRelief * sunVisibility(relative, n, light.y);
    }
    if (gloss.metal > 0.0) {
        // a metal gives back light in its own colour; of what it mirrors less than half of the colour stays, or gold turns green under a blue sky.
        // Where little light comes from it is deeper and warmer: dark yellow is olive
        float bright = max(base.r, max(base.g, base.b)), much = luminance(color);
        vec3 own = pow(max(base / max(bright, 1e-3), 0.02), vec3(0.8 + 0.9 * exp(-3.0 * much)));
        color = mix(vec3(much), color, 0.45) * own * sqrt(bright);
    }
    outColor = vec4(throughAir(share * color, share, airHere(relative, light.y)), share);
    outMask = vec4(0.0, 0.25 * share, 0.0, 0.0);
}
