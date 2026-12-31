#ifndef LUMARIS_ENTITY_GLSL
#define LUMARIS_ENTITY_GLSL
#ifdef LUMARIS_ENTITY_MOTION
#include <lumaris.glsl>
#endif
// 0.0 for solid models, the game's cutout threshold otherwise
layout(constant_id = 1000) const float entityAlphaCutout = 0.0;
// How a vertex lies in the game's buffer: 4-byte words of a vertex + 256 * the first word of its uv + 65536 for cracks.
layout(constant_id = 1001) const int lumaris_entityLayout = 0;

layout(set = 2, binding = 0) uniform sampler2D entityTexture;
layout(set = 2, binding = 1) uniform sampler2D entityOverlayTexture;
layout(set = 2, binding = 2) uniform sampler2D entityLightmap;
// The maps of entityTexture from the player's resource pack, read with the same coordinates; flat and dull where there are none (lumaris_labpbr.glsl).
layout(set = 2, binding = 6) uniform sampler2D entityNormalMap;
layout(set = 2, binding = 7) uniform sampler2D entitySpecularMap;
layout(set = 2, binding = 3, std140) uniform LumarisEntityPass {
    mat4  projection;           // the projection the game draws the world with this frame (jitter included); shadow pass: shadow projection; hand program: the hand's
    mat4  modelView;            // camera rotation; shadow pass: shadow view
    ivec4 cameraBlockPosition;  // xyz: floor(camera position); w: 1 when entityClipPosition uses the draw's own model-view
    vec4  cameraOffset;         // xyz: cameraBlockPosition - camera position
    ivec4 shadowCascade;        // x: the cascade being drawn in the shadow pass, 0 elsewhere
} entityPass;
layout(set = 2, binding = 4, std140) uniform LumarisEntityDraw {
    mat4 modelView;             // the game's model-view of this draw: the camera rotation, with a small depth offset for decals
} lumaris_entityDraw;

struct EntityVertex {
    vec3  position;   // relative to the camera, world axes, in blocks
    vec3  normal;     // world space, unit length; (0, 0, 0) for models without normals (blocks carried by entities)
    vec4  color;      // vertex colour (tint, dyed leather, ...)
    vec2  uv;         // coordinates in entityTexture
    vec2  light;      // x: block light, y: sky light, 0..1
    ivec2 overlay;    // texel of entityOverlayTexture: the red hurt flash and the white flash of a creeper about to explode
    int   entityId;   // 1 + index into entity_groups, 0 if the entity is in no group
    int   blockId;    // cracks: 1 + index into block_groups of the block they are on, 0 if it is in none; 0 for everything else
};

#ifdef LUMARIS_VERTEX_SHADER
invariant gl_Position;
layout(location = 0) in vec3 lumaris_Position;
layout(location = 1) in vec4 lumaris_Color;
layout(location = 2) in vec2 lumaris_UV0;
layout(location = 3) in ivec2 lumaris_UV1;
layout(location = 4) in ivec2 lumaris_UV2;
layout(location = 5) in vec4 lumaris_Normal;

EntityVertex entityVertex() {
    EntityVertex v;
    v.position = lumaris_Position;
    float len = length(lumaris_Normal.xyz);
    v.normal = len > 0.0 ? lumaris_Normal.xyz / len : vec3(0.0);
    v.color = lumaris_Color;
    v.uv = lumaris_UV0;
    v.light = clamp(vec2(lumaris_UV2) / 240.0, 0.0, 1.0);
    v.overlay = lumaris_UV1 & 15;
    // end portals have no overlay to carry it in: theirs is the number of the instance, 0 for everything else
    v.entityId = ((lumaris_UV1.x >> 4) | ((lumaris_UV1.y >> 4) << 11)) + gl_InstanceIndex;
    v.blockId = 0;
    if (lumaris_entityLayout >= 65536) {
        // cracks: the block and the light there, where the light of others is
        bool known = lumaris_UV2.y < 0;
        v.blockId = known ? lumaris_UV2.x & 0xFFFF : 0;
        v.light = known ? vec2(lumaris_UV2.y & 15, (lumaris_UV2.y >> 4) & 15) / 15.0 : vec2(1.0);
    }
#ifdef LUMARIS_ENTITY_MOTION
    if ((v.entityId & 65536) != 0) v.entityId = int(frame.entityMotion[v.entityId & 511].w);
#endif
    return v;
}

// The game's buffer of these models.
layout(set = 2, binding = 5) uniform usamplerBuffer lumaris_entityVertices;

