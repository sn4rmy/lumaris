#ifndef AMBER_DEBRIS_GLSL
#define AMBER_DEBRIS_GLSL
// What chips.comp and sparks.comp share: small things that fly, meet the blocks of the voxel volume and bounce off them.
//
// Both keep their things in a ring of slots. The particles the game has just made (world_particles) are dealt around the ring from where
// the last frame stopped, and every slot works out by itself which of them is its own, so one pass both starts and moves them. The place
// to go on from is kept twice, one to read and one to write, in turns.

uint debrisHash(uint x) {
    x ^= x >> 16; x *= 0x7feb352du;
    x ^= x >> 15; x *= 0x846ca68bu;
    x ^= x >> 16;
    return x;
}

float debrisRandom(inout uint state) {
    state = debrisHash(state + 0x9e3779b9u);
    return float(state >> 8) / 16777216.0;
}

vec3 debrisDirection(inout uint state) {
    float y = 2.0 * debrisRandom(state) - 1.0;
    float a = 6.2831853 * debrisRandom(state);
    return vec3(sqrt(1.0 - y * y) * vec2(cos(a), sin(a)), y).xzy;
}

vec3 debrisRelative(ivec3 block, vec3 offset) {
    return vec3(block - frame.cameraBlock.xyz) + offset - frame.cameraFract.xyz;
}

void debrisPlace(vec3 relative, out ivec3 block, out vec3 offset) {
    vec3 at = relative + frame.cameraFract.xyz;
    block = frame.cameraBlock.xyz + ivec3(floor(at));
    offset = fract(at);
}

const int MET_NOTHING = 0, MET_GROUND = 1, MET_WALL = 2, INSIDE_BLOCK = 3;

// Grass and flowers do not hold anything.
bool debrisTrace(vec3 from, vec3 way, float reach, out WorldHit hit) {
    return traceWorldShapes(from, way, reach, VOXEL_BLOCK, hit) && int(hit.voxel.groupId) != block_foliage;
}

// Moves a thing along its velocity (blocks per second) until it meets a block, which throws it back: `bounce` of its speed into the
// block, `slide` of its speed along it. Inside a block it waits, or with `leaves` flies on.
int debrisFly(inout ivec3 block, inout vec3 offset, inout vec3 velocity, float dt, float bounce, float slide, bool leaves) {
    float speed = length(velocity);
    vec3 move = velocity * dt;
    int met = MET_NOTHING;
    WorldHit hit;
    if (debrisTrace(debrisRelative(block, offset), velocity, speed * dt, hit)) {
        if (dot(hit.normal, hit.normal) == 0.0) {
            // a block was put on it, or the one it comes from is still in the voxels
            met = INSIDE_BLOCK;
            if (!leaves) return met;
        } else {
            vec3 n = normalize(hit.normal);
            move = velocity / speed * hit.distance + n * 0.004;
            float into = dot(velocity, n);
            velocity = (velocity - n * into) * slide - n * into * bounce;
            met = n.y > 0.5 ? MET_GROUND : MET_WALL;
        }
    }
    offset += move;
    ivec3 cells = ivec3(floor(offset));
    block += cells;
    offset -= vec3(cells);
    return met;
}
#endif
