#ifndef AMBER_MAPS_GLSL
#define AMBER_MAPS_GLSL
// What the player's resource pack says about a surface with its normal and specular maps (LabPBR). gbuffer_surface keeps it, two numbers of 32 bits
// per pixel, and is only there while the resource pack has such maps:
// x: the normal with its bumps (2 x 12 bits), how smooth it is (8)
// y: green and blue of the specular map as they are (2 x 8), the glow (8), how open the texel is (4), how much sun the relief lets through (4)
#if defined(MATERIAL_MAPS) && (defined(LUMARIS_FEATURE_NORMAL_MAPS) || defined(LUMARIS_FEATURE_SPECULAR_MAPS))
#define AMBER_MAPS
#include <lumaris_labpbr.glsl>

const float GLOWS_ELSEWHERE = 1.0;  // the glow of a texel that is dark because others of its texture glow

struct Surface {
    vec3 n;         // the normal with its bumps
    vec4 specular;  // as in the map; all zeros where the resource pack says nothing
    float open;     // ambient occlusion within the texture
    float sun;      // how much of the sun gets past the texture's own relief
};

uvec2 packSurface(vec3 n, vec4 specular, float open, float sun) {
    n /= abs(n.x) + abs(n.y) + abs(n.z);
    vec2 o = n.z >= 0.0 ? n.xy : (1.0 - abs(n.yx)) * mix(vec2(-1.0), vec2(1.0), greaterThanEqual(n.xy, vec2(0.0)));
    uvec2 way = uvec2(round((o * 0.5 + 0.5) * 4094.0));
    uvec4 map = uvec4(specular * 255.0 + 0.5);
    uvec2 light = uvec2(clamp(vec2(open, sun), 0.0, 1.0) * 15.0 + 0.5);
    return uvec2(way.x | way.y << 12 | map.r << 24, map.g | map.b << 8 | map.a << 16 | light.x << 24 | light.y << 28);
}

// Of something the resource pack has no maps for.
uvec2 bareSurface(vec3 n) {
    return packSurface(normalize(n), vec4(0.0), 1.0, 1.0);
}

Surface unpackSurface(uvec2 s) {
    Surface out_;
    vec2 o = vec2(s.x & 0xfffu, s.x >> 12 & 0xfffu) / 2047.0 - 1.0;
    vec3 n = vec3(o, 1.0 - abs(o.x) - abs(o.y));
    if (n.z < 0.0) n.xy = (1.0 - abs(n.yx)) * mix(vec2(-1.0), vec2(1.0), greaterThanEqual(n.xy, vec2(0.0)));
    out_.n = normalize(n);
    out_.specular = vec4(uvec4(s.x >> 24, s.y & 0xffu, s.y >> 8 & 0xffu, s.y >> 16 & 0xffu)) / 255.0;
    out_.open = float(s.y >> 24 & 15u) / 15.0;
    out_.sun = float(s.y >> 28) / 15.0;
    return out_;
}

// A bump that turns its back to the viewer shows its edge: the least turn that brings it into view. way: towards the viewer.
vec3 bumpInView(vec3 bump, vec3 way) {
    float away = dot(bump, way);
    return away >= 0.05 ? bump : normalize(bump + (0.05 - away) * way);
}
#endif
#endif
