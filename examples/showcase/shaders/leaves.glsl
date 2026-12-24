#ifndef AMBER_LEAVES_GLSL
#define AMBER_LEAVES_GLSL
// Falling leaves: leaf_fall.comp keeps up to 1024 of them in `leaves` and lists those alive in `leaf_list`, with their number as the
// instance count of the draws in leaf_draw. The terrain pass draws them into the gbuffer and the shadow pass into the shadow map
// (their `generated` programs, litter.glsl), so they are lit, shadowed and hidden like blocks.

const int LEAF_SLOTS = 1024;

// One leaf: xyz relative to the camera, w sky light 0..1; shape: x yaw, y tilt, z size in blocks; colour: the leaf block's colour
// from the voxels (RGB 5:5:5), so leaves look like the tree they fall from: oak and jungle green by biome, cherry pink, birch pale.
struct LeafInstance { vec4 position; vec3 shape; uint colour; };

// sRGB albedo of a leaf; 0 (a block not filled in yet) gives a plain foliage green
vec3 leafColour(uint bits) {
    if (bits == 0u) return vec3(0.36, 0.47, 0.13);
    return vec3(uvec3(bits, bits >> 5, bits >> 10) & 31u) / 31.0;
}
#endif
