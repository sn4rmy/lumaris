#define main lumaris_packMain
flat in uvec3 lumaris_farTile;
in vec3 lumaris_farInside;
// true for the pieces of land that reach to where the chunks are
layout(constant_id = 1001) const bool lumaris_farMeetsChunks = true;
#ifdef LUMARIS_FAR_APART
// A pack with a projection of its own for this land, which says by itself where the land begins: see lumaris_farBehind in far_vertex.glsl.
const float lumaris_farBehind = 1.0 / 1099511627776.0;
in vec2 lumaris_farUv;
#else
layout(set = 2, binding = 5, std430) readonly buffer LumarisDrawnSections {
    ivec4 camera;    // the chunk section the camera is in; w: the lowest section of the world
    ivec4 size;      // x: sections along a side, a power of two, y: height of the world in sections, z: view distance in chunks
    vec4  offset;    // xyz: the camera's block from the corner of its section; w: view distance in blocks if that is what counts, or 0
    uint  bits[];
} lumaris_drawn;

// Whether the chunk renderer draws the section with this point, given from the block the camera is in.
bool lumaris_chunkDrawn(vec3 point) {
    ivec3 away = ivec3(floor((point + lumaris_drawn.offset.xyz) / 16.0));
    ivec3 section = away + lumaris_drawn.camera.xyz;
    int y = section.y - lumaris_drawn.camera.w;
    int view = lumaris_drawn.size.z;
    if (any(greaterThan(abs(away), ivec3(view + 1))) || y < 0 || y >= lumaris_drawn.size.y) return false;
    if (lumaris_drawn.offset.w > 0.0) {
        // the nearest point of the section with a block around it, from the camera
        vec3 low = vec3(away) * 16.0 - lumaris_drawn.offset.xyz;
        vec3 near = clamp(vec3(0.0), low - 1.0, low + 17.0) + terrain.cameraOffset.xyz;
        if (dot(near.xz, near.xz) >= lumaris_drawn.offset.w * lumaris_drawn.offset.w || abs(near.y) >= lumaris_drawn.offset.w) return false;
    } else {
        ivec2 d = max(abs(away.xz) - 1, ivec2(0));
        if (d.x * d.x + d.y * d.y >= view * view || abs(away.y) > view) return false;
    }
    int width = lumaris_drawn.size.x;
    int bit = ((section.z & width - 1) * width + (section.x & width - 1)) * lumaris_drawn.size.y + y;
    return (lumaris_drawn.bits[bit >> 5] >> (bit & 31) & 1u) != 0u;
}

#endif

// In texels: the corner of the tile, and the place in it.
vec2 lumaris_farCorner() {
    return vec2(lumaris_farTile.x & 255u, lumaris_farTile.x >> 8u) * 16.0;
}

vec2 lumaris_farPlace(vec2 uv) {
    return (lumaris_farTile.y != 0u ? clamp(uv, 0.0, 0.999) : fract(uv)) * 16.0;
}

// The gaps in plants.
bool lumaris_farGap(vec2 uv) {
    return lumaris_farTile.x != 0u && lumaris_farTile.y != 0u && texelFetch(terrainAtlas, ivec2(lumaris_farCorner() + lumaris_farPlace(uv)), 0).a == 0.0;
}

// As the mod stores it: rgb * 2 is how the texel differs from the average colour of the block, a how much of that counts.
vec4 lumaris_farTexel(vec2 uv) {
    vec2 atlas = vec2(textureSize(terrainAtlas, 0));
    return textureGrad(terrainAtlas, (lumaris_farCorner() + lumaris_farPlace(uv)) / atlas, dFdx(uv) * 16.0 / atlas, dFdy(uv) * 16.0 / atlas);
}

void lumaris_leaveToChunks() {
#ifdef LUMARIS_FAR_APART
    // nearer than the near plane of its projection, where the depth is that of other things; gaps, which few packs look for
    if (lumaris_farMeetsChunks && (gl_FragCoord.z >= lumaris_farBehind || lumaris_farGap(lumaris_farUv))) discard;
#else
    if (lumaris_farMeetsChunks && lumaris_chunkDrawn(lumaris_farInside)) discard;
#endif
}

// How the texture differs from the average colour of the block, which is in the tint; how opaque it is.
vec4 terrainSampleAtlas(vec2 uv) {
    float opacity = float(lumaris_farTile.z) / 255.0;
    if (lumaris_farTile.x == 0u) return vec4(vec3(1.0), opacity);
    vec4 tile = lumaris_farTexel(uv);
    // the tile of a translucent block holds its opacity
    return vec4(mix(vec3(1.0), tile.rgb * 2.0, tile.a), lumaris_farGap(uv) ? 0.0 : lumaris_farTile.z < 255u ? tile.a : 1.0);
}
