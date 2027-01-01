#ifndef LUMARIS_GLSL
#define LUMARIS_GLSL
layout(set = 0, binding = 0, std140) uniform LumarisFrame {
    mat4  viewMatrix;
    mat4  projectionMatrix;
    mat4  viewMatrixInverse;
    mat4  projectionMatrixInverse;
    mat4  prevViewMatrix;
    mat4  prevProjectionMatrix;
    vec4  cameraPosition;
    vec4  prevCameraPosition;
    vec4  cameraMotion;
    vec4  sunDirection;
    vec4  moonDirection;
    vec4  screenSize;
    vec4  jitter;
    float time;
    float deltaTime;
    int   frameIndex;
    float rain;
    float dayFactor;
    float nearPlane;
    float farPlane;
    int   historyValid;
    mat4  shadowViewMatrix;
    mat4  shadowProjectionMatrix;
    vec4  shadowLightDirection;
    vec4  shadowMapSize;
    float shadowDistance;
    float thunder;
    int   moonPhase;
    float starBrightness;
    vec4  skyColor;
    vec4  fogColor;
    vec4  sunsetColor;
    vec4  fogRange;
    mat4  handProjectionMatrix;
    mat4  handProjectionMatrixInverse;
    vec4  fogEnd;
    mat4  shadowCascadeViewProjection[4];
    vec4  shadowCascadeSize;
    vec4  shadowCascadeSplit;
    int   shadowCascadeCount;
    int   cameraFluid;
    int   worldDay;
    float worldTime;
    ivec4 cameraBlock;
    vec4  cameraFract;
    vec4  cameraLight;
    vec4  climate;
    vec4  effects;
    vec4  playerEye;
    ivec4 worldBounds;
    ivec4 heldLight;
    float wetness;
    float lightningFlash;
    float gamma;
    float cloudHeight;
    vec4  endFlash;
    vec4  biomeWeights[4];
    int   dimensionFlags;
    int   cameraView;
    vec2  renderScale;
    vec4  displaySize;
    vec4  ambientLight;
    float farDistance;
    float chunkDistance;
#ifdef LUMARIS_ENTITY_MOTION
    vec4  entityMotion[512];
#endif
#ifdef LUMARIS_DYNAMIC_OPTIONS
    LumarisOptions options;
#endif
#ifdef LUMARIS_PASS_AGES
    LumarisAges age;
#endif
} frame;

const int FLUID_NONE = 0;
const int FLUID_WATER = 1;
const int FLUID_LAVA = 2;
const int FLUID_POWDER_SNOW = 3;
const int DIMENSION_SKY_LIGHT = 1;
const int DIMENSION_CEILING = 2;
const int DIMENSION_SUN = 4;
const int DIMENSION_END_SKY = 8;
const int DIMENSION_FIXED_TIME = 16;

// how much of a biome group (biome_<name>) the camera is in, 0..1
float biomeWeight(int group) {
    return frame.biomeWeights[group >> 2][group & 3];
}
#endif
