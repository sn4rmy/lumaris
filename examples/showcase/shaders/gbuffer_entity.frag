#version 460
#include <lumaris.glsl>
#include <lumaris_entity.glsl>
#include "shaders/gbuffer.glsl"

in vec2 uv;
in vec4 color;
in vec3 normal;
in vec2 light;
in vec3 position;
flat in ivec2 overlay;
flat in int entityId;

out vec4 outAlbedo;
out vec4 outNormal;
out vec4 outMaterial;

void main() {
    vec4 albedo = texture(entityTexture, uv) * color;
    if (albedo.a < entityAlphaCutout) {
        discard;
    }
    // the red flash of a hurt mob, the white flash of a creeper about to explode
    vec4 flash = entityOverlayColor(overlay);
    albedo.rgb = mix(flash.rgb, albedo.rgb, flash.a);

    vec3 n = normal;
    if (dot(n, n) == 0.0) {
        // blocks carried by entities have no normals: take the face's from the surface
        n = normalize(cross(dFdx(position), dFdy(position)));
        if (dot(n, position) > 0.0) n = -n;
    } else if (!gl_FrontFacing) {
        n = -n;  // two-sided parts (wings, capes) seen from behind
    }
    // mobs that glow (blazes, magma cubes) use the terrain's emissive id; everything else no block id
    int id = entityId == entity_glowing ? block_emissive : 0;
    outAlbedo = vec4(albedo.rgb * (1.0 + entityMaterial(entityId).emission), packId(id));
    outNormal = vec4(packNormal(n), SURFACE_ENTITY);
    outMaterial = vec4(light, 1.0, 0.0);
}
