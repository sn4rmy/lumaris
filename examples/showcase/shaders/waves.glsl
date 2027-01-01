#ifndef AMBER_WAVES_GLSL
#define AMBER_WAVES_GLSL
#include "shaders/view.glsl"
// The water's surface: six travelling waves from different directions, long and slow to short and quick. The translucent pass takes
// their slope for the surface normal; the lighting pass takes their curvature for the caustics they focus onto the ground below.
// Positions from cameraBlock stay precise far from the origin. Rain roughens the short waves.

// Waves on 1024 blocks along x and z, swings an hour (as deep water has them, at about half speed), slope (amplitude times wave
// number). Whole numbers: wrappedPoint starts over every 1024 blocks and frame.time every hour, and the pattern must not jump there.
// They are 7.5, 4.6, 2.9, 1.9, 1.25 and 0.8 blocks long.
const vec4 WAVES[6] = vec4[](vec4(131.0, 38.0, 903.0, 0.030), vec4(-100.0, 198.0, 1153.0, 0.026), vec4(251.0, -247.0, 1452.0, 0.020),
                             vec4(-507.0, -178.0, 1794.0, 0.015), vec4(164.0, 803.0, 2212.0, 0.011), vec4(1050.0, 730.0, 2765.0, 0.008));
const float TURN = 6.2831853;

float waveSlope(int i) {
    return WAVES[i].w * (i >= 3 ? 1.0 + 1.8 * frame.rain : 1.0);
}

float waveLength(int i) {
    return 1024.0 / length(WAVES[i].xy);
}

float wavePhase(int i, vec2 p) {
    return TURN * (dot(p, WAVES[i].xy) / 1024.0 - WAVES[i].z * frame.time / 3600.0);
}

// Short waves fade out with distance, where they would only shimmer.
float waveFade(int i, float dist) {
    return 1.0 - smoothstep(waveLength(i) * 6.0, waveLength(i) * 26.0, dist);
}

// On far land (Distant Horizons) the waves above are less than a pixel. There longer ones take over, of 9 to 26 blocks; numbers as in WAVES.
const vec4 FAR_WAVES[4] = vec4[](vec4(97.0, -60.0, 825.0, 0.018), vec4(-41.0, 71.0, 700.0, 0.016), vec4(55.0, 25.0, 600.0, 0.014), vec4(-20.0, -34.0, 485.0, 0.009));

// How much of the water here counts as far.
float farWater(float dist) {
    return frame.farDistance > 0.0 ? smoothstep(110.0, 260.0, dist) : 0.0;
}

// How rough the wind makes the water, 0.3..1.7 and 1 on average: gusts that cross it in patches of a hundred blocks and more.
float gustAt(vec2 p) {
    vec2 k = p * (TURN / 1024.0);
    float t = frame.time * TURN / 3600.0;
    float a = sin(k.x * 5.0 - k.y * 3.0 + 1.4 * sin(k.y * 4.0 + t * 31.0) - t * 52.0) + sin(k.x * 4.0 + k.y * 7.0 + 1.1 * sin(k.x * 9.0 - t * 47.0) + t * 61.0);
    return 1.0 + 0.35 * a;
}

// The slope of the long waves. One goes when a pixel, which lies lengthwise on the water, is about as long as half of it.
vec2 farSlope(vec3 relative, vec2 p, float dist) {
    float pixel = 2.0 * frame.screenSize.w / abs(frame.projectionMatrix[1][1]) * dist * dist / max(abs(relative.y), 0.5);
    vec2 k = p * (TURN / 1024.0), bent = p + 3.5 * vec2(sin(k.y * 17.0 + 1.7 * sin(k.x * 7.0)), sin(k.x * 19.0 - 1.3 * sin(k.y * 11.0)));  // no straight rows
    vec2 g = vec2(0.0);
    for (int i = 0; i < 4; i++) {
        float per = length(FAR_WAVES[i].xy), fade = 1.0 - smoothstep(0.12, 0.5, pixel * per / 1024.0);
        g += FAR_WAVES[i].xy / per * (FAR_WAVES[i].w * fade * cos(TURN * (dot(bent, FAR_WAVES[i].xy) / 1024.0 - FAR_WAVES[i].z * frame.time / 3600.0)));
    }
    return g * gustAt(p);
}

// The normal of a top water surface at `relative`; other faces (flowing down a slope) keep theirs.
vec3 waveNormal(vec3 n, vec3 relative) {
    if (abs(n.y) < 0.9) {
        return n;
    }
    vec2 p = wrappedPoint(relative);
    float dist = length(relative);
    vec2 g = vec2(0.0);
    for (int i = 0; i < 6; i++) {
        g += normalize(WAVES[i].xy) * (waveSlope(i) * waveFade(i, dist) * cos(wavePhase(i, p)));
    }
    float far = farWater(dist);
    if (far > 0.0) g += far * farSlope(relative, p, dist);
    return normalize(vec3(-g.x, 1.0, -g.y)) * sign(n.y);
}

// The curvature of the surface (the sum of second derivatives of its height) at a point.
float waveCurvature(vec2 p, float dist) {
    float c = 0.0;
    for (int i = 0; i < 6; i++) {
        c -= waveSlope(i) * (TURN / waveLength(i)) * waveFade(i, dist) * sin(wavePhase(i, p));
    }
    return c;
}
#endif
