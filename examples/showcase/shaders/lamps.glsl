#ifndef AMBER_LAMPS_GLSL
#define AMBER_LAMPS_GLSL
#include <lumaris_trace.glsl>
#include "shaders/common.glsl"
#include "shaders/lamp_gain.glsl"
// Lamps that cast shadows. `lamps` picks the lamps out of the light list of world_voxels and finds where in its block each one shines
// from, `lamp_cells` notes for every 4-block cell of the volume which lamps reach it (both only when the world changes),
// `lamp_casters` adds the lights entities carry and the bodies near lamps, `lamp_sight` finds out which of those are lit (both every
// frame). `lamp_rays` then sends one ray per pixel to a lamp picked by how much it gives there and notes in `lamp_memory` which lamps are
// seen from where, lamp_resolve and lamp_filter average the answers, and lamp_filter multiplies the light the lamps would give without
// shadows (lamp_light.glsl) by the part that arrives, for the lighting pass.
//
// All of that has three channels. With glass_light they are the red, green and blue of the light, so between a lamp behind red glass and
// one behind blue a post has a blue and a red shadow. With it off they are the warm lamps, the cool ones and the violet portals.
//
// Positions of lamps are in blocks from worldVoxelOrigin(), so what is worked out once stays right while the camera moves.

//
// A lamp is two vectors. The first is all that is needed to work out its light: xyz the middle of the light, w what packLamp() makes of its
// level, its kind (LIGHT_), whether there is stained glass beside it (lampSide has its colours then) and whether it is a portal. The second
// is for the ray: xyz the block it is in, w half its size in 1/256 block (how soft its shadows are) and, for a lamp that fills its block
// (glowstone), LAMP_WHOLE and its open sides from bit 16 on. A portal is one lamp, however large: a flat one, w is the axis it is flat
// along and from bits 2 and 7 on its size along the two others.
const int LAMP_WHOLE = 0x8000;
const int LAMP_PORTAL = 0x4000;
const float PORTAL_EDGE = 1.2;  // blocks: its light counts as coming from the nearest point that is this far inside
const int LAMPS = 1023;       // placed lamps: a base of players with its cellars has hundreds, and one that is left out loses its shadows
const int CARRIED = 8;        // lamps carried by entities, numbers LAMPS and up
const int CASTERS = 32;       // entities that cast shadows
const int LAMP_CELL = 4;
const int CELL_LAMPS = 32;    // lamps a cell remembers
// What stands in the light, by the size of its box: a boat or a falling block fills it, an animal is about as wide from every side, and
// what is tall and thin has shoulders and a head: players, zombies, villagers.
const float BODY_BOX = 0.0, BODY_ROUND = 1.0, BODY_PERSON = 2.0;

// Where a block has changed, shadows of lamps may have: for this many frames the pixels whose light passes there ask every time, and the
// memory learns faster.
const int AWAKE = 90;
const int CHANGES = 32;       // places it can keep apart
const float LAMP_REACH = 13.0;  // blocks, of the brightest lamp

// Lumaris makes them readonly in the passes that only read them ("access": "read" in pack.json).
layout(std430) buffer lamps {
    int lampCount;
    int lampsMade;      // the frame in which the lamps were last looked for: when a block changes and when the volume moves on with the camera
    int volumeMoved;    // the frame of the latter
    int allChanged;     // the frame in which anything may have changed
    uint changesRead;   // how far world_changes has been read
    uint changeNext;
    int lampsPad[2];
    ivec4 lampsOrigin;
    ivec4 changeBox[2 * CHANGES];  // the lowest block that changed and the frame, the highest one and 1 when it is a lamp that came or went
    vec4 lampAt[LAMPS];
    ivec4 lampBlock[LAMPS];
    uint lampSide[6 * LAMPS];
};
// Six for each cell: the numbers of its lamps, 16 bits each, in the first four; in the others a bit for each of them that can light a
// surface facing -x +x -y | +y -z +z, and last (w of the fifth) one for each lamp there is.
layout(std430) buffer lamp_cells { uvec4 lampCell[]; };
// What the passes need of a lamp for every pixel, worked out once a frame.
struct LampNow {
    vec4 at;      // the middle of its light; w: how bright it is, less near the edge of the volume
    float range;  // 1 / the squared distance its light reaches
    uint colour;  // how much it gives in each of the three channels (packUnorm4x8 of LAMP_COLOURS times that), from bit 24 on its level and the bits below
    uint bodies;  // which bodies of lamp_casters its light meets, a bit each (lamp_sight)
    uint mark;    // its block, for lamp_memory
};
// has a size (lampPoint), glass beside it (lampColours), shines from more than the middle of its block
const uint LAMP_IS_PORTAL = 0x40000000u, LAMP_STAINED = 0x20000000u, LAMP_WIDE = 0x10000000u;
const float LAMP_COLOURS = 1.0 / 1.2;

