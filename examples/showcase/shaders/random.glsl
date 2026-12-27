#ifndef AMBER_RANDOM_GLSL
#define AMBER_RANDOM_GLSL
// Random numbers for things that need their own, and noise for neighbouring pixels.

// Mixes the bits of a number, so that 1, 2, 3... have nothing in common any more.
uint hash(uint x) {
    x ^= x >> 16; x *= 0x7feb352du;
    x ^= x >> 15; x *= 0x846ca68bu;
    x ^= x >> 16;
    return x;
}

// The next number of a row, 0..1.
float random(inout uint state) {
    state = hash(state + 0x9e3779b9u);
    return float(state >> 8) / 16777216.0;
}

vec3 randomDirection(inout uint state) {
    float y = 2.0 * random(state) - 1.0;
    float a = 6.2831853 * random(state);
    return vec3(sqrt(1.0 - y * y) * vec2(cos(a), sin(a)), y).xzy;
}

// Interleaved gradient noise (Jimenez 2014), 0..1: the pixels next to each other get values far apart, so a filter over a few of them
// averages it out.
float gradientNoise(vec2 pixel) {
    return fract(52.9829189 * fract(dot(pixel, vec2(0.06711056, 0.00583715))));
}

// Smooth noise, 0..1.
float softNoise(vec3 p) {
    ivec3 cell = ivec3(floor(p));
    vec3 f = fract(p);
    f = f * f * (3.0 - 2.0 * f);
    float sum = 0.0;
    for (int i = 0; i < 8; i++) {
        ivec3 o = ivec3(i & 1, (i >> 1) & 1, i >> 2);
        vec3 w = mix(1.0 - f, f, vec3(o));
        uvec3 c = uvec3(cell + o + 4096);
        sum += w.x * w.y * w.z * float(hash(c.x + hash(c.y + hash(c.z))) >> 8) / 16777216.0;
    }
    return sum;
}

// Five layers of it, each turned against the last and all of them bent, or the cells of the noise show as straight edges.
float cloudyNoise(vec3 p) {
    const mat3 turn = mat3(0.36, 0.48, -0.80, -0.80, 0.60, 0.00, 0.48, 0.64, 0.60);
    p = turn * p;
    p += 1.1 * vec3(softNoise(1.3 * p + 11.0), softNoise(1.3 * p + 29.0), softNoise(1.3 * p + 47.0));
    float sum = 0.0, weight = 0.42;
    for (int i = 0; i < 5; i++) {
        sum += weight * softNoise(p);
        p = turn * p * 2.15 + 5.0;
        weight *= 0.62;
    }
    return sum / 1.0040;
}
#endif
