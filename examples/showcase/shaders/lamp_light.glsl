#ifndef AMBER_LAMP_LIGHT_GLSL
#define AMBER_LAMP_LIGHT_GLSL
#include "shaders/lamps.glsl"
// The lamps that reach a point, and their light there without shadows.

const float LAMP_POWER = 3.4;
const float LAMP_LIMIT = 2.4;  // many lamps together come near this, so a hall full of torches does not burn out

vec4 lampOf(int i) {
    return i < LAMPS ? lampAt[i] : carriedAt[i - LAMPS];
}

ivec4 lampPlace(int i) {
    return i < LAMPS ? lampBlock[i] : carriedBlock[i - LAMPS];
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
float lampOn(int i, vec4 lamp, vec3 p, vec3 n, bool thin, vec3 camera) {
    vec3 d = lampPoint(i, lamp, p) - p;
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
    int kind = lampKind(lamp.w);
    if (glass_light == glass_light_off) return vec3(kind == LIGHT_WARM, kind == LIGHT_COOL, kind == LIGHT_VIOLET);
    vec3 own = LIGHT_COLOUR[kind];
    if (i >= LAMPS || fract(lamp.w) == 0.0) return own;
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
    return glass_light == glass_light_off ? mat3(LIGHT_COLOUR[0], LIGHT_COLOUR[1], LIGHT_COLOUR[2]) * channels : channels;
}

float lampStrength(vec3 channels) {
    return glass_light == glass_light_off ? channels.r + channels.g + channels.b : dot(channels, LAMP_STRENGTH);
}

// How much of the game's block light at p comes from this lamp or one like it: that light loses a level per block, counted along the axes.
float lampExplains(int i, vec4 lamp, vec3 p, float blockLight, vec3 camera) {
    // every block of a portal shines in the game
    vec3 d = max(abs(lamp.xyz - p) - max(lampHalf(i, lamp.w) - 0.5, vec3(0.0)), vec3(0.0));
    float level = lampLevel(lamp.w) - (d.x + d.y + d.z) - 15.0 * blockLight;
    return level > -3.5 ? lampFade(lamp.xyz, camera) * smoothstep(-3.5, -1.0, level) : 0.0;
}

// What makes light of the sum of what the lamps give, in those channels.
float lampGain(vec3 sum) {
    float all_ = LAMP_POWER * lampStrength(sum);
    return all_ > 1e-4 ? LAMP_POWER * LAMP_LIMIT * (1.0 - exp(-all_ / LAMP_LIMIT)) / all_ : 0.0;
}

// A point of the lamp to look at from p. The light of a full block comes out of its open sides: the point is a little in front of one
// of them, past a carpet or in the gap under a raised slab.
vec3 pointOn(int i, vec3 p, vec2 u) {
    vec4 lamp = lampOf(i);
    ivec4 block = lampPlace(i);
    vec3 at = lamp.xyz;
    if (lamp.w >= 64.0) {
        // of a portal, the part around the point the light is reckoned from
        int axis = block.w & 3;
        vec3 h = lampHalf(i, lamp.w) - 0.1;
        h[axis] = 0.0;
        vec3 middle = lampPoint(i, lamp, p);
        vec3 low = max(middle - PORTAL_EDGE, at - h), high = min(middle + PORTAL_EDGE, at + h);
        vec3 r = vec3(0.5);
        r[(axis + 1) % 3] = u.x;
        r[(axis + 2) % 3] = u.y;
        return mix(low, high, r);
    }
    if ((block.w & LAMP_WHOLE) == 0) {
        vec3 to = normalize(p - at);
        vec3 a = normalize(abs(to.y) < 0.9 ? vec3(to.z, 0.0, -to.x) : vec3(0.0, to.z, -to.y));
        vec3 b = cross(to, a);
        float r = float(block.w) / 256.0 * sqrt(u.x), t = 6.2831853 * u.y;
        return at + a * (r * cos(t)) + b * (r * sin(t));
    }
    vec3 centre = vec3(block.xyz) + 0.5;
    vec3 to = normalize(p - centre);
    int best = 0;
    float sum = 0.0;
    for (int s = 0; s < 6; s++) {
        if ((block.w & (0x10000 << s)) == 0) continue;
        float w = max(dot(vec3(SIDE[s]), to), 0.0) + 0.01;
        sum += w;
        float share = w / sum;
        if (u.x < share) {
            best = s;
            u.x /= share;
        } else {
            u.x = (u.x - share) / max(1.0 - share, 1e-4);
        }
    }
    vec3 side = vec3(SIDE[best]);
    vec3 a = side.yzx, b = side.zxy;
    return centre + side * 0.8 + (a * (u.x - 0.5) + b * (u.y - 0.5)) * 0.9;
}

// How far a ray from p along d has to look for blocks: it ends in front of the lamp's own, a torch does not shade itself.
float beforeLamp(ivec4 block, vec3 p, vec3 d, float reach) {
    if ((block.w & (LAMP_WHOLE | LAMP_PORTAL)) != 0) return reach;
    vec3 inverse = 1.0 / mix(d, vec3(1e-6), lessThan(abs(d), vec3(1e-6)));
    vec3 a = (vec3(block.xyz) - p) * inverse;
    vec3 nearest = min(a, a + inverse);
    return max(nearest.x, max(nearest.y, nearest.z)) - 0.002;
}
#endif