layout(std430) buffer lamp_casters {
    uint lampGroups[3];
    int carriedCount;
    int casterCount;
    int idleFrames;
    uint carriedMoves;            // a bit for each carried lamp that is not where it was in the last frame
    uint movingBodies;            // a bit for each body that moves or turns
    int steady;                   // frames since a lamp has come or gone
    uint recentChanges;           // a bit for each place of changeBox where blocks have changed in the last AWAKE frames
    uint recentLamps;             // the same for lamps that came or went
    float openSky;                // how bright the light of the open sky is on the ground (skyOn)
    vec4 carriedAt[CARRIED];
    ivec4 carriedBlock[CARRIED];
    vec4 casterBox[2 * CASTERS];  // lowest corner relative to the camera and what it is (BODY_), highest corner and where it looks
    vec4 casterSpace[2 * CASTERS];  // the same box with the way it came in the last half second and its arms, w: 1 when it moves or turns
    uint lampChanges[LAMPS + 1];  // for each placed lamp those of recentChanges its light can meet
    uint bodiesNear[LAMPS + CARRIED + 1];  // for each lamp the bodies its light would meet if there were no walls, a bit each
    LampNow lampNow[];
};

const float PORTAL_MARK = 64.0;

float packLamp(float level, int kind, bool stained, bool portal) {
    return level + float(16 * kind) + (stained ? 0.5 : 0.0) + (portal ? PORTAL_MARK : 0.0);
}

float lampLevel(float w) {
    return float(int(w) & 15);
}

int lampKind(float w) {
    return (int(w) >> 4) & 3;
}

bool isStained(float w) {
    return fract(w) != 0.0;
}

bool isPortal(float w) {
    return w >= PORTAL_MARK;
}

// Half the size of a lamp to each side: 0 for all but portals.
vec3 lampHalf(int i, float w) {
    if (!isPortal(w)) return vec3(0.0);
    int size = lampBlock[i].w, axis = size & 3;
    vec3 h = vec3(0.0);
    h[(axis + 1) % 3] = 0.5 * float(size >> 2 & 31);
    h[(axis + 2) % 3] = 0.5 * float(size >> 7 & 31);
    return h;
}

// The point of lamp i its light on p comes from.
vec3 lampPoint(int i, vec4 lamp, vec3 p) {
    if (!isPortal(lamp.w)) return lamp.xyz;
    vec3 h = max(lampHalf(i, lamp.w) - PORTAL_EDGE, vec3(0.0));
    return clamp(p, lamp.xyz - h, lamp.xyz + h);
}

float mean3(vec3 c) {
    return (c.r + c.g + c.b) / 3.0;
}

// How much light a pane of this colour (as in the atlas) lets through: all of it from a medium brightness on, two thirds in brown
// glass, a third in gray, a fifth in black (the least). The square makes the light look about as dark on the screen as the glass does.
float glassPasses(vec3 glass) {
    float bright = min(2.0 * max(glass.r, max(glass.g, glass.b)), 1.0);
    return max(bright * bright, 0.2);
}

// The colour of the light on one side of a lamp in 32 bits; a: 0 on a side that is closed.
uint packSide(vec4 c) {
    return packUnorm4x8(vec4(sqrt(0.5 * c.rgb), c.a));
}

vec4 unpackSide(uint side) {
    vec4 c = unpackUnorm4x8(side);
    return vec4(2.0 * c.rgb * c.rgb, c.a);
}

// The sides of a block, in this order: -x +x -y +y -z +z.
const ivec3 SIDE[6] = ivec3[](ivec3(-1, 0, 0), ivec3(1, 0, 0), ivec3(0, -1, 0), ivec3(0, 1, 0), ivec3(0, 0, -1), ivec3(0, 0, 1));

// Does a block of this shape stop light on side s? Its shape has to close the whole side and be thicker than a carpet, a door or a
// trapdoor: those let light through in the game, and people hide lamps under them. Half a slab does stop it.
bool sideClosed(uint shape, int s) {
    if (shape == SHAPE_EMPTY) return false;
    if (shape == SHAPE_WHOLE) return true;
    const ivec2 spots[5] = ivec2[](ivec2(8, 8), ivec2(2, 2), ivec2(13, 13), ivec2(2, 13), ivec2(13, 2));
    int axis = s >> 1;
    for (int i = 0; i < 5; i++) {
        ivec3 p;
        p[axis] = (s & 1) == 0 ? 5 : 10;
        p[(axis + 1) % 3] = spots[i].x;
        p[(axis + 2) % 3] = spots[i].y;
        if (!voxelShapeSolid(shape, p)) return false;
    }
    return true;
}

// The camera, in blocks from worldVoxelOrigin().
vec3 cameraInVolume() {
    return vec3(frame.cameraBlock.xyz - worldVoxelOrigin()) + frame.cameraFract.xyz;
}

// Lamps near the edge of the voxel volume fade out: the ones beyond it are not known, and their light comes from the game's.
float lampFade(vec3 at, vec3 camera) {
    vec3 d = abs(at - camera);
    return 1.0 - smoothstep(30.0, 38.0, max(d.x, max(d.y, d.z)));
}

// How bright a lamp (its w) is at the squared distance r2, without its colour: soft near the flame, and gone a little before the
// game's light ends, which fades there anyway.
float lampFalloff(float level, float r2) {
    level = lampLevel(level);
    float x = r2 / (0.72 * level * level);
    if (x >= 1.0) return 0.0;
    float window = 1.0 - x * x;
    float power = level / 15.0;
    return power * power * window * window / (1.0 + 0.12 * r2);
}
#endif
