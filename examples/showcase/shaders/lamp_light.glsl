#ifndef AMBER_LAMP_LIGHT_GLSL
#define AMBER_LAMP_LIGHT_GLSL
#include "shaders/lamps.glsl"
// The lamps that reach a point, and their light there without shadows.
layout(std430) readonly buffer lamps { int lampCount; int lampPad[3]; vec4 lampAt[LAMPS]; ivec4 lampBlock[LAMPS]; uint lampSide[6 * LAMPS]; };
layout(std430) readonly buffer lamp_cells { uvec4 lampCell[]; };
layout(std430) readonly buffer lamp_casters {
    int carriedCount;
    int casterCount;
    int casterPad[2];
    vec4 carriedAt[CARRIED];
    ivec4 carriedBlock[CARRIED];
    vec4 casterBox[2 * CASTERS];
    uint casterMask[];
};

vec4 lampOf(int i) {
    return i < LAMPS ? lampAt[i] : carriedAt[i - LAMPS];
}

// Where lamp_cells keeps the lamps of the cell around p (in blocks from worldVoxelOrigin()), -1 outside the volume.
int lampsNear(vec3 p) {
    ivec3 size = worldVoxelSize() / LAMP_CELL;
    ivec3 cell = ivec3(floor(p / float(LAMP_CELL)));
    if (any(lessThan(cell, ivec3(0))) || any(greaterThanEqual(cell, size))) return -1;
    return 2 * (cell.x + size.x * (cell.z + size.z * cell.y));
}

// The k-th lamp that reaches the point, or -1 after the last. The placed ones come first, then all the carried ones.
int nextLamp(int near, inout int k) {
    if (k < CELL_LAMPS && near >= 0) {
        uint i = (lampCell[near + (k >> 4)][(k >> 2) & 3] >> (8 * (k & 3))) & 255u;
        if (i != 255u) {
            k++;
            return int(i);
        }
    }
    k = max(k, CELL_LAMPS);
    int c = k - CELL_LAMPS;
    k++;
    return c < carriedCount ? LAMPS + c : -1;
}

// Lamps near the edge of the voxel volume fade out: the ones beyond it are not known, and their light comes from the game's.
float lampFade(vec3 at, vec3 camera) {
    vec3 d = abs(at - camera);
    return 1.0 - smoothstep(30.0, 38.0, max(d.x, max(d.y, d.z)));
}

// Light of a lamp on a surface at p with normal n, without its colour. thin: leaves and grass, lit from both sides.
float lampOn(vec4 lamp, vec3 p, vec3 n, bool thin, vec3 camera) {
    vec3 d = lamp.xyz - p;
    float ndl = dot(n, d);
    if (ndl <= 0.0 && !thin) return 0.0;
    float r2 = dot(d, d);
    float light = lampFalloff(lamp.w, r2);
    if (light <= 0.0) return 0.0;
    ndl /= sqrt(max(r2, 1e-4));
    // a lamp stands low and lights the floor at a glancing angle; the curve keeps that light, and with it the shadows, visible
    ndl = thin ? mix(max(ndl, 0.0), 0.5 + 0.5 * abs(ndl), 0.7) : 0.95 * sqrt(max(ndl, 0.0));
    return light * ndl * lampFade(lamp.xyz, camera);
}

// The part of a lamp's light at p in each of the three channels.
vec3 lampChannels(int i, vec4 lamp, vec3 p) {
    bool cool = lamp.w < 0.0;
    if (glass_light == glass_light_off) return cool ? vec3(0.0, 1.0, 0.0) : vec3(1.0, 0.0, 0.0);
    vec3 own = cool ? LAMP_COLD : LAMP_WARM;
    if (i >= LAMPS || fract(abs(lamp.w)) == 0.0) return own;
    // from the three sides of its block that p can see, each as much as it faces p; a closed one gives nothing
    vec3 away = p - vec3(lampBlock[i].xyz) - 0.5;
    vec4 sum = vec4(0.0);
    for (int axis = 0; axis < 3; axis++) {
        vec4 side = unpackSide(lampSide[6 * i + 2 * axis + (away[axis] > 0.0 ? 1 : 0)]);
        sum += vec4(side.rgb, 1.0) * (side.a * away[axis] * away[axis]);
    }
    return sum.a > 0.0 ? sum.rgb / sum.a : own;
}

// The colour of light given in those channels, and how strong it is.
vec3 lampColour(vec3 channels) {
    return glass_light == glass_light_off ? LAMP_WARM * channels.r + LAMP_COLD * channels.g : channels;
}

float lampStrength(vec3 channels) {
    return glass_light == glass_light_off ? channels.r + channels.g : dot(channels, LAMP_STRENGTH);
}

// How much of the game's block light at p comes from this lamp or one like it: that light loses a level per block, counted along the axes.
float lampExplains(vec4 lamp, vec3 p, float blockLight, vec3 camera) {
    vec3 d = abs(lamp.xyz - p);
    float level = floor(abs(lamp.w)) - (d.x + d.y + d.z) - 15.0 * blockLight;
    return level > -3.5 ? lampFade(lamp.xyz, camera) * smoothstep(-3.5, -1.0, level) : 0.0;
}
#endif
