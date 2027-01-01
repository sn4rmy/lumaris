// The land beyond the chunks as Distant Horizons keeps it: 32 bytes for each quad, either the side of a box of blocks or a quad of a block's
// model, whose corners are in a table of their own.
layout(set = 2, binding = 0) uniform usamplerBuffer lumaris_farQuads;
layout(set = 2, binding = 4) uniform usamplerBuffer lumaris_farModels;
layout(location = 0) in ivec3 lumaris_farOrigin;  // of the piece of land, from the block the camera is in

flat out uvec3 lumaris_farTile;  // the tile of the texture, 0 for none; 1 if the uv is within one block's model; opacity, 0 to 255
out vec3 lumaris_farInside;      // just below the surface, from the block the camera is in
#ifdef LUMARIS_FAR_APART
out vec2 lumaris_farUv;
#endif

// down, up, north, south, west, east
const vec3 lumaris_farNormals[6] = vec3[6](vec3(0, -1, 0), vec3(0, 1, 0), vec3(0, 0, -1), vec3(0, 0, 1), vec3(-1, 0, 0), vec3(1, 0, 0));
// of a side's four corners: along the first and the second of its axes
const ivec2 lumaris_farCorners[24] = ivec2[24](
    ivec2(1, 0), ivec2(1, 1), ivec2(0, 1), ivec2(0, 0), ivec2(0, 0), ivec2(0, 1), ivec2(1, 1), ivec2(1, 0),
    ivec2(0, 0), ivec2(0, 1), ivec2(1, 1), ivec2(1, 0), ivec2(1, 0), ivec2(1, 1), ivec2(0, 1), ivec2(0, 0),
    ivec2(0, 0), ivec2(1, 0), ivec2(1, 1), ivec2(0, 1), ivec2(0, 1), ivec2(1, 1), ivec2(1, 0), ivec2(0, 0));

struct lumaris_FarCorner { vec3 position; vec3 normal; vec2 uv; };

ivec3 lumaris_signed(uvec3 value, int bits) {
    return ivec3(value << (32 - bits)) >> (32 - bits);
}

lumaris_FarCorner lumaris_farCorner(uvec4 a, uvec4 b, int corner) {
    uint flags = (b.w >> 8u) & 0xFFu;
    int side = int(flags & 7u);
    vec3 cell = vec3(a.x & 0xFFFFu, a.x >> 16u, a.y & 0xFFFFu);
    lumaris_FarCorner c;
    c.normal = lumaris_farNormals[side];
    if ((flags & 8u) != 0u) {
        // a model, in 256ths of a block
        uvec4 m = texelFetch(lumaris_farModels, int(a.z) * 4 + corner);
        ivec3 at = lumaris_signed(uvec3(m.x, m.x >> 16u, m.y), 16) + lumaris_signed(uvec3(b.x, b.x >> 10u, b.x >> 20u), 10);
        if (b.y != 0u) {
            // nothing sticks out of water that is lower than its block
            vec4 drop = vec4((uvec4(b.y) >> uvec4(0u, 8u, 16u, 24u)) & 0xFFu);
            vec2 xz = vec2(at.xz) / 256.0;
            at.y = min(at.y, int(floor(256.5 - mix(mix(drop.x, drop.y, xz.x), mix(drop.z, drop.w, xz.x), xz.y))));
        }
        c.position = cell + vec3(at) / 256.0;
        c.uv = vec2((m.y >> 16u) & 0xFFu, m.y >> 24u) / 255.0;
        return c;
    }
    float column = float(1u << ((b.w >> 16u) & 0xFFu));  // how many blocks wide one column of this land is
    vec2 at = vec2(lumaris_farCorners[side * 4 + corner]);
    vec2 size = vec2(a.z & 0xFFFFu, a.z >> 16u);
    vec2 reach = at * size;
    vec3 along = side >= 4 ? vec3(0.0, reach.y, reach.x) : side < 2 ? vec3(reach.x, 0.0, reach.y) : vec3(reach, 0.0);
    c.position = (cell + along) * vec3(column, 1.0, column);
    c.position.y -= float((b.y >> (8u * uint(corner))) & 0xFFu) / 256.0;
    if ((flags & 16u) != 0u) {
        c.uv = vec2(side == 2 || side == 5 ? 1.0 - at.x : at.x, side > 1 && at.y > 0.5 ? 0.0 : 1.0);
    } else {
        // the texture goes on from block to block
        vec3 p = c.position;
        c.uv = side == 0 ? vec2(p.x, -p.z) : side == 1 ? p.xz : side == 2 ? -p.xy : side == 3 ? vec2(p.x, -p.y) : side == 4 ? vec2(p.z, -p.y) : -p.zy;
    }
    // a hair wider than it is, or the sky shines through between two sizes of columns
    vec2 wider = (at * 2.0 - 1.0) * 0.01;
    c.position.xz += side >= 4 ? vec2(0.0, wider.x) : side < 2 ? wider : vec2(wider.x, 0.0);
    return c;
}

