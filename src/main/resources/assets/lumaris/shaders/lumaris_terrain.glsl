#ifndef LUMARIS_TERRAIN_GLSL
#define LUMARIS_TERRAIN_GLSL
%s
// 0.0 for the solid layer, the game's cutout threshold for the cutout layer
layout(constant_id = 1000) const float terrainAlphaCutout = 0.0;

layout(set = 2, binding = 1) uniform sampler2D terrainAtlas;
layout(set = 2, binding = 2) uniform sampler2D terrainLightmap;
layout(set = 2, binding = 3, std140) uniform LumarisTerrain {
    mat4  projection;           // the projection the game draws the world with this frame (jitter included)
    mat4  modelView;            // the game's terrain model-view (camera rotation)
    ivec4 cameraBlockPosition;  // xyz: floor(camera position)
    vec4  cameraOffset;         // xyz: cameraBlockPosition - camera position
    ivec4 shadowCascade;        // x: the cascade being drawn in the shadow pass, 0 elsewhere
} terrain;

struct TerrainVertex {
    vec3  position;    // relative to the camera, world axes, in blocks
    vec3  normal;      // world space, unit length, from the quad's corners
    vec3  tint;        // biome / block colour
    float shade;       // the game's directional shading times ambient occlusion
    vec2  uv;          // block atlas coordinates
    vec2  midUv;       // middle of the face in the atlas: uv.y < midUv.y at the upper corners of a plant
    vec2  light;       // x: block light, y: sky light, 0..1
    int   blockId;     // 1 + index into block_groups, 0 if the block is in no group
    float visibility;  // < 1 while a freshly loaded chunk fades in
};

#ifdef LUMARIS_VERTEX_SHADER
invariant gl_Position;
#ifndef LUMARIS_GENERATED
%s
#endif
#endif

// The game's transform: use it for gl_Position so the depth matches the game's depth buffer.
vec4 terrainClipPosition(vec3 position) {
    return terrain.projection * terrain.modelView * vec4(position, 1.0);
}

#ifdef LUMARIS_FRAGMENT_SHADER
// The block atlas as the game shows it: each texel flat, only the border between two texels blended over about one
// screen pixel, mipmaps when minified. The atlas sampler filters linearly, so plain texture() blurs magnified blocks.
vec4 terrainSampleAtlas(vec2 uv) {
    vec2 texel = uv * vec2(textureSize(terrainAtlas, 0));
    vec2 texelsPerPixel = min(fwidth(texel), vec2(1.0));
    vec2 border = floor(texel + 0.5);
    vec2 sharp = border + clamp((texel - border) / max(texelsPerPixel, vec2(1e-4)), -0.5, 0.5);
    return textureGrad(terrainAtlas, sharp / vec2(textureSize(terrainAtlas, 0)), dFdx(uv), dFdy(uv));
}
#endif

// The game's lightmap colour for a light value (x: block, y: sky).
vec3 terrainLightmapColor(vec2 light) {
    return texture(terrainLightmap, (light * 15.0 + 0.5) / 16.0).rgb;
}
#endif
