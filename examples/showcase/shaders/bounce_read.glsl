#ifndef AMBER_BOUNCE_READ_GLSL
#define AMBER_BOUNCE_READ_GLSL
#include "shaders/bounce.glsl"

const float SKY_KEPT = 0.15;   // the part of the game's sky light that stays under the bounced light, so closed rooms are not black
const float BOUNCE_AO = 0.6;  // how much of the game's corner shading stays with it: the cells know of whole blocks only

// One side of four cells in a square, mixed by g; a cell that is not there counts nothing. All are read before any is looked at: one wait
// for the memory instead of eight.
vec4 fourCells(ivec3 first, ivec3 u, ivec3 v, vec2 g, uint side) {
    uvec4 tag, cell;
    cell.x = bounceCell(first, tag.x);
    cell.y = bounceCell(first + u, tag.y);
    cell.z = bounceCell(first + v, tag.z);
    cell.w = bounceCell(first + u + v, tag.w);
    uvec4 state = uvec4(bounceCells[cell.x], bounceCells[cell.y], bounceCells[cell.z], bounceCells[cell.w]);
    cell += side;
    uvec4 light = uvec4(bounceCells[cell.x], bounceCells[cell.y], bounceCells[cell.z], bounceCells[cell.w]);
    vec4 w = vec4(1.0 - g.x, g.x, 1.0 - g.x, g.x) * vec4(vec2(1.0 - g.y), vec2(g.y));
    w *= vec4(bounceKnown(state.x, tag.x), bounceKnown(state.y, tag.y), bounceKnown(state.z, tag.z), bounceKnown(state.w, tag.w));
    return vec4(w.x * unpackLight(light.x) + w.y * unpackLight(light.y) + w.z * unpackLight(light.z) + w.w * unpackLight(light.w), w.x + w.y + w.z + w.w);
}

// The cells around a point mixed by distance; at: in blocks from the lowest corner of the camera's block. Those inside something solid are
// not there, so nothing leaks through a wall. The light is what a surface with normal n gets, or with `both` the mean of its two sides.
// a: how much of the air around has cells that know their light.
vec4 bouncedLight(vec3 at, vec3 n, bool both) {
    vec3 q = at - 0.5;
    vec3 low = floor(q + 0.02);  // in front of a block's face only one layer of cells counts
    vec3 f = q - low;
    f = mix(max(f, vec3(0.0)), vec3(0.0), lessThan(f, vec3(0.02)));
    vec3 share = n * n;
    uvec3 side = uvec3(2, 4, 6) + uvec3(greaterThan(n, vec3(0.0)));
    ivec3 first = frame.cameraBlock.xyz + ivec3(low);
    vec4 sum = vec4(0.0);
    int face = share.y > 0.996 ? 1 : share.x > 0.996 ? 0 : share.z > 0.996 ? 2 : -1;
    if (!both && face >= 0) {
        // most of the screen: one side of the four cells in front of the face of a block, of eight where it lies within its block, as on a slab
        ivec3 u = face == 0 ? ivec3(0, 1, 0) : ivec3(1, 0, 0), v = face == 2 ? ivec3(0, 1, 0) : ivec3(0, 0, 1);
        vec2 g = face == 0 ? f.yz : face == 1 ? f.xz : f.xy;
        uint s = face == 0 ? side.x : face == 1 ? side.y : side.z;
        for (int layer = 0; layer < 2; layer++) {
            float w = layer == 0 ? 1.0 - f[face] : f[face];
            if (w > 0.004) sum += w * fourCells(first, u, v, g, s);
            first[face]++;
        }
        return sum.a > 0.0 ? vec4(sum.rgb / sum.a, sum.a) : vec4(0.0);
    }
    for (int i = 0; i < 8; i++) {
        ivec3 o = ivec3(i & 1, (i >> 1) & 1, i >> 2);
        vec3 w3 = mix(1.0 - f, f, vec3(o));
        float w = w3.x * w3.y * w3.z;
        if (w < 0.004) continue;
        uint tag;
        uint cell = bounceCell(first + o, tag);
        if (!bounceKnown(bounceCells[cell], tag)) continue;
        vec3 light = vec3(0.0);
        for (int axis = 0; axis < 3; axis++) {
            if (share[axis] <= 0.004) continue;
            vec3 here = unpackLight(bounceCells[cell + side[axis]]);
            if (both) here = 0.5 * (here + unpackLight(bounceCells[cell + (side[axis] ^ 1u)]));
            light += share[axis] * here;
        }
        sum += w * vec4(light, 1.0);
    }
    return sum.a > 0.0 ? vec4(sum.rgb / sum.a, sum.a) : vec4(0.0);
}

