#ifndef AMBER_LAMP_BODIES_GLSL
#define AMBER_LAMP_BODIES_GLSL
#include "shaders/lamps.glsl"
// The bodies that stand in the light of lamps (lamp_casters), and whether a ray meets one.

bool boxHit(vec3 o, vec3 d, float reach, vec3 low, vec3 high) {
    vec3 inverse = 1.0 / mix(d, vec3(1e-6), lessThan(abs(d), vec3(1e-6)));
    vec3 a = (low - o) * inverse, b = (high - o) * inverse;
    vec3 near = min(a, b), far = max(a, b);
    float t0 = max(near.x, max(near.y, near.z)), t1 = min(far.x, min(far.y, far.z));
    return t1 > max(t0, 0.0) && t0 < reach;
}

// An upright cylinder of height 0..1 and radius 1 around the origin.
bool cylinderHit(vec3 o, vec3 d, float reach) {
    float a = max(dot(d.xz, d.xz), 1e-8), b = dot(o.xz, d.xz), c = dot(o.xz, o.xz) - 1.0;
    float root = b * b - a * c;
    if (root <= 0.0) return false;
    root = sqrt(root);
    float y = abs(d.y) < 1e-6 ? 1e-6 : d.y;
    float t0 = max((-b - root) / a, min(-o.y / y, (1.0 - o.y) / y));
    float t1 = min((-b + root) / a, max(-o.y / y, (1.0 - o.y) / y));
    return t1 > max(t0, 0.0) && t0 < reach;
}

// Does the ray meet the body k of lamp_casters? o relative to the camera.
bool bodyHit(int k, vec3 o, vec3 d, float reach) {
    vec4 low = casterBox[2 * k], high = casterBox[2 * k + 1];
    vec3 size = high.xyz - low.xyz;
    float r = 0.5 * size.x;
    // arms reach out of the box
    vec3 more = low.w == BODY_PERSON ? vec3(r, 0.0, r) : vec3(0.0);
    if (!boxHit(o, d, reach, low.xyz - more, high.xyz + more)) return false;
    if (low.w == BODY_BOX) return true;
    // x along the way it looks, y in heights, z across
    vec2 look = vec2(cos(high.w), sin(high.w));
    vec3 p = o - vec3(low.x + r, low.y, low.z + r);
    p = vec3(dot(p.xz, look), p.y / size.y, dot(p.xz, vec2(-look.y, look.x)));
    d = vec3(dot(d.xz, look), d.y / size.y, dot(d.xz, vec2(-look.y, look.x)));
    if (low.w == BODY_ROUND) return cylinderHit(p / vec3(r, 1.0, r), d / vec3(r, 1.0, r), reach);
    const vec4 parts[3] = vec4[](vec4(0.45, 0.85, 0.0, 0.4), vec4(0.45, 1.6, 0.4, 0.34), vec4(0.85, 0.85, 0.74, 0.26));  // legs, body with arms, head
    for (int i = 0; i < 3; i++) {
        vec3 scale = vec3(parts[i].x * r, parts[i].w, parts[i].y * r);
        if (cylinderHit((p - vec3(0.0, parts[i].z, 0.0)) / scale, d / scale, reach)) return true;
    }
    return false;
}

// Does an entity shade itself? Parts of a model reach out of its box: o, a point of an entity, lies in body k.
bool ownBody(int k, vec3 o) {
    return all(greaterThan(o, casterBox[2 * k].xyz - 0.4)) && all(lessThan(o, casterBox[2 * k + 1].xyz + 0.4));
}

// Can a body stand between o (relative to the camera) and any part of a lamp, a way of d? moves: one that does so moves, or has just been
// there.
bool bodyNear(LampNow lamp, vec3 o, vec3 d, bool onEntity, inout bool moves) {
    vec3 inverse = 1.0 / mix(d, vec3(1e-6), lessThan(abs(d), vec3(1e-6)));
    vec3 a = -o * inverse;
    vec3 wide = (lamp.colour & LAMP_WIDE) != 0u ? 0.7 * abs(inverse) : vec3(0.0);
    bool near = false;
    for (uint m = lamp.bodies; m != 0u; m &= m - 1u) {
        int k = findLSB(m);
        vec4 low = casterSpace[2 * k];
        vec3 b = a + low.xyz * inverse, c = a + casterSpace[2 * k + 1].xyz * inverse;
        vec3 enter = min(b, c) - wide, leave = max(b, c) + wide;
        if (min(leave.x, min(leave.y, leave.z)) < max(max(enter.x, max(enter.y, enter.z)), 0.0) || max(enter.x, max(enter.y, enter.z)) > 1.0) continue;
        if (onEntity && ownBody(k, o)) continue;
        near = true;
        if (low.w > 0.0) moves = true;
    }
    return near;
}

// Does one stand in the way of this ray to lamp i?
bool bodyBefore(int i, vec3 o, vec3 d, float reach, bool onEntity) {
    for (uint m = lampNow[i].bodies; m != 0u; m &= m - 1u) {
        int k = findLSB(m);
        if (!(onEntity && ownBody(k, o)) && bodyHit(k, o, d, reach)) return true;
    }
    return false;
}
#endif
