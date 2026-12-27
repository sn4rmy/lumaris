#ifndef AMBER_END_VEILS_GLSL
#define AMBER_END_VEILS_GLSL
// The veils in the End's sky are a picture of all of it (end_veils): x around it, y from the bottom to the top.

vec2 endVeilsPoint(vec3 dir) {
    return vec2(atan(dir.z, dir.x) / 6.2831853, clamp(1.0 - acos(clamp(dir.y, -1.0, 1.0)) / 3.1415927, 0.002, 0.998));
}

vec3 endVeilsDirection(vec2 point) {
    float up = 3.1415927 * (1.0 - point.y), around = 6.2831853 * point.x;
    return vec3(sin(up) * cos(around), cos(up), sin(up) * sin(around));
}
#endif
