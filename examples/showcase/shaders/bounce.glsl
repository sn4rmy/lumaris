#ifndef AMBER_BOUNCE_GLSL
#define AMBER_BOUNCE_GLSL
#include <lumaris_voxels.glsl>
// Bounced light: the light of the sky and what the sunlit blocks around pass on. It is kept in the world, not on the screen: every block of
// air within 48 blocks of the camera that touches something solid is a cell, which knows how much light arrives on each of its six sides.
// `bounce_ask` notes the cells the screen looks at, `bounce_ring` adds some of the others in turns, `bounce_light` sends 16 rays from up to
// 2048 cells a frame and mixes what they see into what the cells know. A ray that hits a block takes the light of the cell in front of it
// from last time, so light goes on from block to block for as long as it lasts. The lighting pass looks its cells up (bouncedLight).
//
// A cell is 8 uints at its block's position modulo 96, so nothing moves when the camera does:
//   0: which block it is (12 bits, else the place still holds one that is 96 blocks away), how many times it was updated (6 bits, 0: not
//      yet), the next of its 16 sets of directions (4), its brightness as it was lately, to notice changes (10)
//   1: the frame in which it was last asked for
//   2..7: the light on the sides -x +x -y +y -z +z
const int BOUNCE_SIZE = 96;
const uint BOUNCE_SETS = 16u;
const uint BOUNCE_RAYS = 16u;
const uint BOUNCE_LIST = 4096u;
const uint BOUNCE_MEMORY = 32u;  // updates a cell averages over

// where the cell of a block is in the buffer; tag: which of the blocks that share the place
uint bounceCell(ivec3 block, out uint tag) {
    uvec3 p = uvec3(block + BOUNCE_SIZE * 400000);
    uvec3 turn = p / uint(BOUNCE_SIZE);
    p -= turn * uint(BOUNCE_SIZE);
    tag = (turn.x & 31u) | (turn.z & 31u) << 5 | (turn.y & 3u) << 10;
    return 8u * (p.x + uint(BOUNCE_SIZE) * (p.z + uint(BOUNCE_SIZE) * p.y));
}

bool bounceKnown(uint state, uint tag) {
    return (state & 4095u) == tag && (state & 0x3f000u) != 0u;
}

// Light in 32 bits, 9 for each colour and 5 for the exponent. `dither` (0..1) rounds up or down at random: blended in small steps, the
// light would stick otherwise.
uint packLight(vec3 c, float dither) {
    c = clamp(c, vec3(0.0), vec3(60000.0));
    float most = max(c.r, max(c.g, c.b));
    int e = most > 0.0 ? clamp(int(floor(log2(most))) + 16, 0, 31) : 0;
    uvec3 q = min(uvec3(c * exp2(float(24 - e)) + dither), uvec3(511u));
    return q.r | q.g << 9 | q.b << 18 | uint(e) << 27;
}

vec3 unpackLight(uint v) {
    return vec3(v & 511u, (v >> 9) & 511u, (v >> 18) & 511u) * exp2(float(v >> 27) - 24.0);
}

// Room for light: air, water, and blocks that do not fill their cell.
bool bounceOpen(ivec3 block, WorldVoxel v) {
    return (v.flags & VOXEL_LOADED) != 0u && ((v.flags & VOXEL_BLOCK) == 0u || worldVoxelShape(block) != SHAPE_WHOLE);
}

uint bounceHash(uint x) {  // PCG
    x = x * 747796405u + 2891336453u;
    x = ((x >> ((x >> 28) + 4u)) ^ x) * 277803737u;
    return (x >> 22) ^ x;
}
#endif
