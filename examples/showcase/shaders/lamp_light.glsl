#ifndef AMBER_LAMP_LIGHT_GLSL
#define AMBER_LAMP_LIGHT_GLSL
#include "shaders/lamps.glsl"
// The lamps that reach a point, and their light there without shadows.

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
    return 6 * (cell.x + size.x * (cell.z + size.z * cell.y));
}

// The lamps of that cell, a bit for each place in its list.
uint lampsListed(int near) {
    return near < 0 ? 0u : lampCell[near + 4].w;
}

// Those of them that are not behind every surface with normal n in the cell.
uint lampsFacing(int near, vec3 n) {
    if (near < 0) return 0u;
    uvec3 a = lampCell[near + 4].xyz, b = lampCell[near + 5].xyz;
    return (n.x < 0.0 ? a.x : n.x > 0.0 ? a.y : 0u) | (n.y < 0.0 ? a.z : n.y > 0.0 ? b.x : 0u) | (n.z < 0.0 ? b.y : n.z > 0.0 ? b.z : 0u);
}

// The number of the lamp at place k of the list.
int lampListed(int near, int k) {
    return int(lampCell[near + (k >> 3)][(k >> 1) & 3] >> (16 * (k & 1)) & 0xffffu);
}

// Goes through the lamps of `left` (taken out one by one), then all the carried ones; -1 after the last. k: start with -1, then the place of
// the lamp in the list, CELL_LAMPS and up for a carried one.
int nextLamp(int near, inout uint left, inout int k) {
    if (left != 0u) {
        k = findLSB(left);
        left &= left - 1u;
        return lampListed(near, k);
    }
    k = max(k + 1, CELL_LAMPS);
    int c = k - CELL_LAMPS;
    return c < carriedCount ? LAMPS + c : -1;
}

// Light of lamp i on a surface at p with normal n, without its colour. thin: leaves and grass, lit from both sides.
float lampOn(int i, LampNow lamp, vec3 p, vec3 n, bool thin) {
    vec3 d = ((lamp.colour & LAMP_IS_PORTAL) == 0u ? lamp.at.xyz : lampPoint(i, lampAt[i], p)) - p;
    float ndl = dot(n, d);
    float r2 = dot(d, d);
    float x = r2 * lamp.range;  // the same as lampFalloff
    if (x >= 1.0 || ndl <= 0.0 && !thin) return 0.0;
    ndl *= inversesqrt(max(r2, 1e-4));
    // a lamp stands low and lights the floor at a glancing angle; the curve keeps that light, and with it the shadows, visible
    ndl = thin ? mix(max(ndl, 0.0), 0.5 + 0.5 * abs(ndl), 0.7) : 0.95 * sqrt(ndl);
    float window = 1.0 - x * x;
    return lamp.at.w * window * window * ndl / (1.0 + 0.12 * r2);
}

// The part of its light at p in each of the three channels.
vec3 lampColours(int i, LampNow lamp, vec3 p) {
    if ((lamp.colour & LAMP_STAINED) != 0u) {
        // from the three sides of its block that p can see, each as much as it faces p; a closed one gives nothing
        vec3 away = p - vec3(lampBlock[i].xyz) - 0.5;
        vec4 sum = vec4(0.0);
        for (int axis = 0; axis < 3; axis++) {
            vec4 side = unpackSide(lampSide[6 * i + 2 * axis + (away[axis] > 0.0 ? 1 : 0)]);
            sum += vec4(side.rgb, 1.0) * (side.a * away[axis] * away[axis]);
        }
        if (sum.a > 0.0) return sum.rgb / sum.a;
    }
    return unpackUnorm4x8(lamp.colour).rgb / LAMP_COLOURS;
}

// The colour of light given in those channels, and how strong it is.
vec3 lampColour(vec3 channels) {
    return glass_light == glass_light_off ? mat3(LIGHT_COLOUR[0], LIGHT_COLOUR[1], LIGHT_COLOUR[2]) * channels : channels;
}

// How much of the game's block light at p comes from the lamps of that cell and the carried ones, or from lamps like them: that light loses
// a level per block, counted along the axes.
float lampsExplain(int near, vec3 p, float blockLight, vec3 camera) {
    float known = 0.0;
    uint left = lampsListed(near);
    for (int k = -1, i; known < 1.0 && (i = nextLamp(near, left, k)) >= 0;) {
        vec3 d = abs(lampNow[i].at.xyz - p);
        uint colour = lampNow[i].colour;
        // every block of a portal shines in the game
        if ((colour & LAMP_IS_PORTAL) != 0u) d = max(d - max(lampHalf(i, lampAt[i].w) - 0.5, vec3(0.0)), vec3(0.0));
        float level = float(colour >> 24 & 15u) - (d.x + d.y + d.z) - 15.0 * blockLight;
        if (level > -3.5) known = max(known, lampFade(lampNow[i].at.xyz, camera) * smoothstep(-3.5, -1.0, level));
    }
    return known;
}

// A point of the lamp to look at from p. The light of a full block comes out of its open sides: the point is a little in front of one
// of them, past a carpet or in the gap under a raised slab.
vec3 pointOn(int i, vec3 p, vec2 u) {
    vec4 lamp = lampOf(i);
    ivec4 block = lampPlace(i);
    vec3 at = lamp.xyz;
    if (isPortal(lamp.w)) {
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

// Does the light of lamp i get past the blocks to p (in blocks from worldVoxelOrigin())? o: p relative to the camera.
bool blocksLet(int i, vec3 p, vec3 o, vec3 d, float reach, bool thin) {
    ivec4 block = lampPlace(i);
    float open = beforeLamp(block, p, d, reach);
    if (thin) {
        // plants stand a little off the middle of their block, their shape does not: start where the ray leaves the block
        vec3 f = fract(p);
        vec3 out_ = (mix(vec3(0.0), vec3(1.0), greaterThan(d, vec3(0.0))) - f) / mix(d, vec3(1e-6), lessThan(abs(d), vec3(1e-6)));
        float skip = min(out_.x, min(out_.y, out_.z)) + 0.001;
        o += d * skip;
        open -= skip;
    }
    if (open <= 0.0) return true;
    WorldHit hit;
    return !traceWorldShapes(o, d, open, VOXEL_BLOCK, hit) || all(equal(hit.block, block.xyz + worldVoxelOrigin()));
}
#endif
