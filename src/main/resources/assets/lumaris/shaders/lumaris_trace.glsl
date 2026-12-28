#ifndef LUMARIS_TRACE
#define LUMARIS_TRACE
#include <lumaris.glsl>
#include <lumaris_voxels.glsl>
struct WorldHit {
    ivec3 block;
    vec3 normal;
    float distance;
    WorldVoxel voxel;
};
// Clips a ray in cells from the volume's corner to its size: the part [t, endT), the cell it starts in and the face it came through.
bool lumarisEnter(vec3 p, vec3 d, float reach, ivec3 size, out float t, out float endT, out ivec3 cell, out vec3 normal) {
    vec3 stepDir = sign(d);
    bvec3 parallel = equal(stepDir, vec3(0));
    vec3 delta = 1.0 / max(abs(d), vec3(1e-30));
    vec3 nearT = -p * stepDir * delta;
    vec3 farT = (vec3(size) - p) * stepDir * delta;
    vec3 entry = mix(min(nearT, farT), vec3(-1e30), parallel);
    vec3 exitT = mix(max(nearT, farT), vec3(1e30), parallel);
    t = max(0.0, max(entry.x, max(entry.y, entry.z)));
    endT = min(reach, min(exitT.x, min(exitT.y, exitT.z)));
    vec3 q = p + d * t;
    cell = clamp(ivec3(mix(floor(q), ceil(q) - 1.0, lessThan(d, vec3(0)))), ivec3(0), size - 1);
    normal = -stepDir * vec3(equal(entry, vec3(t)));
    for (int axis = 0; axis < 3; ++axis) {
        if (parallel[axis] && (p[axis] < 0.0 || p[axis] >= size[axis])) return false;
    }
    return t < endT;
}
// only air, or not loaded
bool lumarisNothingIn(uint section, uint mask) {
    return section == 0u || ((section & LUMARIS_SECTION_AIR) != 0u && (mask & VOXEL_LOADED) == 0u);
}
// Where the empty blocks around a cell end that a ray crosses at once: its section, or the cube of air that begins there.
void lumarisSectionAround(ivec3 cell, out ivec3 low, out ivec3 high) {
    low = cell & ~15;
    high = low + 15;
}
bool lumarisAirAhead(uint v, uint way, ivec3 stepDir, ivec3 cell, out ivec3 low, out ivec3 high) {
    int size = v >> 24 == LUMARIS_AIR_AHEAD ? 1 << ((v >> way) & 3u) : 1;
    low = max(cell - mix(ivec3(0), ivec3(size - 1), lessThan(stepDir, ivec3(0))), cell & ~15);
    high = min(cell + mix(ivec3(size - 1), ivec3(0), lessThan(stepDir, ivec3(0))), cell | 15);
    return size > 1;
}
// Which two bits of a cell of air are about the way of this ray.
uint lumarisWay(vec3 d) {
    return (d.x < 0.0 ? 0u : 2u) + (d.y < 0.0 ? 0u : 4u) + (d.z < 0.0 ? 0u : 8u);
}
// The ray goes on at once in the first cell behind the blocks from low to high, one of which it is in.
void lumarisSkip(vec3 p, vec3 d, ivec3 stepDir, vec3 delta, ivec3 low, ivec3 high, inout float t, inout ivec3 cell, inout vec3 normal, inout vec3 nextT) {
    bvec3 parallel = equal(stepDir, ivec3(0));
    bvec3 up = greaterThan(stepDir, ivec3(0));
    vec3 exitT = mix((vec3(mix(low, high + 1, up)) - p) * vec3(stepDir) * delta, vec3(1e30), parallel);
    t = min(exitT.x, min(exitT.y, exitT.z));
    bvec3 axes = equal(exitT, vec3(t));
    // along the other axes the ray is still between them, whatever rounding says
    ivec3 inside = clamp(ivec3(floor(p + d * t)), low, high);
    cell = mix(inside, mix(low - 1, high + 1, up), axes);
    normal = -vec3(stepDir) * vec3(axes);
    nextT = mix((vec3(cell + max(stepDir, ivec3(0))) - p) * vec3(stepDir) * delta, vec3(1e30), parallel);
}
bool traceWorld(vec3 origin, vec3 direction, float reach, uint mask, out WorldHit hit) {
    if (!(reach > 0.0) || dot(direction, direction) == 0.0) return false;
    vec3 d = normalize(direction);
    vec3 p = vec3(frame.cameraBlock.xyz - world_voxels.origin.xyz) + (frame.cameraFract.xyz + origin);
    ivec3 size = world_voxels.size.xyz;
    float t, endT;
    ivec3 cell;
    vec3 normal;
    if (!lumarisEnter(p, d, reach, size, t, endT, cell, normal)) return false;
    ivec3 stepDir = ivec3(sign(d));
    vec3 delta = 1.0 / max(abs(d), vec3(1e-30));
    vec3 boundary = vec3(cell) + max(vec3(stepDir), vec3(0));
    vec3 nextT = mix(abs(boundary - p) * delta, vec3(1e30), equal(stepDir, ivec3(0)));
    uint way = lumarisWay(d);
    ivec3 low, high;
    for (int i = 0; i < size.x + size.y + size.z; ++i) {
        if (t >= endT || any(lessThan(cell, ivec3(0))) || any(greaterThanEqual(cell, size))) break;
        uint section = lumarisSectionEntry(cell >> 4);
        if (lumarisNothingIn(section, mask)) {
            lumarisSectionAround(cell, low, high);
            lumarisSkip(p, d, stepDir, delta, low, high, t, cell, normal, nextT);
            continue;
        }
        ivec3 block = world_voxels.origin.xyz + cell;
        uint bits = world_voxels.data[(section & ~LUMARIS_SECTION_AIR) + lumarisVoxelIndex(cell)];
        WorldVoxel v = lumarisUnpackVoxel(bits);
        if ((v.flags & mask) != 0u) {
            hit = WorldHit(block, normal, t, v);
            return true;
        }
        if (lumarisAirAhead(bits, way, stepDir, cell, low, high)) {
            lumarisSkip(p, d, stepDir, delta, low, high, t, cell, normal, nextT);
            continue;
        }
        t = min(nextT.x, min(nextT.y, nextT.z));
        ivec3 axes = ivec3(equal(nextT, vec3(t)));
        cell += axes * stepDir;
        normal = -vec3(axes * stepDir);
        nextT += vec3(axes) * delta;
    }
    return false;
}
#ifdef LUMARIS_VOXEL_SHAPE
// One block of traceWorldShapes. p: the ray's start in sixteenths from the block's corner; t: where the ray is, in blocks, then where
// it hits; from: the face it came through, then the one it hits; leaving: the ray starts in this block.
bool lumarisHitShape(uint shape, vec3 p, vec3 d, bool leaving, inout float t, inout vec3 from) {
    ivec3 stepDir = ivec3(sign(d));
    bvec3 parallel = equal(stepDir, ivec3(0));
    vec3 inverse = vec3(stepDir) / max(abs(d), vec3(1e-30));
    float at = 16.0 * t;
    vec3 q = p + d * at;
    ivec3 cell = clamp(ivec3(mix(floor(q), ceil(q) - 1.0, lessThan(d, vec3(0)))), ivec3(0), ivec3(15));
    vec3 normal = from;
    for (int i = 0; i < 48; ++i) {
        // empty bricks of 4 sixteenths are crossed at once
        uvec2 brick = lumarisShapeBrick(shape, cell);
        bool some = (brick.x | brick.y) != 0u;
        bool solid = some && lumarisBrickSolid(brick, cell);
        // the solid a ray starts in does not count: a surface between two sixteenths must not hit itself
        leaving = leaving && solid;
        if (solid && !leaving) {
            t = at / 16.0;
            from = normal;
            return true;
        }
        int box = some ? 1 : 4;
        ivec3 low = cell & ~(box - 1);
        vec3 nextT = mix((vec3(low + box * max(stepDir, ivec3(0))) - p) * inverse, vec3(1e30), parallel);
        at = min(nextT.x, min(nextT.y, nextT.z));
        bvec3 axes = equal(nextT, vec3(at));
        // along the other axes the ray is still in the box, whatever rounding says
        ivec3 inside = clamp(ivec3(floor(p + d * at)), low, low + box - 1);
        cell = mix(inside, low + mix(ivec3(-1), ivec3(box), greaterThan(stepDir, ivec3(0))), axes);
        normal = -vec3(stepDir) * vec3(axes);
        if (any(notEqual(cell & 15, cell))) return false;
    }
    return false;
}
// Like traceWorld, but a block is hit where its shape is solid, to 1/16 block.
bool traceWorldShapes(vec3 origin, vec3 direction, float reach, uint mask, out WorldHit hit) {
    if (!(reach > 0.0) || dot(direction, direction) == 0.0) return false;
    vec3 d = normalize(direction);
    vec3 p = vec3(frame.cameraBlock.xyz - world_voxels.origin.xyz) + (frame.cameraFract.xyz + origin);
    ivec3 size = world_voxels.size.xyz;
    float t, endT;
    ivec3 cell;
    vec3 normal;
    if (!lumarisEnter(p, d, reach, size, t, endT, cell, normal)) return false;
    ivec3 stepDir = ivec3(sign(d));
    vec3 delta = 1.0 / max(abs(d), vec3(1e-30));
    vec3 boundary = vec3(cell) + max(vec3(stepDir), vec3(0));
    vec3 nextT = mix(abs(boundary - p) * delta, vec3(1e30), equal(stepDir, ivec3(0)));
    uint way = lumarisWay(d);
    ivec3 low, high;
    for (int i = 0; i < size.x + size.y + size.z; ++i) {
        if (t >= endT || any(lessThan(cell, ivec3(0))) || any(greaterThanEqual(cell, size))) break;
        uint section = lumarisSectionEntry(cell >> 4);
        if (lumarisNothingIn(section, mask)) {
            lumarisSectionAround(cell, low, high);
            lumarisSkip(p, d, stepDir, delta, low, high, t, cell, normal, nextT);
            continue;
        }
        ivec3 block = world_voxels.origin.xyz + cell;
        uint bits = world_voxels.data[(section & ~LUMARIS_SECTION_AIR) + lumarisVoxelIndex(cell)];
        WorldVoxel v = lumarisUnpackVoxel(bits);
        uint found = v.flags & mask;
        if (found != 0u) {
            // fluids and stained glass fill their cell
            uint shape = (found & (VOXEL_FLUID | VOXEL_TRANSLUCENT)) != 0u ? SHAPE_WHOLE : worldVoxelShape(block);
            float at = t;
            vec3 face = normal;
            if (shape == SHAPE_WHOLE || (shape != SHAPE_EMPTY && lumarisHitShape(shape, 16.0 * (p - vec3(cell)), d, i == 0, at, face))) {
                if (at >= endT) return false;
                hit = WorldHit(block, face, at, v);
                return true;
            }
        }
        if (lumarisAirAhead(bits, way, stepDir, cell, low, high)) {
            lumarisSkip(p, d, stepDir, delta, low, high, t, cell, normal, nextT);
            continue;
        }
        t = min(nextT.x, min(nextT.y, nextT.z));
        ivec3 axes = ivec3(equal(nextT, vec3(t)));
        cell += axes * stepDir;
        normal = -vec3(axes * stepDir);
        nextT += vec3(axes) * delta;
    }
    return false;
}
#elif defined(LUMARIS_VOXEL_SHAPE_OFF)
bool traceWorldShapes(vec3 origin, vec3 direction, float reach, uint mask, out WorldHit hit) {
    return traceWorld(origin, direction, reach, mask, hit);
}
#else
#define traceWorldShapes traceWorldShapes_needs_shape_in_world_voxels
#endif
#endif
