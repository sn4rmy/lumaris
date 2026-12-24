#ifndef AMBER_BOUNCE_READ_GLSL
#define AMBER_BOUNCE_READ_GLSL
#include "shaders/bounce.glsl"
layout(std430) readonly buffer bounce { uint bounceCells[]; };

// The bounced light on a surface with normal n; at: half a block in front of it, in blocks from the lowest corner of the camera's block.
// The cells around it are mixed by distance; those inside something solid are not there, so nothing leaks through a wall. a: 0 when none
// of them is known yet.
vec4 bouncedLight(vec3 at, vec3 n) {
    vec3 q = at - 0.5;
    vec3 low = floor(q + 0.02);  // in front of a block's face only one layer of cells counts
    vec3 f = q - low;
    f = mix(max(f, vec3(0.0)), vec3(0.0), lessThan(f, vec3(0.02)));
    vec3 share = n * n;
    uvec3 side = uvec3(2, 4, 6) + uvec3(greaterThan(n, vec3(0.0)));
    ivec3 first = frame.cameraBlock.xyz + ivec3(low);
    vec4 sum = vec4(0.0);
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
            if (share[axis] > 0.004) light += share[axis] * unpackLight(bounceCells[cell + side[axis]]);
        }
        sum += w * vec4(light, 1.0);
    }
    return sum.a > 0.0 ? vec4(sum.rgb / sum.a, 1.0) : vec4(0.0);
}

// Near the edge of the voxels, which is at least 40 blocks away, the light of the sky as it is without all this takes over.
float bounceFade(vec3 relative) {
    vec3 d = abs(relative);
    return 1.0 - smoothstep(29.0, 38.5, max(d.x, max(d.y, d.z)));
}
#endif
