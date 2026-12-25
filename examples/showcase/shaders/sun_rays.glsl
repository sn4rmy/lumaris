#ifndef AMBER_SUN_RAYS_GLSL
#define AMBER_SUN_RAYS_GLSL
#include <lumaris_rays.glsl>
// Shadows of the sun and the moon by rays, with ray_shadows on a GPU that has them. A ray goes from a surface towards the light as far as
// the scene of world_rays reaches; the shadow map stands in for what is behind that, and for entities: these rays only ask for blocks.

const float SUN_RAY_MOST = 96.0;

// In sun_rays, next to 0 and 1.
const float NOT_ASKED = 0.4;
const float SKIPPED = 0.6;

// Where the light is: exact, while the shadow map follows it in steps.
vec3 sunRayDirection() {
    vec3 l = frame.shadowLightDirection.xyz;
    return dot(frame.sunDirection.xyz, l) > dot(frame.moonDirection.xyz, l) ? frame.sunDirection.xyz : frame.moonDirection.xyz;
}

// How far a ray to the light can go before it leaves the scene, a ball around the camera.
float sunRayReach(vec3 relative) {
    float r = rayDistance();
    float b = dot(relative, frame.shadowLightDirection.xyz);
    float root = b * b - dot(relative, relative) + r * r;
    return root > 0.0 ? clamp(sqrt(root) - b, 0.0, SUN_RAY_MOST) : 0.0;
}

// How much of the shadow rays decide; towards the end of the scene the shadow map takes over.
float sunRayShare(vec3 relative) {
    float r = rayDistance();
    return 1.0 - smoothstep(0.8 * r, 0.95 * r, length(relative));
}
#endif
