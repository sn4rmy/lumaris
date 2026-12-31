#ifndef AMBER_GLOSS_GLSL
#define AMBER_GLOSS_GLSL
// Blocks that shine: metals, ice, gems and polished stone mirror the world around them. gloss_tiles lists the squares of the screen that have such
// a block, gloss_rays finds what they mirror, one ray for 2x2 pixels, and gloss puts it on the blocks, each pixel with the rays around it (after
// Stachowiak, "Stochastic Screen-Space Reflections", 2015).
#include "shaders/gbuffer.glsl"
#include "shaders/maps.glsl"

const int GLOSS_TILE = 16;  // pixels

struct Gloss {
    float metal;  // how much of the light it takes in comes back mirrored, in its own colour; the rest of it stays the plain block
    float base;   // what it mirrors of a thing straight in front of it, if it is no metal
    float rough;  // 0: a mirror
};

// By the group of the block; for those that do not shine metal and base are 0.
Gloss glossOf(int group) {
    if (group == block_gold) return Gloss(0.68, 0.0, 0.17);
    if (group == block_iron) return Gloss(0.55, 0.0, 0.24);
    if (group == block_copper) return Gloss(0.60, 0.0, 0.24);
    if (group == block_ice) return Gloss(0.0, 0.09, 0.08);
    if (group == block_gems) return Gloss(0.0, 0.14, 0.09);
    if (group == block_polished) return Gloss(0.0, 0.045, 0.12);
    LumarisMaterial other = blockMaterial(group);
    float rough = 0.4 - 0.3 * other.reflectivity;
    return other.group == MATERIAL_METAL ? Gloss(0.8 * other.reflectivity, 0.0, rough) : Gloss(0.0, 0.16 * other.reflectivity, rough);
}

bool shines(int group) {
    return group >= block_gold && group <= block_polished || blockMaterial(group).reflectivity > 0.0;
}

// The same for one texel of the block. base: its colour.
Gloss glossAt(int group, vec3 base) {
    Gloss g = glossOf(group);
    // the dark lines of a texture are its scratches and joints
    float bright = max(base.r, max(base.g, base.b));
    g.rough += 0.10 * (1.0 - sqrt(bright));
    if (group == block_copper) {
        // patina is no metal any more
        float bare = smoothstep(0.0, 0.5, (base.r - base.g) / max(bright, 1e-3));
        g.metal *= mix(0.4, 1.0, bare);
        g.rough += 0.10 * (1.0 - bare);
    }
    return g;
}

#ifdef AMBER_MAPS
// By the maps of the resource pack where it has some, else by the group of the block.
Gloss glossAt(int group, vec3 base, Surface surface) {
    if (!labKnown(surface.specular)) return shines(group) ? glossAt(group, base) : Gloss(0.0, 0.0, 1.0);
    float rough = 1.0 - surface.specular.r;
    // the rays of a rough surface go everywhere: what they find is the light it has already
    float keen = 1.0 - smoothstep(0.45, 0.7, rough);
    bool metal = surface.specular.g > 229.5 / 255.0;
    return Gloss(metal ? 0.8 * keen : 0.0, metal ? 0.0 : surface.specular.g * keen, max(rough, 0.05));
}

bool shines(int group, Surface surface) {
    return labKnown(surface.specular) ? surface.specular.r > 0.3 && surface.specular.g > 0.0 : shines(group);
}
#endif

// How much of its light is mirrored, seen from this angle (Schlick, and less of it on a rough surface). cosine: 1 straight from the front.
float mirrorShare(Gloss g, float cosine) {
    float grazing = 1.0 - clamp(cosine, 0.0, 1.0);
    grazing *= grazing * grazing * grazing * grazing;
    if (g.metal > 0.0) return mix(g.metal, 1.0, grazing);
    // two or three hundredths of the light are nothing anybody sees: no rays for a polished wall right in front
    float share = mix(g.base, max(1.0 - 1.5 * g.rough, g.base), grazing);
    return share * smoothstep(0.045, 0.07, share);
}

// The pixel a texel of gloss_rays stands for: one of its four, as in ao.glsl.
ivec2 glossPixel(ivec2 texel) {
    return min(2 * texel + 1, ivec2(frame.screenSize.xy) - 1);
}
#endif
