#ifndef LUMARIS_ENTITY_GLSL
#define LUMARIS_ENTITY_GLSL
#ifdef LUMARIS_ENTITY_MOTION
#include <lumaris.glsl>
#endif
// 0.0 for solid models, the game's cutout threshold otherwise
layout(constant_id = 1000) const float entityAlphaCutout = 0.0;

layout(set = 2, binding = 0) uniform sampler2D entityTexture;
layout(set = 2, binding = 1) uniform sampler2D entityOverlayTexture;
layout(set = 2, binding = 2) uniform sampler2D entityLightmap;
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
#ifdef LUMARIS_ENTITY_MOTION
    if ((v.entityId & 65536) != 0) v.entityId = int(frame.entityMotion[v.entityId & 511].w);
#endif
    return v;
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
