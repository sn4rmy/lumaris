#version 460
#include <lumaris.glsl>
#include <lumaris_entity.glsl>
#include "shaders/gbuffer.glsl"
#include "shaders/maps.glsl"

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
#ifdef AMBER_MAPS
flat in vec4 tangent;
out uvec2 outSurface;
#endif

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
#ifdef AMBER_MAPS
    vec4 bumps = texture(entityNormalMap, uv), specular = texture(entitySpecularMap, uv);
    if (specular.a == 1.0) specular.a = 0.0;
    vec3 bend = labNormal(bumps);
    // the texture runs over the outside of a part, and is seen through it from behind
    vec3 outside = dot(normal, normal) > 0.0 && !gl_FrontFacing ? -n : n;
    vec3 along = normalize(tangent.xyz - dot(tangent.xyz, outside) * outside);
    outSurface = packSurface(bend.x * along + bend.y * cross(along, outside) * tangent.w + bend.z * n, specular, labOcclusion(bumps), 1.0);
#endif
    // mobs that glow (blazes, magma cubes) use the terrain's emissive id; everything else no block id
    int id = entityId == entity_glowing ? block_emissive : 0;
    outAlbedo = vec4(albedo.rgb * (1.0 + entityMaterial(entityId).emission), packId(id));
    outNormal = vec4(packNormal(n), SURFACE_ENTITY);
    outMaterial = vec4(light, 1.0, 0.0);
}
