#ifndef AMBER_LAMP_MEMORY_GLSL
#define AMBER_LAMP_MEMORY_GLSL
#include "shaders/lamps.glsl"
// What the rays have learned: how many of those to a lamp have arrived so far at each piece of a surface, 2 blocks wide. It knows blocks
// only, no bodies. Only lamp_rays uses it.
//
// A row for each piece of a surface, in it one number for each lamp of the cell (lamp_cells): a mark of whose it is from bit 20 on, the
// rays sent from bit 10 on, those that arrived below.
const uint ROWS = 65536u;
layout(std430) buffer lamp_memory {
    uint rowOwner[ROWS];  // whose row it is, from bit 12 on, and when it was last asked for, in 16 frames
    uint lampMemory[];
};
const uint REMEMBERED = 1000u;  // rays, then half of them are forgotten: blocks change

uint markOf(int lamp, uint surface) {
    return ((lampNow[lamp].mark ^ surface) * 0x9e3779b1u) >> 20;
}

// The row of a surface: one of four its hash allows, taken from whoever has not been seen for longest. Two that shared one would wipe
// out each other's numbers in every frame. The last row is for those that find all four in use.
uint rowOf(uint surface) {
    uint own = surface & 0xfffff000u, now = uint(frame.frameIndex) >> 4 & 4095u;
    uint oldest = 2u, best = ROWS, its = 0u;
    for (uint i = 0u; i < 4u; i++) {
        uint at = (surface + i * 17389u) % ROWS;
        uint e = rowOwner[at];
        if ((e & 0xfffff000u) == own) {
            if ((e & 4095u) != now) rowOwner[at] = own | now;
            return at;
        }
        uint age = e == 0u ? 4096u : (now - e) & 4095u;
        if (age > oldest) {
            oldest = age;
            best = at;
            its = e;
        }
    }
    if (best == ROWS) return ROWS;
    uint was = atomicCompSwap(rowOwner[best], its, own | now);
    return was == its || (was & 0xfffff000u) == own ? best : ROWS;
}

// The part of the light of a lamp that has arrived there so far, half of it when nothing is known.
float remembered(uint at, uint mark) {
    uint e = lampMemory[at];
    return e >> 20 == mark ? (float(e & 1023u) + 0.5) / (float(e >> 10 & 1023u) + 1.0) : 0.5;
}

// chance: of being written down, once 64 rays are known.
void remember(uint at, uint mark, bool arrived, float chance, uint luck) {
    uint e = lampMemory[at], sent = 0u, came = 0u;
    if (e >> 20 == mark) {
        sent = e >> 10 & 1023u;
        came = e & 1023u;
    }
    if (sent > 64u && float(luck >> 8) / 16777216.0 >= chance) return;
    if (sent >= REMEMBERED) {
        sent /= 2u;
        came /= 2u;
    }
    // when many write at once some rays are lost, which does no harm
    atomicCompSwap(lampMemory[at], e, mark << 20 | sent + 1u << 10 | came + uint(arrived));
}
#endif
