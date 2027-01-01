#ifndef AMBER_NOW_GLSL
#define AMBER_NOW_GLSL
// What is the same for all pixels of a frame, worked out once by sky_now.comp. sky_light.glsl reads it, and with it the functions of
// atmosphere.glsl that would otherwise work it out for every pixel.

struct SkyNow {
    vec4 cold;     // rgb: tint away from the sun, a: strength of the light scattered once
    vec4 warm;     // rgb: tint towards the sun, a: how much air the sunlight goes through
    vec4 often;    // rgb: strength of the light scattered more than once
    vec4 dust;     // rgb: the glow around the sun
    vec4 onceLow;  // what skyAir() says for the horizon and all below it, where most of the land is seen
    vec4 oftenLow;
    vec4 night;    // rgb: the sky of the night, a: strength of the glow around the moon
    vec4 biome;    // rgb: colour of the biome's own sky, a: how much it counts
    vec4 game;     // rgb: the game's fog colour, a: how much the game's sky counts instead of the pack's
    vec4 gameTop;  // rgb: the game's sky colour, a: at which height of the sky it gives way to the fog colour
    vec4 gameLow;  // rgb: what glows below where there is no sun, a: how far down that is, 0 without it
    vec4 place;    // rgb: the light every surface gets without the sky and without lamps (placeLights)
    vec4 lava;     // rgb: what the lava below adds on those that face down
};

struct AirNow {
    vec4 sun;      // rgb: sunColor(), a: noonFillNow()
    vec4 ambient;  // rgb: skyAmbient()
    vec4 glow;     // rgb: skyGlow()
    vec4 way;      // xy: skyGlowWay(), z: 1 with haze (hazeActive)
    vec4 haze;     // xy: hazeMedium()
    vec4 sea;      // xyz: fogSea()
    vec4 dim;      // for dimLift: x: how bright open ground is at noon, y: how much brighter it is now, both as powers of 2
    // under water (water.glsl)
    vec4 water;      // rgb: what it takes of light per block, a: how far the surface is above the camera
    vec4 waterDark;  // rgb: the same per block of depth
    vec4 waterSky;   // rgb: the light of the sky that it scatters, just below the surface, a: how much of the sky the camera sees, 0..1
    vec4 waterSun;   // rgb: that of the sun, a: how far its light goes for each block of depth
    vec4 waterSeen;  // for the next frame: x: 1 under water, y: the surface over the sea level, z: how much of the sky the water around sees
    vec4 farAir;     // the air over far land, 0 without such land (farMedium): x, y: thin air, z, w: mist that lies low
    vec4 edges;      // of the far land against the sky (skyline.glsl): x: light that rises more than this passes over all of them, y: how far they are
};

const int SKYLINE = 256;  // directions of the skyline

#ifdef READS_NOW
#ifdef LUMARIS_FEATURE_FAR_TERRAIN
layout(std430) readonly buffer sky_now { SkyNow now; AirNow airNow; vec4 skyline[SKYLINE]; };  // x: how far the edge is, y: how high over the camera, z: how sure
#else
layout(std430) readonly buffer sky_now { SkyNow now; AirNow airNow; };
#endif
#endif
#endif
