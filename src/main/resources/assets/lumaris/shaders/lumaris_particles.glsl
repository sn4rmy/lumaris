#ifndef LUMARIS_WORLD_PARTICLES
#define LUMARIS_WORLD_PARTICLES
const uint PARTICLE_BLOCK_ATLAS = 1u, PARTICLE_ITEM_ATLAS = 2u;
// A particle the game has made since the last frame.
struct WorldParticle {
    vec3 position;   // relative to the camera
    float size;      // half the side of the game's quad, in blocks; 0 for a particle without a picture
    vec3 velocity;   // blocks per tick
    float lifetime;  // ticks
    vec4 color;      // what the game multiplies the picture with
    vec4 uv;         // the picture in its atlas: min in xy, max in zw
    uint groupId;    // particle_<name>, 0 if the kind is in no group
    uint blockId;    // block_<name> of the block it is a piece of, or 0
    uint flags;
    uint light;
};
// Block and sky light, 0..1.
vec2 particleLight(WorldParticle p) { return vec2(p.light & 0xffu, (p.light >> 16) & 0xffu) / 240.0; }
layout(std430) readonly buffer world_particles {
    int worldParticleCount;
    int worldParticleTotal;
    ivec2 lumarisParticlePadding;
    WorldParticle worldParticles[];
};
#endif
