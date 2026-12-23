#ifndef AMBER_WAVES_GLSL
#define AMBER_WAVES_GLSL
// The water's surface: six travelling waves from different directions, long and slow to short and quick. The translucent pass takes
// their slope for the surface normal; the lighting pass takes their curvature for the caustics they focus onto the ground below.
// Positions from cameraBlock stay precise far from the origin. Rain roughens the short waves.

// direction (x, z), wavelength in blocks, slope (amplitude times wave number)
const vec4 WAVES[6] = vec4[](vec4(0.96, 0.28, 7.5, 0.030), vec4(-0.45, 0.89, 4.6, 0.026), vec4(0.71, -0.70, 2.9, 0.020),
                             vec4(-0.94, -0.33, 1.9, 0.015), vec4(0.20, 0.98, 1.25, 0.011), vec4(0.82, 0.57, 0.8, 0.008));

// x and z of a point relative to the camera, as world coordinates that repeat every 1024 blocks
vec2 wavePoint(vec3 relative) {
    return vec2(frame.cameraBlock.xz & 1023) + frame.cameraFract.xz + relative.xz;
}

float waveSlope(int i) {
    return WAVES[i].w * (i >= 3 ? 1.0 + 1.8 * frame.rain : 1.0);
}

float wavePhase(int i, vec2 p) {
    float k = 6.2831853 / WAVES[i].z;
    return k * dot(p, WAVES[i].xy) - sqrt(9.8 * k) * 0.55 * frame.time;
}

// Short waves fade out with distance, where they would only shimmer.
float waveFade(int i, float dist) {
    return 1.0 - smoothstep(WAVES[i].z * 6.0, WAVES[i].z * 26.0, dist);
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
        g += WAVES[i].xy * (waveSlope(i) * waveFade(i, dist) * cos(wavePhase(i, p)));
    }
    return normalize(vec3(-g.x, 1.0, -g.y)) * sign(n.y);
}

// The curvature of the surface (the sum of second derivatives of its height) at a point.
float waveCurvature(vec2 p, float dist) {
    float c = 0.0;
    for (int i = 0; i < 6; i++) {
        c -= waveSlope(i) * (6.2831853 / WAVES[i].z) * waveFade(i, dist) * sin(wavePhase(i, p));
    }
    return c;
}
#endif
