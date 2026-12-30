#ifndef LUMARIS_GAME_GLSL
#define LUMARIS_GAME_GLSL
layout(set = 2, binding = 0) uniform sampler2D gameTexture;
layout(set = 2, binding = 1) uniform sampler2D gameLightmap;
layout(set = 2, binding = 2, std140) uniform LumarisGamePass {
    mat4 projection;    // the projection the game draws the world with this frame (jitter included)
    mat4 viewRotation;  // camera rotation
} gamePass;
layout(set = 2, binding = 3, std140) uniform LumarisGameDraw {
    mat4 modelView;      // the game's model-view of this draw (camera rotation, times the sun's or moon's for them)
    mat4 textureMatrix;
    vec4 colorModulator; // the draw's colour: the sky colour for the sky disc, star brightness, ...
    vec3 modelOffset;
} gameDraw;
layout(set = 2, binding = 4, std140) uniform LumarisCloudInfo {
    vec4 color;
    vec3 offset;
    vec3 cellSize;
} lumaris_cloudInfo;
layout(set = 2, binding = 5) uniform isamplerBuffer lumaris_cloudFaces;
layout(push_constant) uniform LumarisGameFormat {
    int flags;        // 1: colour, 2: uv, 4: light, 8: clouds, 16: the outline of a block
    int element;      // GAME_*
    int block;        // of the outline: the block's id, above it the light there
    float lineWidth;  // of the outline
} lumaris_gameFormat;

// what the game is drawing (gameElement())
const int GAME_OTHER = 0;
const int GAME_SKY_DISC = 1;           // the sky colour dome above the horizon
const int GAME_SUNRISE = 2;            // the sunrise and sunset glow
const int GAME_CELESTIAL = 3;          // sun, moon and the flash in the End (tell them apart by direction: frame.sunDirection, frame.endFlash)
const int GAME_STARS = 4;
const int GAME_END_SKY = 5;
const int GAME_PARTICLE_OPAQUE = 6;
const int GAME_PARTICLE_TRANSLUCENT = 7;
const int GAME_WEATHER = 8;            // rain and snow
const int GAME_CLOUDS = 9;
const int GAME_OUTLINE = 10;           // the lines around the block the player aims at

int gameElement() {
    return lumaris_gameFormat.element;
}

// true if the draw's vertices have this attribute: 1 colour, 2 uv (a texture), 4 light
bool gameHas(int what) {
    return (lumaris_gameFormat.flags & what) != 0;
}

struct GameVertex {
    vec3 position;  // relative to the camera, world axes, in blocks (the sky: a large dome around the camera)
    vec4 color;     // vertex colour (1 if the format has none); not multiplied by gameDraw.colorModulator
    vec2 uv;        // coordinates in gameTexture (0 if the format has none); outline: x: blocks along the line, y: 0..1 across it
    vec2 light;     // x: block light, y: sky light, 0..1 (particles, weather and the outline; 1, 1 for others)
    vec3 normal;    // clouds: the face's normal; outline: which way the line goes; (0, 0, 0) for everything else
    int particleId; // particles: particle_<name> of the pack's particle_groups, 0 if the kind is in none
    int blockId;    // the outline and particles that are pieces of a block: block_<name> of the pack's block_groups, or 0
};

// The outline: how wide the game draws it, as a part of the height of the picture.
float gameLineWidth() {
    return lumaris_gameFormat.lineWidth;
}

// The outline: the middle of the block it is around, relative to the camera like GameVertex.position.
vec3 gameBlockCenter() {
    return gameDraw.modelOffset;
}

#ifdef LUMARIS_VERTEX_SHADER
invariant gl_Position;
layout(location = 0) in vec3 lumaris_Position;
layout(location = 1) in vec4 lumaris_Color;
layout(location = 2) in vec2 lumaris_UV0;
layout(location = 3) in ivec2 lumaris_UV2;
layout(location = 4) in vec4 lumaris_Normal;
layout(location = 5) in float lumaris_Along;

// how many ids of particles there are, 0 included: the rest of the number in the light's spare bits is the block's
#ifndef LUMARIS_PARTICLE_IDS
#define LUMARIS_PARTICLE_IDS 1
#endif

vec3 lumaris_worldRelative(vec3 local) {
    vec3 view = (gameDraw.modelView * vec4(local, 1.0)).xyz;
    return transpose(mat3(gamePass.viewRotation)) * view;
}

