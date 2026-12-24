#ifndef AMBER_CHIPS_GLSL
#define AMBER_CHIPS_GLSL
// Chips of blocks, in place of the game's flat crumbs: small boxes with the block's texture. chips.comp moves them and lists those to
// draw; the terrain and shadow passes draw them together with the leaves (litter.glsl), so they are lit and cast shadows like blocks.

const int CHIP_SLOTS = 2048;  // a power of two

struct Chip {
    ivec4 block;     // xyz: the block it is in, w: colour the texture is multiplied with (RGBA 8)
    vec4  offset;    // xyz: its lowest point inside that block, w: seconds left (0: free)
    vec4  velocity;  // xyz: blocks per second, w: 1 when it lies still
    vec4  turn;      // quaternion
    vec4  uv;        // its piece of the block atlas
    vec3  extent;    // half its size, blocks
    uint  look;      // block group (16 bits), block light (8), sky light (8)
};

vec4 turnTimes(vec4 a, vec4 b) {
    return vec4(a.w * b.xyz + b.w * a.xyz + cross(a.xyz, b.xyz), a.w * b.w - dot(a.xyz, b.xyz));
}

vec3 turned(vec4 q, vec3 v) {
    return v + 2.0 * cross(q.xyz, cross(q.xyz, v) + q.w * v);
}
#endif
