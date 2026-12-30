#ifndef LUMARIS_PLAYER_GLSL
#define LUMARIS_PLAYER_GLSL
layout(set = 0, binding = 5, std140) uniform LumarisPlayer {
    vec4  look;           // xyz: unit vector where the player looks, world axes; not the camera's while it looks at the player
    ivec4 targetBlock;    // xyz: the block the player aims at, w: 1 while one is in reach, 0 otherwise
    ivec2 heldItem;       // item groups of the main hand and the off hand (item_<name>), 0 for none
    int   targetBlockId;  // block group of the block aimed at (block_<name>), 0 for none
    int   flags;          // PLAYER_..., see playerIs
    float health;         // 0..1 of maxHealth
    float maxHealth;      // two for every heart, normally 20
    float hunger;         // 0..1, 1 = not hungry
    float air;            // 0..1, 1 = all of it
    float armor;          // 0..1, 1 = a full bar
    float hurt;           // 1 right after damage, 0 half a second later
} player;

const int PLAYER_SURVIVAL = 1;        // survival or adventure: hearts and hunger are shown
const int PLAYER_SPECTATOR = 2;
const int PLAYER_SNEAKING = 4;
const int PLAYER_SPRINTING = 8;
const int PLAYER_SWIMMING = 16;
const int PLAYER_GLIDING = 32;        // with an elytra
const int PLAYER_ON_GROUND = 64;
const int PLAYER_RIDING = 128;
const int PLAYER_SLEEPING = 256;
const int PLAYER_IN_WATER = 512;      // any part of the player; frame.cameraFluid is about the camera
const int PLAYER_IN_LAVA = 1024;
const int PLAYER_BURNING = 2048;
const int PLAYER_INVISIBLE = 4096;
const int PLAYER_LEFT_HANDED = 8192;
const int PLAYER_HUD_HIDDEN = 16384;  // F1

// playerIs(PLAYER_SNEAKING); of several, added up: whether any of them is true
bool playerIs(int flag) {
    return (player.flags & flag) != 0;
}
#endif
