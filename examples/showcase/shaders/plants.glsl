#ifndef AMBER_PLANTS_GLSL
#define AMBER_PLANTS_GLSL
// Grass, flowers and vines: blades with two sides that hold nothing. Three groups, because the wind moves them differently (sway.glsl).
bool isPlant(int id) {
    return id == block_foliage || id == block_foliage_top || id == block_vine;
}
#endif
