#ifndef LUMARIS_RAYS_GLSL
#define LUMARIS_RAYS_GLSL
#include <lumaris.glsl>
#ifdef LUMARIS_RAYS
layout(set = 0, binding = 1) uniform accelerationStructureEXT lumarisScene;
layout(set = 0, binding = 2) uniform sampler2D rayAtlas;
#ifdef LUMARIS_RAY_ENTITIES
layout(set = 0, binding = 3) uniform texture2D lumarisRayTextures[LUMARIS_RAY_TEXTURES];
layout(set = 0, binding = 4) uniform sampler lumarisRaySampler;
#endif
layout(std430) readonly buffer LumarisRays {
    ivec4 origin;   // the block the scene is relative to; w: rayDistance()
    vec4  cutout;   // x: alpha from which a texel of a block with holes counts
    uvec4 meshes[]; // address of the quads, quads before those of geometry 1, kind
} world_rays;
layout(buffer_reference, std430, buffer_reference_align = 16) readonly buffer LumarisRayQuads { uvec4 data[]; };

// what a ray may hit, to be combined with |
const uint RAYS_TERRAIN = 1u;      // blocks, also those with holes: leaves, plants, glass
const uint RAYS_TRANSLUCENT = 2u;  // water, stained glass, ice
const uint RAYS_ENTITIES = 4u;     // models: mobs, players, items, chests, signs; needs "entities" in world_rays
const uint RAYS_SELF = 8u;         // the player (or what the camera looks out of) in first person, whom the screen does not show
const uint RAYS_ALL = 0xFFu;

struct RayHit {
    vec3  position;  // relative to the camera
    float distance;  // from the origin of the ray, in blocks
    vec3  normal;    // of the face, on the side the ray came from
    vec2  uv;        // block atlas coordinates
    vec3  tint;      // biome / block colour
    float shade;     // the game's directional shading times ambient occlusion
    vec2  light;     // x: block light, y: sky light, 0..1
    int   blockId;   // 1 + index into block_groups, 0 if the block is in no group
    int   entityId;  // 1 + index into entity_groups, 0 if the model is in no group, or it is no model
    uint  kind;      // RAYS_TERRAIN, RAYS_TRANSLUCENT, RAYS_ENTITIES or RAYS_SELF
    uint  look;      // of a model, for rayTexture: which texture, and its flash when hurt
};

// How far around the camera the scene has everything: the distance of world_rays, less while it is still being built.
float rayDistance() { return float(world_rays.origin.w); }

