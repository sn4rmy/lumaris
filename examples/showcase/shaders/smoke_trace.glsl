#ifndef AMBER_SMOKE_TRACE_GLSL
#define AMBER_SMOKE_TRACE_GLSL
#include <lumaris_trace.glsl>
#include "shaders/plants.glsl"
// What holds smoke: everything solid, by its shape, and glass. Leaves, plants, torches and the fire it comes from let it through.

bool isPane(WorldVoxel v) {
    int group = int(v.groupId);
    return group == block_glass || group == block_panes;
}

bool letsSmoke(ivec3 block, WorldVoxel v) {
    int group = int(v.groupId);
    return group == block_leaves || isPlant(group) || (v.emission > 0u && worldVoxelShape(block) != SHAPE_WHOLE);
}

// Is there no room for smoke in the whole block?
bool holdsSmoke(ivec3 block) {
    WorldVoxel v = worldVoxel(block);
    return (v.flags & VOXEL_BLOCK) != 0u && !letsSmoke(block, v) && (isPane(v) || (v.flags & VOXEL_TRANSLUCENT) != 0u || worldVoxelShape(block) == SHAPE_WHOLE);
}

// The first thing that holds smoke on a short way from `from` along the unit vector `way`. normal: 0 when it starts inside.
bool smokeTrace(vec3 from, vec3 way, float reach, out float dist, out vec3 normal) {
    dist = reach;
    normal = vec3(0.0);
    bool met = false;
    WorldHit hit;
    // the picture of clear glass is mostly holes, and so is its shape
    if (traceWorld(from, way, reach, VOXEL_BLOCK, hit) && isPane(hit.voxel)) {
        dist = hit.distance;
        normal = hit.normal;
        met = true;
    }
    float gone = 0.0;
    for (int i = 0; i < 3 && gone < dist; i++) {
        vec3 at = from + way * gone;
        if (!traceWorldShapes(at, way, dist - gone, VOXEL_BLOCK | VOXEL_TRANSLUCENT, hit)) return met;
        if (!letsSmoke(hit.block, hit.voxel)) {
            dist = gone + hit.distance;
            normal = hit.normal;
            return true;
        }
        // on behind that block
        vec3 inside = at + frame.cameraFract.xyz + vec3(frame.cameraBlock.xyz - hit.block);
        vec3 leave = (step(0.0, way) - inside) / mix(way, vec3(1e-6), equal(way, vec3(0.0)));
        gone += max(min(leave.x, min(leave.y, leave.z)), 0.0) + 0.002;
    }
    return met;
}
#endif
