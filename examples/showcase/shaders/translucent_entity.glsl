#ifndef AMBER_TRANSLUCENT_ENTITY_GLSL
#define AMBER_TRANSLUCENT_ENTITY_GLSL

// Translucent models (slimes, players' skins, stained glass items...) and, with TRANSLUCENT_HAND, translucent parts of the hand.
// Uses gbuffer_entity.vert.

#include "shaders/translucent.glsl"

in vec2 uv;
in vec4 color;
in vec3 normal;
in vec2 light;
in vec3 position;
flat in ivec2 overlay;
flat in int entityId;

void main() {
    vec4 albedo = texture(entityTexture, uv) * color;
    if (albedo.a < entityAlphaCutout) {
        discard;
    }
#ifndef TRANSLUCENT_HAND
    if (hidden()) discard;
#endif
    vec4 flash = entityOverlayColor(overlay);
    albedo.rgb = mix(flash.rgb, albedo.rgb, flash.a);
    vec3 n = normal;
    if (dot(n, n) == 0.0) {
        n = normalize(cross(dFdx(position), dFdy(position)));
        if (dot(n, position) > 0.0) n = -n;
    } else if (!gl_FrontFacing) {
        n = -n;
    }
    outColor = shadeTranslucent(srgbToLinear(albedo.rgb), albedo.a, normalize(n), position, light);
#ifdef TRANSLUCENT_HAND
    outMask = vec4(1.0, 0.0, 0.0, 1.0);
#else
    outMask = vec4(0.0, 0.5 * albedo.a, 0.0, 0.0);
#endif
}

#endif
