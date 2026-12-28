#ifndef LUMARIS_VOXELS
#define LUMARIS_VOXELS
layout(std430) readonly buffer LumarisWorld {
    ivec4 origin;
    ivec4 size;
    ivec4 previousOrigin;
    uint data[];
} world_voxels;
// the lowest block of the volume, now and in the last frame, and its extent in blocks
ivec3 worldVoxelOrigin() { return world_voxels.origin.xyz; }
ivec3 worldVoxelOriginPrevious() { return world_voxels.previousOrigin.xyz; }
ivec3 worldVoxelSize() { return world_voxels.size.xyz; }
const uint VOXEL_LOADED = 1u, VOXEL_BLOCK = 2u, VOXEL_OCCLUDER = 4u, VOXEL_FLUID = 8u, VOXEL_TRANSLUCENT = 16u;
struct WorldVoxel { uint groupId, blockLight, skyLight, emission, flags; };
// a section's entry in the table: where its blocks start in data, 0 for none, and whether all of them are air
const uint LUMARIS_SECTION_AIR = 0x80000000u;
uint lumarisSectionEntry(ivec3 s) {
    ivec3 n = world_voxels.size.xyz >> 4;
    return world_voxels.data[s.x + n.x * (s.z + n.z * s.y)];
}
uint lumarisVoxelIndex(ivec3 p) {
    ivec3 q = p & 15;
    return uint(q.x + 16 * q.z + 256 * q.y);
}
// where the block's section starts in data, 0 for none; index: the block's place in the section
uint lumarisVoxelPage(ivec3 blockPos, out uint index) {
    ivec3 p = blockPos - world_voxels.origin.xyz;
    index = 0u;
    if (any(lessThan(p, ivec3(0))) || any(greaterThanEqual(p, world_voxels.size.xyz))) return 0u;
    index = lumarisVoxelIndex(p);
    return lumarisSectionEntry(p >> 4) & ~LUMARIS_SECTION_AIR;
}
// Air has neither a group nor light of its own. In those bits it says how large a cube of air begins there, for each of the eight ways a
// ray can go (LUMARIS_AIR_AHEAD in the byte above, unless a pack has given air a group): 1, 2, 4 or 8 blocks, as far as the section goes.
const uint LUMARIS_AIR_AHEAD = 0x11u;
WorldVoxel lumarisUnpackVoxel(uint v) {
    if (v >> 24 == LUMARIS_AIR_AHEAD) v &= 0xf0ff0000u;
    // four bits for five flags: a block is always loaded, so there the lowest bit says whether light shines through it
    uint flags = v >> 28;
    if ((flags & VOXEL_BLOCK) != 0u) flags = flags | VOXEL_LOADED | (flags & 1u) << 4;
    return WorldVoxel(v & 65535u, (v >> 16) & 15u, (v >> 20) & 15u, (v >> 24) & 15u, flags);
}
WorldVoxel worldVoxel(ivec3 blockPos) {
    uint index;
    uint page = lumarisVoxelPage(blockPos, index);
    return lumarisUnpackVoxel(page != 0u ? world_voxels.data[page + index] : 0u);
}
#ifdef LUMARIS_VOXEL_COLOR
// The block's average colour in the atlas's encoding (a texel of the block atlas), biome tint included; a: how opaque its faces are
// on average (leaves about 0.7, glass low). All zero for air and outside the volume.
vec4 worldVoxelColor(ivec3 blockPos) {
    uint index;
    uint page = lumarisVoxelPage(blockPos, index);
    return unpackUnorm4x8(page != 0u ? world_voxels.data[page + 4096u + index] : 0u);
}
#endif
#if defined(LUMARIS_VOXEL_SHAPE) || defined(LUMARIS_VOXEL_SHAPE_OFF)
const uint SHAPE_EMPTY = 0u, SHAPE_WHOLE = 1u;
#endif
#ifdef LUMARIS_VOXEL_SHAPE
// The block's shape: SHAPE_EMPTY, SHAPE_WHOLE, or a number for voxelShapeSolid.
uint worldVoxelShape(ivec3 blockPos) {
    uint index;
    uint page = lumarisVoxelPage(blockPos, index);
    return page != 0u ? (world_voxels.data[page + LUMARIS_VOXEL_SHAPE_PLANE + (index >> 1)] >> (16u * (index & 1u))) & 65535u : SHAPE_EMPTY;
}
// 4 x 4 x 4 sixteenths of a shape, those around p (0..15)
uvec2 lumarisShapeBrick(uint shape, ivec3 p) {
    ivec3 b = p >> 2;
    uint at = LUMARIS_VOXEL_SHAPE_TABLE + 128u * shape + 2u * uint(b.x + 4 * b.z + 16 * b.y);
    return uvec2(world_voxels.data[at], world_voxels.data[at + 1u]);
}
bool lumarisBrickSolid(uvec2 brick, ivec3 p) {
    int bit = (p.x & 3) + 4 * (p.z & 3) + 16 * (p.y & 3);
    return ((brick[bit >> 5] >> (bit & 31)) & 1u) != 0u;
}
// Is this sixteenth of the block solid? p: 0..15 from the block's lowest corner.
bool voxelShapeSolid(uint shape, ivec3 p) {
    return shape == SHAPE_WHOLE || (shape != SHAPE_EMPTY && lumarisBrickSolid(lumarisShapeBrick(shape, p), p));
}
// The 4 x 4 x 4 sixteenths around p in one read: bit x + 4 * z + 16 * y, each 0..3, the first 32 bits in .x.
uvec2 voxelShapeBits(uint shape, ivec3 p) {
    return shape == SHAPE_WHOLE ? uvec2(~0u) : shape == SHAPE_EMPTY ? uvec2(0u) : lumarisShapeBrick(shape, p);
}
#elif defined(LUMARIS_VOXEL_SHAPE_OFF)
// "shape" is off for now: every block fills its cell, as for traceWorld
uint worldVoxelShape(ivec3 blockPos) { return (worldVoxel(blockPos).flags & VOXEL_BLOCK) != 0u ? SHAPE_WHOLE : SHAPE_EMPTY; }
bool voxelShapeSolid(uint shape, ivec3 p) { return shape != SHAPE_EMPTY; }
uvec2 voxelShapeBits(uint shape, ivec3 p) { return uvec2(shape != SHAPE_EMPTY ? ~0u : 0u); }
#else
// the error for using it names what is missing
#define worldVoxelShape worldVoxelShape_needs_shape_in_world_voxels
#endif
int worldLightCount() { return world_voxels.origin.w; }
int worldLightTotal() { return world_voxels.size.w; }
ivec3 worldLightBlock(int index) {
    ivec3 n = world_voxels.size.xyz >> 4;
    uint p = world_voxels.data[n.x * n.y * n.z + index];
    return world_voxels.origin.xyz + ivec3((uvec3(p) >> uvec3(0, 8, 16)) & 255u);
}
#endif