// The light on side s of a block in the open, wherever it is.
vec3 farSide(uint s) {
    uint i = BOUNCE_OPEN + 3u * s;
    return vec3(uintBitsToFloat(bounceCells[i]), uintBitsToFloat(bounceCells[i + 1u]), uintBitsToFloat(bounceCells[i + 2u]));
}

// The light on a surface with normal n that is too far away for cells: what lies in the open gets, by the game's sky light.
vec3 farLight(vec3 n, float skyLight) {
    vec3 share = n * n;
    return (share.x * farSide(n.x > 0.0 ? 1u : 0u) + share.y * farSide(n.y > 0.0 ? 3u : 2u) + share.z * farSide(n.z > 0.0 ? 5u : 4u)) * skyLight * skyLight;
}

// The eye gets used to a dim room, this picture does not: what is darker than open ground is lifted by this much. Where the sky does not
// reach, open ground at noon is the measure, so that a cave with a torch looks the same by day and by night.
float dimLift(vec3 light, float skyLight) {
    float measure = airNow.dim.x + airNow.dim.y * skyLight;
    float lift = mix(0.4, 0.25, skyLight * skyLight);  // less in the open, where shade should look like shade
    return exp2(-lift * clamp(log2(max(luminance(light), 1e-12)) - measure, -7.966, 0.0));  // 0.004 to 1
}

// Near the edge of the voxels, which is at least 40 blocks away, the light of the sky as it is without all this takes over.
float bounceFade(vec3 relative) {
    vec3 d = abs(relative);
    return 1.0 - smoothstep(29.0, 38.5, max(d.x, max(d.y, d.z)));
}

// The soft light on a surface, in place of skyOn: from the cells in front of it, and far away as in the open. at: half a block in front of
// it; way: where it faces; plain: skyOn for it; near: 0..1, where cells count (bounceFade). a: how much of it is from cells, which know the
// light of lamps too.
vec4 softLight(vec3 at, vec3 way, vec3 plain, float skyLight, float ao, float near) {
    vec4 cells = near > 0.0 ? bouncedLight(at, way, false) : vec4(0.0);
    if (cells.a == 0.0) near = 0.0;
    vec3 soft = vec3(0.0);
    if (near > 0.0) soft = mix(cells.rgb * dimLift(cells.rgb, skyLight), plain, SKY_KEPT) * mix(1.0, ao, BOUNCE_AO);
    if (near < 1.0) soft = mix(mix(farLight(way, skyLight), plain, SKY_KEPT) * ao, soft, near);
    return vec4(soft, near);
}

// The same for glass, particles and translucent mobs: light falls through them, so from both sides, and at the point itself.
vec3 airyLight(vec3 relative, vec3 n, float skyLight, bool cells_) {
    vec3 plain = skyOn(n, skyLight);
    if (!bounced_light) return plain;
    vec3 light = 0.5 * (farLight(n, skyLight) + farLight(-n, skyLight));
    float near = cells_ ? bounceFade(relative) : 0.0;
    if (near > 0.0) {
        vec4 cells = bouncedLight(relative + frame.cameraFract.xyz, n, true);
        light = mix(light, cells.rgb * dimLift(cells.rgb, skyLight), near * smoothstep(0.0, 0.5, cells.a));
    }
    return mix(light, plain, SKY_KEPT);
}
#endif
