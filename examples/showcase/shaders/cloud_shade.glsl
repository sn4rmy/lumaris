#ifndef AMBER_CLOUD_SHADE_GLSL
#define AMBER_CLOUD_SHADE_GLSL
// The clouds' shadow on the ground, from cloud_shadow: a 1024-block square around the camera, looked up along the light.
uniform sampler2D cloudShadow;
float cloudSun(vec3 relative) {
    if (cloud_quality == cloud_quality_off || (frame.dimensionFlags & DIMENSION_SUN) == 0) return 1.0;
    float y = frame.cameraPosition.y + relative.y;
    vec3 light = frame.shadowLightDirection.xyz;
    vec2 offset = (relative.xz + light.xz * ((96.0 - y) / max(light.y, 0.10))) / 1024.0;
    float fade = (1.0 - smoothstep(0.39, 0.5, max(abs(offset.x), abs(offset.y)))) * (1.0 - smoothstep(192.0, 290.0, y));
    return mix(1.0, textureLod(cloudShadow, offset + 0.5, 0.0).r, 0.68 * fade);
}
#endif