LumarisRayQuads lumarisRayQuad(int mesh, int geometry, int primitive, out uint at) {
    uvec4 entry = world_rays.meshes[mesh];
    at = 2u * ((geometry == 0 ? 0u : entry.z) + uint(primitive >> 1));
    return LumarisRayQuads(entry.xy);
}
uvec3 lumarisRayCorners(int primitive) {
    return (primitive & 1) == 0 ? uvec3(0u, 1u, 2u) : uvec3(2u, 3u, 0u);
}
vec2 lumarisRayUv(uvec4 corners, uvec3 c, vec3 weight) {
    return unpackUnorm2x16(corners[c.x]) * weight.x + unpackUnorm2x16(corners[c.y]) * weight.y + unpackUnorm2x16(corners[c.z]) * weight.z;
}
#ifdef LUMARIS_RAY_ENTITIES
// a model whose texture repeats, like the beam of an end crystal: bit 7 of its look
vec2 lumarisRayModelUv(uvec4 corners, uint look, uvec3 c, vec3 weight) {
    if ((look & 128u) == 0u) return lumarisRayUv(corners, c, weight);
    return fract(unpackHalf2x16(corners[c.x]) * weight.x + unpackHalf2x16(corners[c.y]) * weight.y + unpackHalf2x16(corners[c.z]) * weight.z);
}
#endif
bool lumarisRayCovered(int mesh, int geometry, int primitive, vec2 b) {
    uint at;
    LumarisRayQuads quads = lumarisRayQuad(mesh, geometry, primitive, at);
    uvec3 c = lumarisRayCorners(primitive);
    vec3 weight = vec3(1.0 - b.x - b.y, b);
#ifdef LUMARIS_RAY_ENTITIES
    if (world_rays.meshes[mesh].w >= RAYS_ENTITIES) {
        uvec4 look = quads.data[at + 1u];
        vec2 uv = lumarisRayModelUv(quads.data[at], look.x, c, weight);
        float alpha = textureLod(sampler2D(lumarisRayTextures[nonuniformEXT(look.x & 127u)], lumarisRaySampler), uv, 0.0).a;
        return alpha * float(look.z >> 24u) >= float(look.x >> 16u & 255u);
    }
#endif
    return textureLod(rayAtlas, lumarisRayUv(quads.data[at], c, weight), 0.0).a >= (world_rays.meshes[mesh].w == RAYS_TERRAIN ? world_rays.cutout.x : 0.01);
}
// false for a ray that hits nothing anyway, and for one the GPU must not get: a direction or an origin that is no number
bool lumarisRayStart(vec3 origin, vec3 direction, float reach, out vec3 p, out vec3 d) {
    p = vec3(frame.cameraBlock.xyz - world_rays.origin.xyz) + (frame.cameraFract.xyz + origin);
    float l = dot(direction, direction);
    d = direction * inversesqrt(l);
    return reach > 0.0 && l > 0.0 && l < 1e30 && dot(p, p) < 1e12;
}
#define LUMARIS_RAY_PROCEED(query) \
    while (rayQueryProceedEXT(query)) { \
        if (lumarisRayCovered(rayQueryGetIntersectionInstanceCustomIndexEXT(query, false), rayQueryGetIntersectionGeometryIndexEXT(query, false), \
            rayQueryGetIntersectionPrimitiveIndexEXT(query, false), rayQueryGetIntersectionBarycentricsEXT(query, false))) \
            rayQueryConfirmIntersectionEXT(query); \
    }

