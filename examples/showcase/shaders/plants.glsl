#ifndef AMBER_PLANTS_GLSL
#define AMBER_PLANTS_GLSL
// Grass, flowers and vines: blades with two sides that hold nothing. Three groups, because the wind moves them differently (sway.glsl).
bool isPlant(int id) {
    return id == block_foliage || id == block_foliage_top || id == block_vine;
}

// How much of the sun a face of a crown gives back, by the cosine between its normal and the light. Its leaves look all ways: the side towards
// the sun is brighter than a wall would be, and the other one gets a little of what comes through.
const float LEAF_FRONT = 1.7, LEAF_BEHIND = 0.2;
float leafSun(float facing) {
    return mix(LEAF_BEHIND, LEAF_FRONT, smoothstep(-0.25, 0.95, facing));
}
#endif
