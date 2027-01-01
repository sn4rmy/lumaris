#version 460
#include <lumaris.glsl>
#include "shaders/cloud_field.glsl"
// How much of the sun comes through the clouds to the height of 96 blocks (cloud_shade.glsl).
in vec2 uv;
out float cloud_shadow;
void main() {
    vec3 light = frame.shadowLightDirection.xyz;
    vec2 at = uv;
#ifdef LUMARIS_FEATURE_FAR_TERRAIN
    at.x = fract(2.0 * uv.x);
#endif
    vec3 ground = cloudCamera() + vec3(at.x - 0.5, 0.0, at.y - 0.5) * CLOUD_SHADOW_NEAR;
#ifdef LUMARIS_FEATURE_FAR_TERRAIN
    if (uv.x > 0.5) ground.xz = (at * CLOUD_SHADOW_SIZE - 1.0) / (CLOUD_SHADOW_SIZE - 2.0) * CLOUD_REPEAT;
#endif
    ground.y = 96.0;
    float tau = 0.0;
    for (int i = 0; i < 9; i++) {
        float height = mix(floorY, ceilingY, (float(i) + 0.5) / 9.0);
        tau += densityAt(ground + light * ((height - 96.0) / max(light.y, 0.10)), false, 0.0);
    }
    cloud_shadow = exp(-1.18 * tau);
}
