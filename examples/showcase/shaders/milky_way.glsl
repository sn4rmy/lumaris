#ifndef AMBER_MILKY_WAY_GLSL
#define AMBER_MILKY_WAY_GLSL
// The Milky Way is a picture of the band around the starry sky (milky_way): x along it, y across it, up to 30 degrees to both sides.

const vec3 BAND_AXIS = vec3(0.5207, 0.3504, 0.7785);  // the band lies around it
const vec3 BAND_X = vec3(-0.8312, 0.0, 0.5560), BAND_Y = vec3(0.1948, -0.9366, 0.2913);

vec2 milkyWayPoint(vec3 dir) {
    return vec2(atan(dot(dir, BAND_Y), dot(dir, BAND_X)) / 6.2831853, clamp(dot(dir, BAND_AXIS) + 0.5, 0.01, 0.99));
}

vec3 milkyWayDirection(vec2 point) {
    float across = point.y - 0.5;
    float angle = 6.2831853 * point.x;
    return BAND_AXIS * across + sqrt(1.0 - across * across) * (BAND_X * cos(angle) + BAND_Y * sin(angle));
}
#endif
