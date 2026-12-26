#ifndef AMBER_SHADOW_MAP_GLSL
#define AMBER_SHADOW_MAP_GLSL
#include <lumaris_shadow.glsl>
// The sun's shadow map and the stained glass in it. The pack uses cascades, so all three are arrays.
uniform sampler2DArrayShadow shadowMap;             // shadow_depth, with "compare": true
uniform sampler2DArrayShadow shadowMapTranslucent;  // shadow_depth_translucent, the same with glass in it
uniform sampler2DArray shadowColor;                 // shadow_color: the glass colour the sun passed through

// The colour sunlight has at a point of the map: that of the glass if it lies behind some (in front of the opaque depth, behind the depth
// with the glass), else white.
vec3 sunThroughGlass(vec2 st, int cascade, float reference) {
    float behindGlass = 1.0 - texture(shadowMapTranslucent, vec4(st, float(cascade), reference));
    vec3 glass = behindGlass > 0.0 ? textureLod(shadowColor, vec3(st, float(cascade)), 0.0).rgb : vec3(1.0);
    return mix(vec3(1.0), glass, behindGlass);
}
#endif
