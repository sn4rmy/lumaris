#ifndef AMBER_BOUNCE_GLSL
#define AMBER_BOUNCE_GLSL
#include <lumaris_voxels.glsl>
#include "shaders/atmosphere.glsl"
// Bounced light: the light of the sky, and what the blocks around pass on of the light of the sun and of lamps. It is kept in the world, not
// on the screen: every block of air within 48 blocks of the camera that touches something solid or water is a cell, which knows how much
// light arrives on each of its six sides.
// `bounce_ask` notes the cells the screen looks at, `bounce_ring` adds some of the others in turns, `bounce_light` sends 16 rays from up to
// 2048 cells a frame and mixes what they see into what the cells know. A ray that hits a block takes the light of the cell in front of it
// from last time, so light goes on from block to block for as long as it lasts. `bounce_far` keeps the mean of the cells in the open, for
// what is too far away to have cells. Whatever is lit asks softLight or airyLight (bounce_read.glsl).
//
// A cell is 8 uints at its block's position modulo 96, so nothing moves when the camera does:
//   0: which block it is (12 bits, else the place still holds one that is 96 blocks away), how many times it was updated (6 bits, 0: not
//      yet), the next of its 16 sets of directions (4), its brightness as it was lately, to notice changes (10)
//   1: the frame in which it was last asked for
//   2..7: the light on the sides -x +x -y +y -z +z
// After the cells come the six sides of a block in the open, three floats each, as parts of openLight(), and how many cells they are the
// mean of; then the last four lamps that went out: where, and in which frame; then the six sides again, as the light they get in this frame.
const int BOUNCE_SIZE = 96;
const uint BOUNCE_SETS = 16u;
const uint BOUNCE_RAYS = 16u;
const uint BOUNCE_LIST = 4096u;
const uint BOUNCE_MEMORY = 32u;  // updates a cell averages over
const uint BOUNCE_FAR = 8u * 96u * 96u * 96u;
const uint BOUNCE_GONE = BOUNCE_FAR + 20u;
const uint BOUNCE_OPEN = BOUNCE_FAR + 36u;

// Lumaris makes them readonly in the passes that only read them ("access": "read" in pack.json).
layout(std430) buffer bounce { uint bounceCells[]; };
layout(std430) buffer bounce_work { uint askedCount; uint ringCount; uint asked[BOUNCE_LIST]; uint ring[BOUNCE_LIST]; };  // the cells on this frame's two lists; cleared every frame

// where the cell of a block is in the buffer; tag: which of the blocks that share the place
uint bounceCell(ivec3 block, out uint tag) {
    uvec3 p = uvec3(block + BOUNCE_SIZE * 400000);
    uvec3 turn = p / uint(BOUNCE_SIZE);
    p -= turn * uint(BOUNCE_SIZE);
    tag = (turn.x & 31u) | (turn.z & 31u) << 5 | (turn.y & 3u) << 10;
    return 8u * (p.x + uint(BOUNCE_SIZE) * (p.z + uint(BOUNCE_SIZE) * p.y));
}

// The part of the work a frame does: all of it up to 90 frames a second, above that less, so that a second has as much as ever.
float bouncePace() {
    return clamp(90.0 * frame.deltaTime, 0.25, 1.0);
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

// The light there is outside: that of the open cells is kept as a part of it, so it stays right when night falls while the camera is in a
// cave and sees none of them.
vec3 openLight() {
    return max(skyAmbient() + sunColor() * max(frame.shadowLightDirection.y, 0.05), vec3(1e-4));
}

uint bounceHash(uint x) {  // PCG
    x = x * 747796405u + 2891336453u;
    x = ((x >> ((x >> 28) + 4u)) ^ x) * 277803737u;
    return (x >> 22) ^ x;
}
#endif