vec3 lumaris_modelPosition(int vertex) {
    int at = vertex * (lumaris_entityLayout & 255);
    return uintBitsToFloat(uvec3(texelFetch(lumaris_entityVertices, at).x, texelFetch(lumaris_entityVertices, at + 1).x, texelFetch(lumaris_entityVertices, at + 2).x));
}

vec2 lumaris_modelUv(int vertex) {
    int at = vertex * (lumaris_entityLayout & 255) + ((lumaris_entityLayout >> 8) & 255);
    return uintBitsToFloat(uvec2(texelFetch(lumaris_entityVertices, at).x, texelFetch(lumaris_entityVertices, at + 1).x));
}

// The first of the four vertices of this face, -1 if they cannot be read.
int lumaris_modelFace() {
    return lumaris_entityLayout == 0 || textureSize(lumaris_entityVertices) < 64 ? -1 : gl_VertexIndex - ((gl_VertexIndex - gl_BaseVertex) & 3);
}

// The middle of this face's piece of the texture, like TerrainVertex.midUv.
vec2 entityMidUv() {
    int face = lumaris_modelFace();
    return face < 0 ? lumaris_UV0 : (lumaris_modelUv(face) + lumaris_modelUv(face + 1) + lumaris_modelUv(face + 2) + lumaris_modelUv(face + 3)) * 0.25;
}

// The normal of the face itself, for models without normals of their own.
vec3 entityFaceNormal() {
    int face = lumaris_modelFace();
    vec3 n = face < 0 ? vec3(0.0) : cross(lumaris_modelPosition(face + 2) - lumaris_modelPosition(face), lumaris_modelPosition(face + 3) - lumaris_modelPosition(face + 1));
    return dot(n, n) > 0.0 ? normalize(n) : vec3(0.0, 1.0, 0.0);
}

// Cracks: the middle of the block they are on, relative to the camera like EntityVertex.position. As terrainBlockCenter() for the block itself.
vec3 entityBlockCenter() {
    int face = lumaris_modelFace();
    vec3 middle = face < 0 ? lumaris_Position
        : (lumaris_modelPosition(face) + lumaris_modelPosition(face + 1) + lumaris_modelPosition(face + 2) + lumaris_modelPosition(face + 3)) * 0.25;
    return floor(middle - entityFaceNormal() * 0.01 - entityPass.cameraOffset.xyz) + 0.5 + entityPass.cameraOffset.xyz;
}

// Like terrainTangent(): xyz: where the texture's u grows on this face, w: 1 or -1, so that cross(tangent.xyz, normal) * tangent.w is where v grows.
vec4 entityTangent() {
    int face = lumaris_modelFace();
    if (face < 0) {
        return vec4(1.0, 0.0, 0.0, 1.0);
    }
    vec3 first = lumaris_modelPosition(face);
    vec3 a = lumaris_modelPosition(face + 1) - first;
    vec3 b = lumaris_modelPosition(face + 2) - first;
    vec2 firstUv = lumaris_modelUv(face);
    vec2 aUv = lumaris_modelUv(face + 1) - firstUv;
    vec2 bUv = lumaris_modelUv(face + 2) - firstUv;
    float turn = aUv.x * bUv.y - bUv.x * aUv.y < 0.0 ? -1.0 : 1.0;
    vec3 u = (a * bUv.y - b * aUv.y) * turn;
    vec3 v = (b * aUv.x - a * bUv.x) * turn;
    if (dot(u, u) == 0.0) {
        return vec4(1.0, 0.0, 0.0, 1.0);
    }
    vec3 normal = dot(lumaris_Normal.xyz, lumaris_Normal.xyz) > 0.0 ? lumaris_Normal.xyz : cross(a, b);
    return vec4(normalize(u), dot(cross(u, normal), v) < 0.0 ? -1.0 : 1.0);
}
#endif

// The game's transform: use it for gl_Position so entities and terrain share one depth.
vec4 entityClipPosition(vec3 position) {
    mat4 modelView = entityPass.cameraBlockPosition.w != 0 ? lumaris_entityDraw.modelView : entityPass.modelView;
    return entityPass.projection * modelView * vec4(position, 1.0);
}

// The overlay colour for EntityVertex.overlay: mix(overlay.rgb, albedo, overlay.a) as the game does.
vec4 entityOverlayColor(ivec2 overlay) {
    return texelFetch(entityOverlayTexture, overlay, 0);
}

// The game's lightmap colour for a light value (x: block, y: sky).
vec3 entityLightmapColor(vec2 light) {
    return texture(entityLightmap, (light * 15.0 + 0.5) / 16.0).rgb;
}
#endif
