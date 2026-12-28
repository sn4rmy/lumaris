#version 460
#include <lumaris.glsl>
#include <lumaris_terrain.glsl>
#include "shaders/gbuffer.glsl"

in vec2 uv;
in vec3 tint;
in vec3 normal;
in vec2 light;
in float ao;
in float distance_;
flat in int blockId;

out vec4 outAlbedo;
out vec4 outNormal;
out vec4 outMaterial;

void main() {
    vec4 albedo = terrainSampleAtlas(uv);
    if (albedo.a < terrainAlphaCutout) {
        discard;
    }
    outAlbedo = vec4(albedo.rgb * tint, packId(blockId));
    outNormal = vec4(packNormal(normal), SURFACE_TERRAIN);
    outMaterial = vec4(light, ao, hidesSky(distance_));
}
