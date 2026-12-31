#version 460
#include <lumaris.glsl>
#include <lumaris_terrain.glsl>
#include "shaders/gbuffer.glsl"
#include "shaders/maps.glsl"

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
#ifdef AMBER_MAPS
#include "shaders/relief.glsl"
flat in vec4 tangent;
flat in vec4 piece;
in float whole;
in vec3 position;
uniform sampler2D atlasNormals;
uniform sampler2D atlasSpecular;
out uvec2 outSurface;

const float RELIEF_REACH = 32.0;

// Shows the relief of the texture. Returns the colour there, and the surface with its bumps.
vec4 mapped() {
    vec2 size = vec2(textureSize(atlasNormals, 0));
    mat3 space = mat3(tangent.xyz, cross(tangent.xyz, normal) * tangent.w, normal);
    vec2 texels = uv * size;
    // not where a texel is less than a pixel: there it would only flicker
    float fine = max(fwidth(texels.x), fwidth(texels.y));
    Face face = Face(ivec2(round(piece.xy * size)), max(ivec2(round(piece.zw * size)), ivec2(1)), 0.0);
    if (relief && size.x > 1.0 && terrainAlphaCutout == 0.0 && whole > 0.999) {
        face.deep = (1.0 - smoothstep(0.5, 0.9, fine)) * (1.0 - smoothstep(0.6 * RELIEF_REACH, RELIEF_REACH, distance_));
    }
    vec4 albedo, bumps, specular;
    vec3 n;
    float sun = 1.0;
    if (face.deep > 0.0) {
        vec2 at = clamp(texels - vec2(face.first), vec2(0.0), vec2(face.size) - 0.001);
        float depth;
        ivec2 wall;
        vec3 way = normalize(position) * space;
        ivec2 hit = reliefHit(atlasNormals, face, at, way, depth, wall);
        ivec2 texel = face.first + hit - face.size * ivec2(floor(vec2(hit) / vec2(face.size)));
        ivec2 colours = textureSize(terrainAtlas, 0) / ivec2(size);  // the maps may be smaller than the atlas
        albedo = texelFetch(terrainAtlas, texel * colours, 0);
        bumps = texelFetch(atlasNormals, texel, 0);
        specular = texelFetch(atlasSpecular, min(texel, textureSize(atlasSpecular, 0) - 1), 0);
        n = wall == ivec2(0) ? labNormal(bumps) : vec3(wall, 0.0);
        vec3 light_ = frame.shadowLightDirection.xyz * space;
        if (light_.z > 0.0) sun = reliefSun(atlasNormals, face, hit, at, depth, light_);
    } else {
        albedo = terrainSampleAtlas(uv);
        bumps = texture(atlasNormals, uv);
        specular = texture(atlasSpecular, uv);
        n = labNormal(bumps);
    }
    if (isLamp(blockId) && (specular.a == 0.0 || specular.a == 1.0) && labKnown(specular)) {
        // the smallest copy of the map knows whether the texture glows anywhere
        float glow = textureLod(atlasSpecular, uv, 8.0).a;
        specular.a = glow > 0.0 ? GLOWS_ELSEWHERE : 0.0;
    } else if (specular.a == 1.0) {
        specular.a = 0.0;
    }
    outSurface = packSurface(space * n, specular, labOcclusion(bumps), sun);
    return albedo;
}
#endif

void main() {
#ifdef AMBER_MAPS
    vec4 albedo = mapped();
#else
    vec4 albedo = terrainSampleAtlas(uv);
#endif
    if (albedo.a < terrainAlphaCutout) {
        discard;
    }
    outAlbedo = vec4(albedo.rgb * tint, packId(blockId));
    outNormal = vec4(packNormal(normal), SURFACE_TERRAIN);
    outMaterial = vec4(light, ao, hidesSky(distance_));
}
