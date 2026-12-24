#version 460
#include <lumaris.glsl>
#include <lumaris_terrain.glsl>

in vec2 uv;
in vec3 tint;
in vec3 normal;
in vec2 light;
in float ao;
flat in int blockId;

out vec4 outAlbedo;    // rgb: albedo (sRGB-encoded), a: 1 where terrain was drawn
out vec4 outNormal;    // xyz: world-space normal, a: 0 on terrain, 0.25 on flying chips, 1 on entities
out vec4 outMaterial;  // r: block light, g: sky light, b: ambient occlusion, a: block id / 65535

void main() {
    vec4 albedo = terrainSampleAtlas(uv);
    if (albedo.a < terrainAlphaCutout) {
        discard;
    }
    outAlbedo = vec4(albedo.rgb * tint, 1.0);
    outNormal = vec4(normalize(normal), 0.0);
    outMaterial = vec4(light, ao, float(blockId) / 65535.0);
}
