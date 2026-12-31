#ifndef AMBER_LAMP_WAY_GLSL
#define AMBER_LAMP_WAY_GLSL
// lamp_way: where the lamplight on a surface comes from, one texel for 4x4 pixels. x: the mean way to the lamps (2 x 12 bits) and how much of
// one mind they are (8), y: the distance of the surface (16) and its normal (2 x 8). 0 where there is nothing.
const int WAY_STEP = 4;

vec2 onOctahedron(vec3 n) {
    n /= abs(n.x) + abs(n.y) + abs(n.z);
    return n.z >= 0.0 ? n.xy : (1.0 - abs(n.yx)) * mix(vec2(-1.0), vec2(1.0), greaterThanEqual(n.xy, vec2(0.0)));
}

vec3 offOctahedron(vec2 o) {
    vec3 n = vec3(o, 1.0 - abs(o.x) - abs(o.y));
    if (n.z < 0.0) n.xy = (1.0 - abs(n.yx)) * mix(vec2(-1.0), vec2(1.0), greaterThanEqual(n.xy, vec2(0.0)));
    return normalize(n);
}

uvec2 packWay(vec3 way, float together, float dist, vec3 n) {
    uvec2 w = uvec2(round((onOctahedron(way) * 0.5 + 0.5) * 4094.0));
    uvec2 f = uvec2(round((onOctahedron(n) * 0.5 + 0.5) * 254.0));
    return uvec2(w.x | w.y << 12 | uint(clamp(together, 0.0, 1.0) * 255.0 + 0.5) << 24, packHalf2x16(vec2(dist, 0.0)) | f.x << 16 | f.y << 24);
}

// xyz: the way, as long as they are of one mind.
vec3 wayOf(uint x) {
    return offOctahedron(vec2(x & 0xfffu, x >> 12 & 0xfffu) / 2047.0 - 1.0) * (float(x >> 24) / 255.0);
}

float distanceOf(uint y) {
    return unpackHalf2x16(y & 0xffffu).x;
}

vec3 faceOf(uint y) {
    return offOctahedron(vec2(y >> 16 & 0xffu, y >> 24) / 127.0 - 1.0);
}
#endif
