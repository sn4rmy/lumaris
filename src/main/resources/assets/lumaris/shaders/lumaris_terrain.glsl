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
#if defined(LUMARIS_RAY_GEOMETRY)
// Not for drawing: this shader says where the blocks of "moving" in world_rays are, for rays. The vertices come from what Lumaris keeps of them.
layout(buffer_reference, std430, buffer_reference_align = 16) readonly buffer LumarisMovingData { uvec4 data[]; };
layout(buffer_reference, std430, buffer_reference_align = 4) writeonly buffer LumarisMovedPositions { float at[]; };
layout(push_constant) uniform LumarisMoving {
    uvec2 quads;    // as lumaris_rays.glsl reads them
    uvec2 rest;     // the corners, 16 bits for each coordinate, then the light the block gives off
    uvec2 moved;    // two triangles for each quad
    float reach;
    float unused;
    ivec4 section;  // its corner, from the block the camera is in
} lumaris_moving;

uvec4 lumaris_quadData(int part) {
    return LumarisMovingData(lumaris_moving.quads).data[(gl_VertexIndex >> 2) * 2 + part];
}

vec3 lumaris_corner(int corner) {
    ivec3 at = corner * 3 + ivec3(0, 1, 2);
    vec3 p;
    for (int i = 0; i < 3; i++) {
        uint pair = LumarisMovingData(lumaris_moving.rest).data[(gl_VertexIndex >> 2) * 2 + (at[i] >> 3)][(at[i] >> 1) & 3];
        p[i] = float((at[i] & 1) == 0 ? pair & 0xFFFFu : pair >> 16);
    }
    return p / 2048.0 - 8.0;
}

vec3 lumaris_sectionCorner() {
    return vec3(lumaris_moving.section.xyz) + terrain.cameraOffset.xyz;
}

vec2 lumaris_cornerUv(int corner) {
    return unpackUnorm2x16(lumaris_quadData(0)[corner]);
}

TerrainVertex terrainVertex() {
    int corner = gl_VertexIndex & 3;
    uvec4 look = lumaris_quadData(1);
    TerrainVertex vertex;
    vertex.position = lumaris_corner(corner) + lumaris_sectionCorner();
    vec3 n = cross(lumaris_corner(2) - lumaris_corner(0), lumaris_corner(3) - lumaris_corner(1));
    vertex.normal = dot(n, n) > 0.0 ? normalize(n) : vec3(0.0, 1.0, 0.0);
    vertex.tint = unpackUnorm4x8(look.z).rgb;
    vertex.shade = unpackUnorm4x8(look.x)[corner];
    vertex.uv = lumaris_cornerUv(corner);
    vertex.midUv = (lumaris_cornerUv(0) + lumaris_cornerUv(1) + lumaris_cornerUv(2) + lumaris_cornerUv(3)) * 0.25;
    // five bits for block and sky light of each corner, across two words
    uint low = look.z >> 24 | look.w << 8, high = look.w >> 24;
    int bit = corner * 10;
    uint pair = bit == 0 ? low : bit == 30 ? low >> 30 | high << 2 : low >> bit;
    vertex.light = vec2(pair & 31u, (pair >> 5) & 31u) / 30.0;
    vertex.blockId = int(look.y & 0xFFFFu);
    vertex.visibility = 1.0;
    return vertex;
}

int terrainBlockLight() {
    return int(LumarisMovingData(lumaris_moving.rest).data[(gl_VertexIndex >> 2) * 2 + 1].z);
}

vec4 terrainTangent() {
    vec3 first = lumaris_corner(0), a = lumaris_corner(1) - first, b = lumaris_corner(2) - first;
    vec2 firstUv = lumaris_cornerUv(0), aUv = lumaris_cornerUv(1) - firstUv, bUv = lumaris_cornerUv(2) - firstUv;
    float turn = aUv.x * bUv.y - bUv.x * aUv.y < 0.0 ? -1.0 : 1.0;
    vec3 u = (a * bUv.y - b * aUv.y) * turn, v = (b * aUv.x - a * bUv.x) * turn;
    return dot(u, u) == 0.0 ? vec4(1.0, 0.0, 0.0, 1.0) : vec4(normalize(u), dot(cross(u, cross(a, b)), v) < 0.0 ? -1.0 : 1.0);
}

vec3 terrainBlockCenter() {
    vec3 middle = (lumaris_corner(0) + lumaris_corner(1) + lumaris_corner(2) + lumaris_corner(3)) * 0.25;
    return floor(middle - terrainVertex().normal * 0.01) + 0.5 + lumaris_sectionCorner();
}

void lumaris_moveTo(vec3 position) {
    int corner = gl_VertexIndex & 3;
    vec3 rest = lumaris_corner(corner);
    vec3 by = position - (rest + lumaris_sectionCorner());
    // comes to rest where the scene stops following
    by *= clamp(4.0 - 4.0 * length(rest + lumaris_sectionCorner()) / lumaris_moving.reach, 0.0, 1.0);
    // also false for what is no number, which must not get into the scene
    vec3 p = dot(by, by) < 4096.0 ? rest + by : rest;
    int quad = (gl_VertexIndex >> 2) * 18;
    LumarisMovedPositions moved = LumarisMovedPositions(lumaris_moving.moved);
    int first = quad + (corner < 3 ? corner : 4) * 3;
    moved.at[first] = p.x;
    moved.at[first + 1] = p.y;
    moved.at[first + 2] = p.z;
    // the first and the third corner are in both triangles
    if ((corner & 1) == 0) {
        int second = quad + (corner == 0 ? 5 : 3) * 3;
        moved.at[second] = p.x;
        moved.at[second + 1] = p.y;
        moved.at[second + 2] = p.z;
    }
}
#elif defined(LUMARIS_FAR)
%s
#elif !defined(LUMARIS_GENERATED)
%s
#endif
#endif

// The game's transform: use it for gl_Position so the depth matches the game's depth buffer.
vec4 terrainClipPosition(vec3 position) {
#ifdef LUMARIS_RAY_GEOMETRY
    lumaris_moveTo(position);
#endif
    return terrain.projection * terrain.modelView * vec4(position, 1.0);
}

#if defined(LUMARIS_FRAGMENT_SHADER) && defined(LUMARIS_FAR)
%s
#elif defined(LUMARIS_FRAGMENT_SHADER)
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
