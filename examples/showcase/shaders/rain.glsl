#ifndef AMBER_RAIN_GLSL
#define AMBER_RAIN_GLSL
#include <lumaris_voxels.glsl>
// Rain that knows the world. rain_tops finds what stops the rain in every column of the voxel volume, rain_map adds where water gathers;
// both run only when blocks change, and only while it is wet. From that map a surface knows whether rain falls on it (rainOn) and
// how much water stands there: the ground under a roof, a bridge or a tree stays dry, puddles fill hollows first and leave
// edges the water runs off. Beyond the volume sky light has to do. The including shader declares the map, `rainMap`, and `rainGround`, the
// unevenness of the ground (rain_ground.comp).
//
// A texel of the map: x the top of the cell that stops the rain (world y), y how well water stays there (0.5 on flat ground, 1 in a pit,
// 0 beside a drop), z the height of its surface in that cell (0..1), w what it is:
const float RAIN_UNKNOWN = 0.0, RAIN_FLAT = 1.0, RAIN_UNEVEN = 2.0, RAIN_LEAVES = 3.0, RAIN_WATER = 4.0, RAIN_SNOW = 5.0;

// How wet the ground is, 0..1. The pack knows the biome only where the camera is, so this fades out on the way into a desert or snow.
float groundWetness() {
    return frame.wetness * frame.climate.z;
}

float rainfall() {
    return frame.rain * frame.climate.z;
}

uint rainHash(uvec3 v) {
    uint h = v.x * 0x9E3779B1u ^ v.y * 0x85EBCA77u ^ v.z * 0xC2B2AE3Du;
    h ^= h >> 15; h *= 0x2C1B3C6Du;
    h ^= h >> 12; h *= 0x297A2D39u;
    return h ^ (h >> 15);
}

float rainRandom(uvec3 v) {
    return float(rainHash(v) >> 8) / 16777216.0;
}

vec2 groundPoint(vec3 relative) {
    return vec2(frame.cameraBlock.xz & 1023) + frame.cameraFract.xz + relative.xz;
}

vec2 groundAt(vec3 relative) {
    return imageLoad(rainGround, ivec2(floor(groundPoint(relative) * 16.0)) & 1023).rg;
}

// The map at a place, x and z in blocks from the corner of the camera's block. It has four texels to a block.
vec4 rainAt(vec2 p) {
    ivec2 at = ivec2(floor(p * 4.0)) + 4 * (frame.cameraBlock.xz - worldVoxelOrigin().xz);
    return any(lessThan(at, ivec2(0))) || any(greaterThanEqual(at, imageSize(rainMap))) ? vec4(0.0) : imageLoad(rainMap, at);
}

vec4 rainColumn(ivec2 offset) {
    return rainAt(vec2(offset) + 0.5);
}

// What the rain does to a surface. x: how much of it gets there, 1 under the open sky, 0 under a roof, with a ragged edge between.
// y: how much water stands there, 0..1, only with `pools` (level ground). `texel`: how bright the texture is there; water fills its dark
// cracks first. One look at the map answers both, two under a roof.
vec2 rainOn(vec3 relative, vec3 n, float skyLight, bool pools, float texel) {
    if (n.y < -0.1 || skyLight <= 0.0) return vec2(0.0);
    vec3 p = relative + frame.cameraFract.xyz;
    vec2 ground = groundAt(relative);
    float reaches = smoothstep(0.93, 0.99, skyLight);
    float pool = 0.5;
    float away = max(abs(p.x), abs(p.z));
    if (away < 40.0) {
        // a wall gets the rain that falls in front of it
        vec2 at = p.xz + 0.5 * n.xz;
        vec4 column = rainAt(at);
        if (column.w != RAIN_UNKNOWN) {
            float y = float(frame.cameraBlock.y) + p.y;
            float far = smoothstep(32.0, 40.0, away);
            // under the edge of a roof some rain blows in, here more and there less; what lies open is wet up to the foot of a wall
            bool open = y + 0.98 > column.x || y + 0.98 > rainAt(at + 0.8 * (ground.g - 0.5)).x;
            reaches = mix(open ? smoothstep(0.0, 0.3, skyLight) : 0.0, reaches, far);
            bool level = column.w == RAIN_FLAT && abs(column.x - 1.0 + column.z - y) < 0.1;
            pool = level ? mix(column.y, 0.5, far) : -1.0;
        }
    }
    if (!pools) return vec2(reaches, 0.0);
    float level = groundWetness();
    float amount = frame.options.puddle_amount;
    float depth = ground.r + 0.8 * (pool - 0.5) + 0.1 * (0.5 - texel) - (0.92 - 0.37 * level * amount);
    return vec2(reaches, smoothstep(0.0, 0.07, depth) * smoothstep(0.0, 0.2, level) * min(4.0 * amount, 1.0) * smoothstep(0.3, 0.8, reaches));
}

// Rings of raindrops on standing water, as the slope of its surface. Each layer is a lattice of cells; in a cell a drop falls somewhere,
// its ring widens and fades, and the next one falls elsewhere. In light rain most cells stay empty. (After the ripple layers in
// S. Lagarde's "Water drop 2b", 2013, computed here instead of baked into a texture.)
vec2 rainRings(vec3 relative, float reaches) {
    float dist = length(relative);
    float strength = rainfall() * reaches;
    float fade = 1.0 - smoothstep(9.0, 26.0, dist);
    if (strength * fade <= 0.0) return vec2(0.0);
    const vec4 LAYERS[4] = vec4[](vec4(0.50, 1.7, 0.0, 0.0), vec4(0.62, 1.45, 0.31, 0.67), vec4(0.41, 1.9, 0.73, 0.19), vec4(0.78, 1.25, 0.47, 0.41));
    vec2 p = groundPoint(relative);
    vec2 slope = vec2(0.0);
    for (int i = 0; i < 4; i++) {
        vec2 q = p / LAYERS[i].x + LAYERS[i].zw;
        uvec2 cell = uvec2(ivec2(floor(q)));
        float t = frame.time * LAYERS[i].y + rainRandom(uvec3(cell, 17 + i));
        uint drop = rainHash(uvec3(cell, uint(int(floor(t))) * 8u + uint(i)));
        if (float(drop & 255u) >= 256.0 * strength) continue;
        float life = fract(t);
        vec2 d = fract(q) - 0.32 - 0.36 * vec2((drop >> 8) & 255u, (drop >> 16) & 255u) / 255.0;
        float r = length(d);
        float x = (r - 0.27 * life) / 0.045;
        slope += d / max(r, 1e-3) * x * exp(-x * x) * (1.0 - life);
    }
    return 1.4 * fade * slope;
}
#endif