// The nearest thing on the ray within reach blocks. origin is relative to the camera, direction needs no unit length.
bool traceRay(vec3 origin, vec3 direction, float reach, uint mask, out RayHit hit) {
    vec3 p, d;
    if (!lumarisRayStart(origin, direction, reach, p, d)) return false;
    rayQueryEXT query;
    rayQueryInitializeEXT(query, lumarisScene, gl_RayFlagsNoneEXT, mask, p, 0.0, d, reach);
    LUMARIS_RAY_PROCEED(query)
    if (rayQueryGetIntersectionTypeEXT(query, true) == gl_RayQueryCommittedIntersectionNoneEXT) return false;
    int mesh = rayQueryGetIntersectionInstanceCustomIndexEXT(query, true);
    int primitive = rayQueryGetIntersectionPrimitiveIndexEXT(query, true);
    vec2 b = rayQueryGetIntersectionBarycentricsEXT(query, true);
    uint at;
    LumarisRayQuads quads = lumarisRayQuad(mesh, rayQueryGetIntersectionGeometryIndexEXT(query, true), primitive, at);
    uvec4 look = quads.data[at + 1u];
    uvec3 c = lumarisRayCorners(primitive);
    vec3 weight = vec3(1.0 - b.x - b.y, b);
    hit.distance = rayQueryGetIntersectionTEXT(query, true);
    hit.position = origin + d * hit.distance;
    vec2 octahedral = unpackSnorm4x8(look.y).zw;
    vec3 n = vec3(octahedral, 1.0 - abs(octahedral.x) - abs(octahedral.y));
    float fold = max(-n.z, 0.0);
    n.xy -= vec2(n.x < 0.0 ? -fold : fold, n.y < 0.0 ? -fold : fold);
    n = normalize(n);
    hit.normal = dot(n, d) > 0.0 ? -n : n;
    hit.tint = unpackUnorm4x8(look.z).rgb;
    hit.kind = world_rays.meshes[mesh].w;
    hit.look = 0u;
#ifdef LUMARIS_RAY_ENTITIES
    if (hit.kind >= RAYS_ENTITIES) {
        hit.uv = lumarisRayModelUv(quads.data[at], look.x, c, weight);
        hit.blockId = 0;
        hit.entityId = int(look.y & 0xFFFFu);
#ifdef LUMARIS_ENTITY_MOTION
        if ((look.x >> 24u) != 0u) hit.entityId = int(frame.entityMotion[hit.entityId & 511].w);
#endif
        hit.look = look.x;
        hit.shade = dot(hit.normal * hit.normal, vec3(0.6, hit.normal.y > 0.0 ? 1.0 : 0.5, 0.8));
        hit.light = unpackUnorm4x8(look.w).xy;
        return true;
    }
#endif
    hit.uv = lumarisRayUv(quads.data[at], c, weight);
    hit.entityId = 0;
    hit.blockId = int(look.y & 0xFFFFu);
    vec4 shade = unpackUnorm4x8(look.x);
    hit.shade = dot(vec3(shade[c.x], shade[c.y], shade[c.z]), weight);
    // eight values of five bits: block and sky light of each corner, across two words
    uvec3 block = c * 10u, sky = block + 5u;
    uint low = look.z >> 24u | look.w << 8u, high = look.w >> 24u;
    vec3 blockLight, skyLight;
    for (int i = 0; i < 3; i++) {
        blockLight[i] = float((block[i] < 32u ? low >> block[i] | (block[i] > 27u ? high << (32u - block[i]) : 0u) : high >> (block[i] - 32u)) & 31u);
        skyLight[i] = float((sky[i] < 32u ? low >> sky[i] | (sky[i] > 27u ? high << (32u - sky[i]) : 0u) : high >> (sky[i] - 32u)) & 31u);
    }
    hit.light = vec2(dot(blockLight, weight), dot(skyLight, weight)) / 30.0;
    return true;
}

// Whether anything at all is on the ray: for shadows, faster than traceRay.
bool rayBlocked(vec3 origin, vec3 direction, float reach, uint mask) {
    vec3 p, d;
    if (!lumarisRayStart(origin, direction, reach, p, d)) return false;
    rayQueryEXT query;
    rayQueryInitializeEXT(query, lumarisScene, gl_RayFlagsTerminateOnFirstHitEXT, mask, p, 0.0, d, reach);
    LUMARIS_RAY_PROCEED(query)
    return rayQueryGetIntersectionTypeEXT(query, true) != gl_RayQueryCommittedIntersectionNoneEXT;
}

// The colour of the texture where the ray hit, with the block's biome colour or the model's dye and flash; not lit. lod: mip level.
vec4 rayTexture(RayHit hit, float lod) {
#ifdef LUMARIS_RAY_ENTITIES
    if (hit.kind >= RAYS_ENTITIES) {
        vec4 c = textureLod(sampler2D(lumarisRayTextures[nonuniformEXT(hit.look & 127u)], lumarisRaySampler), hit.uv, lod) * vec4(hit.tint, 1.0);
        // the game's overlay: red for the hurt, white for a creeper about to explode
        uvec2 flash = uvec2(hit.look >> 8u, hit.look >> 12u) & 15u;
        c.rgb = flash.y < 8u ? mix(vec3(1.0, 0.0, 0.0), c.rgb, 178.0 / 255.0) : mix(vec3(1.0), c.rgb, 1.0 - float(flash.x) * 0.05);
        return c;
    }
#endif
    return textureLod(rayAtlas, hit.uv, lod) * vec4(hit.tint, 1.0);
}
vec4 rayTexture(RayHit hit) { return rayTexture(hit, 0.0); }
#else
#define traceRay traceRay_is_only_there_when_LUMARIS_RAYS_is_defined
#define rayBlocked rayBlocked_is_only_there_when_LUMARIS_RAYS_is_defined
#endif
#endif