uvec4 lumaris_farQuad(int part) {
    return texelFetch(lumaris_farQuads, (gl_VertexIndex >> 2) * 2 + part);
}

vec3 lumaris_farStart() {
    return vec3(lumaris_farOrigin) + terrain.cameraOffset.xyz;
}

TerrainVertex terrainVertex() {
    int corner = gl_VertexIndex & 3;
    uvec4 a = lumaris_farQuad(0), b = lumaris_farQuad(1);
    uint flags = (b.w >> 8u) & 0xFFu;
    bool model = (flags & 8u) != 0u;
    lumaris_FarCorner c = lumaris_farCorner(a, b, corner);
    TerrainVertex vertex;
    vertex.position = c.position + lumaris_farStart();
    if ((flags & 32u) != 0u) {
        // something flat against the side of a block, which must not flicker with it
        vertex.position *= 0.999;
    }
    vertex.normal = c.normal;
    // the average colour of the block with its biome's; the texture only says how much a texel differs from it
    vertex.tint = unpackUnorm4x8(model || lumaris_farCorners[int(flags & 7u) * 4 + corner].y == 1 ? a.w : b.x).rgb;
    vertex.shade = 1.0;
    vertex.uv = c.uv;
    vertex.midUv = (lumaris_farCorner(a, b, 0).uv + lumaris_farCorner(a, b, 2).uv) * 0.5;
    vertex.light = vec2((b.w >> 4u) & 15u, b.w & 15u) / 15.0;
    vertex.blockId = int(b.z & 0xFFFFFFu);
    vertex.visibility = 1.0;
    lumaris_farTile = uvec3(a.y >> 16u, (flags & 24u) != 0u ? 1u : 0u, a.w >> 24u);
#ifdef LUMARIS_FAR_APART
    lumaris_farUv = c.uv;
#endif
    lumaris_farInside = c.position + vec3(lumaris_farOrigin) - (model ? vec3(0.0) : c.normal * 0.05);
    return vertex;
}

// One of the mod's sixteen: 1 leaves, 6 lava, 12 water, 13 grass, 15 what shines...
int lumaris_farMaterial() {
    return int(lumaris_farQuad(1).z >> 24u);
}

// The direction a quad of a model really looks in. The side it is sorted into is the one the game shades it as, which is up for plants.
vec3 lumaris_farFacing(vec3 normal) {
    uvec4 a = lumaris_farQuad(0);
    if ((lumaris_farQuad(1).w & 0x800u) == 0u) return normal;
    uint packed = texelFetch(lumaris_farModels, int(a.z) * 4).z;
    vec2 xy = vec2(packed & 255u, packed >> 8u & 255u) / 127.5 - 1.0;
    float z = 1.0 - abs(xy.x) - abs(xy.y);
    if (z < 0.0) xy = (1.0 - abs(xy.yx)) * mix(vec2(-1.0), vec2(1.0), greaterThanEqual(xy, vec2(0.0)));
    return normalize(vec3(xy, z));
}

int terrainBlockLight() {
    // not known: what shines has a light of 15 on it
    return 0;
}

vec4 terrainTangent() {
    int side = int((lumaris_farQuad(1).w >> 8u) & 7u);
    vec3 u = side < 2 || side == 3 ? vec3(1, 0, 0) : side == 2 ? vec3(-1, 0, 0) : side == 4 ? vec3(0, 0, 1) : vec3(0, 0, -1);
    vec3 v = side == 0 ? vec3(0, 0, -1) : side == 1 ? vec3(0, 0, 1) : vec3(0, -1, 0);
    return vec4(u, dot(cross(u, lumaris_farNormals[side]), v) < 0.0 ? -1.0 : 1.0);
}

vec3 terrainBlockCenter() {
    lumaris_FarCorner c = lumaris_farCorner(lumaris_farQuad(0), lumaris_farQuad(1), gl_VertexIndex & 3);
    return floor(c.position - c.normal * 0.05) + 0.5 + lumaris_farStart();
}
