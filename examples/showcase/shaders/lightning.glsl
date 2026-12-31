#ifndef AMBER_LIGHTNING_GLSL
#define AMBER_LIGHTNING_GLSL
// The pack's own lightning (forked_lightning): lightning.comp keeps the last strikes and how bright each of them is, lightning.vert gives
// them their shape. The light on the land, in the air and on the clouds is in shading.glsl.

const int STRIKES = 4;
struct Strike {
    vec4 at;         // where it hit the ground, relative to the camera, w: seconds since, below 0 while it waits for the first tick
    uint seed;       // of its shape: 1 + the id of the entity, 0 for a free place
    uint flashes;    // 1 if it lights up the world, 0 with the game's "Hide Lightning Flashes"
    float shine;     // how bright the channel is
    float branches;  // and its branches: only the first stroke goes through them
    float top;       // how far above the ground it comes out of the cloud
};

const float STRIKE_LASTS = 1.1;  // seconds until nothing is left to see

// Parts of a strike, each a straight piece of a jagged line: the channel, the glow around it, its branches and theirs.
const int CHANNEL = 160, GLOW = 40, BRANCHES = 12, BRANCH = 28, TWIGS = 16, TWIG = 12;
const int STRIKE_PARTS = CHANNEL + GLOW + BRANCHES * BRANCH + TWIGS * TWIG;  // 728
#endif
