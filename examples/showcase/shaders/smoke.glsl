#ifndef AMBER_SMOKE_GLSL
#define AMBER_SMOKE_GLSL
// Smoke, in place of the game's: soft puffs that rise, meet the blocks and spread along them. smoke_start.comp makes them from the
// particles the game has just made, smoke_move.comp moves and lights them, smoke_sort.comp puts those in view in order from back to
// front, and smoke.vert and smoke.frag draw them over the translucent layer.
#include "shaders/random.glsl"

const int PUFF_SLOTS = 2048;  // a power of two

struct Puff {
    ivec4 block;     // xyz: the block it is in, w: colour (RGB 8) and how hot it starts (8)
    vec4  offset;    // xyz: its middle inside that block, w: age in seconds (below 0: it still waits)
    vec4  velocity;  // xyz: blocks per second, w: seconds it lasts (0: free)
    vec4  shape;     // x, y: radius at the start and at the end, z: how dense it is, w: how fast it rises
    vec4  roomLow;   // xyz: blocks from its middle to the nearest wall towards -x, -y, -z (at most PUFF_ROOM: none near), w: block light
    vec4  roomHigh;  // the same towards +x, +y, +z, w: sky light
};
const float PUFF_ROOM = 4.0;

// Free slots, as smoke_move found them. Two lists in turns: smoke_start takes from last frame's while the next one is made.
struct PuffsFree { uint count; uint taken; uint slots[PUFF_SLOTS]; };

// What the drawing needs of a puff. Light is what falls on it, without its own colour, in its middle and how it changes towards its sides
// along the axes of the world, for a side one radius away.
struct PuffLook {
    vec4 at;          // xyz: relative to the camera, w: radius
    vec4 low;         // xyz: roomLow, w: how much it hides through its middle (optical depth)
    vec4 high;        // xyz: roomHigh, w: heat
    vec4 colour;      // rgb: linear, w: age in seconds
    vec4 sun;         // rgb: colour of the sunlight there, w: how much of the sun reaches the middle
    vec4 sunSides;    // xyz: more of the sun towards that side
    vec4 lamp;        // rgb: light of the sky and of lamps, w: how much of its time is over, 0..1
    vec4 lampSides[3];
    vec4 air;         // the air in front (airInFront)
};
#endif