GameVertex lumaris_cloudVertex() {
    const vec3 normals[6] = vec3[](vec3(0, -1, 0), vec3(0, 1, 0), vec3(0, 0, -1), vec3(0, 0, 1), vec3(-1, 0, 0), vec3(1, 0, 0));
    const float shades[6] = float[](0.7, 1.0, 0.8, 0.8, 0.9, 0.9);
    int quadVertex = gl_VertexIndex % 4;
    int index = (gl_VertexIndex / 4) * 3;
    int cellX = texelFetch(lumaris_cloudFaces, index).r;
    int cellZ = texelFetch(lumaris_cloudFaces, index + 1).r;
    int flags = texelFetch(lumaris_cloudFaces, index + 2).r;
    int direction = flags & 7;
    bool inside = (flags & 16) != 0;
    bool topColor = (flags & 32) != 0;
    cellX = (cellX << 1) | ((flags & 128) >> 7);
    cellZ = (cellZ << 1) | ((flags & 64) >> 6);
    int corner = direction * 4 + (inside ? 3 - quadVertex : quadVertex);
    vec3 faceVertex = vec3((0xF03CC3 >> corner) & 1, (0x6666F0 >> corner) & 1, (0xC3F066 >> corner) & 1);
    vec3 local = faceVertex * lumaris_cloudInfo.cellSize + vec3(cellX, 0, cellZ) * lumaris_cloudInfo.cellSize + lumaris_cloudInfo.offset;
    GameVertex v;
    v.position = lumaris_worldRelative(local);
    v.color = vec4(vec3(topColor ? 1.0 : shades[direction]), 1.0) * lumaris_cloudInfo.color;
    v.uv = vec2(0.0);
    v.light = vec2(1.0);
    v.normal = normals[direction] * (inside ? -1.0 : 1.0);
    v.particleId = 0;
    v.blockId = 0;
    return v;
}

GameVertex gameVertex() {
    int flags = lumaris_gameFormat.flags;
    if ((flags & 8) != 0) {
        return lumaris_cloudVertex();
    }
    GameVertex v;
    if ((flags & 16) != 0) {
        int block = lumaris_gameFormat.block;
        v.position = lumaris_Position;
        v.color = lumaris_Color;
        v.uv = vec2(lumaris_Along, gl_VertexIndex & 1);
        v.light = vec2((block >> 16) & 15, (block >> 20) & 15) / 15.0;
        v.normal = normalize(lumaris_Normal.xyz);
        v.particleId = 0;
        v.blockId = block & 0xFFFF;
        return v;
    }
    v.position = lumaris_worldRelative(lumaris_Position);
    v.color = (flags & 1) != 0 ? lumaris_Color : vec4(1.0);
    v.uv = (flags & 2) != 0 ? lumaris_UV0 : vec2(0.0);
    v.light = (flags & 4) != 0 ? clamp(vec2(lumaris_UV2 & 0xff) / 240.0, 0.0, 1.0) : vec2(1.0);
    v.normal = vec3(0.0);
    int id = ((lumaris_UV2.x >> 8) & 0xff) | (lumaris_UV2.y & 0xff00);
    v.particleId = id % LUMARIS_PARTICLE_IDS;
    v.blockId = id / LUMARIS_PARTICLE_IDS;
    return v;
}

// gl_Position of a corner of the outline: `position` on the line, which goes along `direction`, moved to its side. `width` as in gameLineWidth()
vec4 gameLinePosition(vec3 position, vec3 direction, float width) {
    // a little closer to the camera than the block, as the game does it
    mat4 transform = gamePass.projection * gamePass.viewRotation;
    vec4 here = transform * vec4(position * (1.0 - 1.0 / 256.0), 1.0);
    vec4 there = transform * vec4((position + direction) * (1.0 - 1.0 / 256.0), 1.0);
    float aspect = abs(gamePass.projection[1][1] / gamePass.projection[0][0]);
    vec2 way = (there.xy / there.w - here.xy / here.w) * vec2(aspect, 1.0);
    vec2 across = dot(way, way) > 0.0 ? normalize(vec2(-way.y, way.x)) : vec2(1.0, 0.0);
    across *= (across.x < 0.0 ? -width : width) * ((gl_VertexIndex & 1) == 0 ? 1.0 : -1.0);
    return here + vec4(across.x / aspect, across.y, 0.0, 0.0) * here.w;
}
#endif

// the game's transform of GameVertex.position, for gl_Position (in the last shader before the fragment shader); the outline gets its width here
vec4 gameClipPosition(vec3 position) {
#ifdef LUMARIS_VERTEX_SHADER
    if ((lumaris_gameFormat.flags & 16) != 0) {
        return gameLinePosition(position, normalize(lumaris_Normal.xyz), gameLineWidth());
    }
#endif
    return gamePass.projection * gamePass.viewRotation * vec4(position, 1.0);
}

// the game's lightmap colour for GameVertex.light, sampled as the game does
vec3 gameLightmapColor(vec2 light) {
    return texture(gameLightmap, clamp(light * (240.0 / 255.0) + 0.5 / 16.0, vec2(0.5 / 16.0), vec2(15.5 / 16.0))).rgb;
}
#endif
