layout(set = 2, binding = 0) uniform usamplerBuffer lumaris_terrainData;
layout(location = 0) in ivec3 lumaris_chunkPosition;
layout(location = 1) in float lumaris_chunkVisibility;
layout(location = 2) in ivec2 lumaris_bufferOffsets;

vec3 lumaris_cornerPosition(int bakedIndex, int corner) {
    return uintBitsToFloat(texelFetch(lumaris_terrainData, bakedIndex + corner * LUMARIS_BAKED_CORNER_TEXELS).xyz);
}

vec2 lumaris_cornerUv(int bakedIndex, int corner) {
    int texel = bakedIndex + corner * LUMARIS_BAKED_CORNER_TEXELS;
    return uintBitsToFloat(uvec2(texelFetch(lumaris_terrainData, texel).w, texelFetch(lumaris_terrainData, texel + 1).x));
}

TerrainVertex terrainVertex() {
    int face = gl_VertexIndex >> 2;
    int corner = gl_VertexIndex & 3;
    int faceStart = lumaris_bufferOffsets.x + face * LUMARIS_FACE_TEXELS;
    uvec4 word0 = texelFetch(lumaris_terrainData, faceStart);
    uvec4 word1 = texelFetch(lumaris_terrainData, faceStart + 1);

    vec3 cellOffset = vec3(ivec3(word0.x & 0xFFu, (word0.x >> 8) & 0xFFu, (word0.x >> 16) & 0xFFu) - 7) / 15.0;
    int bakedIndex = lumaris_bufferOffsets.y + int(word1.y) * LUMARIS_BAKED_FACE_TEXELS;
    uvec4 cornerData = texelFetch(lumaris_terrainData, bakedIndex + corner * LUMARIS_BAKED_CORNER_TEXELS);
    uint v = texelFetch(lumaris_terrainData, bakedIndex + corner * LUMARIS_BAKED_CORNER_TEXELS + 1).x;

    TerrainVertex vertex;
    vec3 local = cellOffset + uintBitsToFloat(cornerData.xyz);
    vertex.position = local + vec3(lumaris_chunkPosition - terrain.cameraBlockPosition.xyz) + terrain.cameraOffset.xyz;

    // from the diagonals, as in the meshes for Sodium: flowing water is not flat
    vec3 n = cross(lumaris_cornerPosition(bakedIndex, 2) - lumaris_cornerPosition(bakedIndex, 0),
        lumaris_cornerPosition(bakedIndex, 3) - lumaris_cornerPosition(bakedIndex, 1));
    vertex.normal = dot(n, n) > 0.0 ? normalize(n) : vec3(0.0, 1.0, 0.0);

    vertex.tint = vec3((word0.y >> 8) & 0xFFu, (word0.y >> 16) & 0xFFu, (word0.y >> 24) & 0xFFu) / 255.0;
    vertex.shade = float((word0.z >> (8u * uint(corner))) & 0xFFu) / 255.0;
    vertex.uv = vec2(uintBitsToFloat(cornerData.w), uintBitsToFloat(v));
    vertex.midUv = (lumaris_cornerUv(bakedIndex, 0) + lumaris_cornerUv(bakedIndex, 1) + lumaris_cornerUv(bakedIndex, 2)
        + lumaris_cornerUv(bakedIndex, 3)) * 0.25;
    uint lightPair = corner < 2 ? word0.w : word1.x;
    uint light = (lightPair >> (16u * uint(corner & 1))) & 0xFFFFu;
    vertex.light = clamp(vec2(light & 0xFFu, light >> 8) / 240.0, 0.0, 1.0);
    vertex.blockId = int(word1.z & 0xFFFFu);
    vertex.visibility = lumaris_chunkVisibility;
    return vertex;
}

// the light the block itself gives off, 0 to 15
int terrainBlockLight() {
    return int(texelFetch(lumaris_terrainData, lumaris_bufferOffsets.x + (gl_VertexIndex >> 2) * LUMARIS_FACE_TEXELS + 1).z >> 16);
}

// xyz: where the texture's u grows on this face, w: 1 or -1, so that cross(tangent.xyz, normal) * tangent.w is where v grows
vec4 terrainTangent() {
    int face = lumaris_bufferOffsets.y
        + int(texelFetch(lumaris_terrainData, lumaris_bufferOffsets.x + (gl_VertexIndex >> 2) * LUMARIS_FACE_TEXELS + 1).y) * LUMARIS_BAKED_FACE_TEXELS;
    vec3 first = lumaris_cornerPosition(face, 0);
    vec3 a = lumaris_cornerPosition(face, 1) - first;
    vec3 b = lumaris_cornerPosition(face, 2) - first;
    vec2 firstUv = lumaris_cornerUv(face, 0);
    vec2 aUv = lumaris_cornerUv(face, 1) - firstUv;
    vec2 bUv = lumaris_cornerUv(face, 2) - firstUv;
    float turn = aUv.x * bUv.y - bUv.x * aUv.y < 0.0 ? -1.0 : 1.0;
    vec3 u = (a * bUv.y - b * aUv.y) * turn;
    vec3 v = (b * aUv.x - a * bUv.x) * turn;
    if (dot(u, u) == 0.0) {
        return vec4(1.0, 0.0, 0.0, 1.0);
    }
    return vec4(normalize(u), dot(cross(u, cross(a, b)), v) < 0.0 ? -1.0 : 1.0);
}

// the middle of the block this face belongs to, relative to the camera like TerrainVertex.position
vec3 terrainBlockCenter() {
    int faceStart = lumaris_bufferOffsets.x + (gl_VertexIndex >> 2) * LUMARIS_FACE_TEXELS;
    uint cell = texelFetch(lumaris_terrainData, faceStart).x;
    int face = lumaris_bufferOffsets.y + int(texelFetch(lumaris_terrainData, faceStart + 1).y) * LUMARIS_BAKED_FACE_TEXELS;
    vec3 a = lumaris_cornerPosition(face, 0);
    vec3 b = lumaris_cornerPosition(face, 1);
    vec3 c = lumaris_cornerPosition(face, 2);
    vec3 d = lumaris_cornerPosition(face, 3);
    vec3 n = cross(c - a, d - b);
    vec3 middle = (a + b + c + d) * 0.25 - (dot(n, n) > 0.0 ? normalize(n) : vec3(0.0)) * 0.01;
    vec3 local = vec3(ivec3(cell & 0xFFu, (cell >> 8) & 0xFFu, (cell >> 16) & 0xFFu) - 7) / 15.0 + middle;
    return floor(local) + 0.5 + vec3(lumaris_chunkPosition - terrain.cameraBlockPosition.xyz) + terrain.cameraOffset.xyz;
}
