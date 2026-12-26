#ifndef AMBER_WAVES_GLSL
#define AMBER_WAVES_GLSL
// The water's surface: six travelling waves from different directions, long and slow to short and quick. The translucent pass takes
// their slope for the surface normal; the lighting pass takes their curvature for the caustics they focus onto the ground below.
// Positions from cameraBlock stay precise far from the origin. Rain roughens the short waves.

// Waves on 1024 blocks along x and z, swings an hour (as deep water has them, at about half speed), slope (amplitude times wave
// number). Whole numbers: wavePoint starts over every 1024 blocks and frame.time every hour, and the pattern must not jump there.
// They are 7.5, 4.6, 2.9, 1.9, 1.25 and 0.8 blocks long.
const vec4 WAVES[6] = vec4[](vec4(131.0, 38.0, 903.0, 0.030), vec4(-100.0, 198.0, 1153.0, 0.026), vec4(251.0, -247.0, 1452.0, 0.020),
                             vec4(-507.0, -178.0, 1794.0, 0.015), vec4(164.0, 803.0, 2212.0, 0.011), vec4(1050.0, 730.0, 2765.0, 0.008));
const float TURN = 6.2831853;

// x and z of a point relative to the camera, as world coordinates that repeat every 1024 blocks
vec2 wavePoint(vec3 relative) {
    return vec2(frame.cameraBlock.xz & 1023) + frame.cameraFract.xz + relative.xz;
}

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

// The normal of a top water surface at `relative`; other faces (flowing down a slope) keep theirs.
vec3 waveNormal(vec3 n, vec3 relative) {
    if (abs(n.y) < 0.9) {
        return n;
    }
    vec2 p = wavePoint(relative);
    float dist = length(relative);
    vec2 g = vec2(0.0);
    for (int i = 0; i < 6; i++) {
        g += normalize(WAVES[i].xy) * (waveSlope(i) * waveFade(i, dist) * cos(wavePhase(i, p)));
    }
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
