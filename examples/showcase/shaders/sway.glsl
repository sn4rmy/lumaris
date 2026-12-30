#ifndef AMBER_SWAY_GLSL
#define AMBER_SWAY_GLSL
#include "shaders/view.glsl"
// Plants in the wind. How far a point of a plant is from where it stands still depends only on where it is and on the time: the terrain
// and the shadow pass move the corners by it, and plant_motion.frag works out from it where a pixel was last frame.
//
// Gusts travel the way the clouds do, and what they reach leans over and swings. Grass, flowers and crops bend from the root up, leaves
// move as a whole and hardly at all, so that a crown stays in one piece. Where no sky is there is no wind.

const float SWAY_FADE = 72.0, SWAY_END = 112.0;  // blocks: beyond, it would be less than a pixel

// Waves on 1024 blocks along x and z, swings an hour. Whole numbers: wrappedPoint starts over every 1024 blocks and frame.time every hour.
// Two gusts 28 and 17 blocks long, the swinging of a plant along the wind and across it, 7.5 and 8.5, and the rustle of leaves, 6.
// Not shorter: only the corners of a plant are moved, and what lies between them would no longer be where plant_motion.frag thinks.
const vec3 GUST_A = vec3(33.0, 16.0, 770.0), GUST_B = vec3(41.0, 44.0, 1160.0), SWING = vec3(118.0, -70.0, 2120.0), ACROSS = vec3(-66.0, 100.0, 2690.0),
           RUSTLE = vec3(138.0, 110.0, 3900.0);
const vec2 WIND_WAY = vec2(0.8944, 0.4472);

float swayWave(vec3 wave, vec2 p, float time) {
    return sin(6.2831853 * (dot(p, wave.xy) / 1024.0 - wave.z * time / 3600.0));
}

bool bends(int id) {
    return id == block_foliage || id == block_foliage_top || id == block_crops;
}

bool sways(int id) {
    return id == block_leaves || id == block_vine || bends(id);
}

// `up`: how high in its block the point is, 0 to 1. `n`: the normal of the face, for what hangs on a wall and slides along it.
vec3 sway(int id, vec3 relative, float up, vec3 n, float skyLight, float time) {
    float strength = frame.options.wind_strength * (1.0 + 0.5 * frame.rain + 0.5 * frame.thunder) * smoothstep(0.2, 0.8, skyLight)
        * (1.0 - smoothstep(SWAY_FADE, SWAY_END, length(relative)));
    if (strength <= 0.0) return vec3(0.0);
    vec2 p = wrappedPoint(relative);
    float gust = 0.5 + 0.25 * (swayWave(GUST_A, p, time) + swayWave(GUST_B, p, time));
    vec2 across = vec2(-WIND_WAY.y, WIND_WAY.x);
    if (bends(id)) {
        vec2 lean = WIND_WAY * (0.13 * gust * gust + 0.045 * (0.35 + gust) * swayWave(SWING, p, time)) + across * (0.03 * (0.35 + gust) * swayWave(ACROSS, p, time));
        lean *= strength;
        lean *= (id == block_foliage_top ? 1.0 + 0.7 * up : up) / (1.0 + 1.5 * length(lean));  // even a storm does not lay it flat
        return vec3(lean.x, -0.6 * dot(lean, lean), lean.y);
    }
    // higher branches are ahead of lower ones
    p += 0.35 * (relative.y + frame.cameraPosition.y);
    float rustle = swayWave(RUSTLE, p, time);
    vec2 side = WIND_WAY * (0.045 * gust + 0.010 * rustle) + across * (0.018 * swayWave(GUST_B.yxz, p, time));
    vec3 move = vec3(side.x, 0.014 * (0.3 + gust) * swayWave(ACROSS, p, time), side.y) * min(strength, 2.5);
    return id == block_vine ? move - n * dot(move, n) : move;
}

#if defined LUMARIS_TERRAIN_GLSL && defined LUMARIS_VERTEX_SHADER
// Where the wind has this corner now.
vec3 swayed(TerrainVertex v) {
    if (!waving_plants || !sways(v.blockId)) return v.position;
    float up = bends(v.blockId) ? clamp(v.position.y - terrainBlockCenter().y + 0.5, 0.0, 1.0) : 0.0;
    return v.position + sway(v.blockId, v.position, up, v.normal, v.light.y, frame.time);
}
#endif
#endif
