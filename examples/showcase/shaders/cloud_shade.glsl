#ifndef AMBER_CLOUD_SHADE_GLSL
#define AMBER_CLOUD_SHADE_GLSL
#ifndef CLOUD_LAYER_ONLY
#define CLOUD_LAYER_ONLY
#endif
#include "shaders/cloud_field.glsl"
// The clouds' shadow on the ground, from cloud_shadow: a 1024-block square around the camera, looked up along the light. With far land the
// image has a second half with all of the layer, which repeats, in texels four times as wide.
uniform sampler2D cloudShadow;
float cloudSun(vec3 relative) {
    if (cloud_quality == cloud_quality_off || (frame.dimensionFlags & DIMENSION_SUN) == 0) return 1.0;
    float y = frame.cameraPosition.y + relative.y;
    vec3 light = frame.shadowLightDirection.xyz;
    vec2 offset = (relative.xz + light.xz * ((96.0 - y) / max(light.y, 0.10))) / CLOUD_SHADOW_NEAR;
    float near = 1.0 - smoothstep(0.39, 0.5, max(abs(offset.x), abs(offset.y)));
    float below = 1.0 - smoothstep(236.0, 334.0, y);
#ifdef LUMARIS_FEATURE_FAR_TERRAIN
    float shade = near > 0.0 ? textureLod(cloudShadow, (offset + 0.5) * vec2(0.5, 1.0), 0.0).r : 1.0;
    if (near < 1.0) {
        // a texel at each side is there twice, for the filter
        vec2 part = fract((cloudCamera().xz + offset * CLOUD_SHADOW_NEAR) / CLOUD_REPEAT);
        vec2 st = (1.0 + part * (CLOUD_SHADOW_SIZE - 2.0)) / CLOUD_SHADOW_SIZE;
        shade = mix(textureLod(cloudShadow, vec2(0.5 + 0.5 * st.x, st.y), 0.0).r, shade, near);
    }
    return mix(1.0, shade, 0.68 * below);
#else
    return mix(1.0, textureLod(cloudShadow, offset + 0.5, 0.0).r, 0.68 * near * below);
#endif
}
#endif
