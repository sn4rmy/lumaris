#ifndef LUMARIS_WORLD_CHANGES
#define LUMARIS_WORLD_CHANGES
const uint CHANGE_SECTION = 1u, CHANGE_REMOVED = 2u, CHANGE_LIGHT_ADDED = 3u, CHANGE_LIGHT_REMOVED = 4u, CHANGE_RELIT = 5u;
layout(std430) readonly buffer world_changes {
    uint worldChangeHead;
    uint worldChangeFrameStart;
    uint worldChangeCapacity;
    uint lumarisChangePadding;
    ivec4 worldChangeOrigin;
    uvec4 worldChangeRecords[];
};
struct WorldChange {
    uint kind;
    // a section kind: section coordinates; a light kind: block coordinates
    ivec3 position;
    // a section kind: the changed blocks inside the section, 0..15
    ivec3 boxMin;
    ivec3 boxMax;
    // a light kind
    uint emission;
    uint groupId;
};
WorldChange worldChange(uint index) {
    uvec4 r = worldChangeRecords[index & (worldChangeCapacity - 1u)];
    WorldChange c;
    c.kind = r.w & 15u;
    c.position = ivec3(r.xyz);
    c.boxMin = ivec3((r.w >> 4) & 15u, (r.w >> 8) & 15u, (r.w >> 12) & 15u);
    c.boxMax = ivec3((r.w >> 16) & 15u, (r.w >> 20) & 15u, (r.w >> 24) & 15u);
    c.emission = (r.w >> 4) & 15u;
    c.groupId = r.w >> 8;
    return c;
}
// True when records from 'since' on were overwritten or are from another world: rebuild from world_voxels.
bool worldChangesLost(uint since) {
    return worldChangeHead - since > worldChangeCapacity;
}
#endif
