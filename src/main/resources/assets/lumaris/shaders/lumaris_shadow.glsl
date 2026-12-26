#ifndef LUMARIS_SHADOW_GLSL
#define LUMARIS_SHADOW_GLSL
#include <lumaris.glsl>

// A camera-relative position in a cascade's map: xy the texture coordinates in its layer, z the depth to compare.
vec3 shadowCascadeCoord(vec3 relative, int cascade) {
    vec4 clip = frame.shadowCascadeViewProjection[cascade] * vec4(relative, 1.0);
    return vec3(clip.xy * 0.5 + 0.5, clip.z);
}

// True if the coordinate lies in its map, at least `margin` (texture units) away from the edges.
bool shadowCascadeContains(vec3 coord, float margin) {
    return all(greaterThan(coord.xy, vec2(margin))) && all(lessThan(coord.xy, vec2(1.0 - margin))) && coord.z > 0.0 && coord.z < 1.0;
}

// The smallest (sharpest) cascade that contains the position, -1 if none does.
int shadowCascadeFor(vec3 relative, float margin) {
    for (int i = 0; i < frame.shadowCascadeCount; i++) {
        if (shadowCascadeContains(shadowCascadeCoord(relative, i), margin)) {
            return i;
        }
    }
    return -1;
}

// 0 inside the cascade, rising to 1 over the last `band` (texture units) before its edge: how much of the next cascade to
// mix in so the change of sharpness is a fade, not a seam.
float shadowCascadeFade(vec3 coord, float margin, float band) {
    vec2 inside = min(coord.xy - margin, 1.0 - margin - coord.xy);
    return 1.0 - clamp(min(inside.x, inside.y) / band, 0.0, 1.0);
}

// Size of one texel of a cascade, in blocks (for normal offsets and filter radii that match the cascade's sharpness).
float shadowCascadeTexel(int cascade) {
    return 2.0 * frame.shadowCascadeSize[cascade] * frame.shadowMapSize.z;
}

// Depth units per block along the light in a cascade's map (for a depth bias given in blocks).
float shadowCascadeDepthPerBlock(int cascade) {
    mat4 m = frame.shadowCascadeViewProjection[cascade];
    return length(vec3(m[0][2], m[1][2], m[2][2]));
}
#endif
