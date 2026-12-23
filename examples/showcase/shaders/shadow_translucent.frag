#version 460
#include <lumaris.glsl>
#include <lumaris_terrain.glsl>
#include "shaders/common.glsl"

// Multiplied into shadow_color ("blend": "multiply"): stacked panes multiply their colours. The vertex shader drops water.

in vec2 uv;
in vec3 tint;

out vec4 shadowColorOut;

void main() {
    vec4 c = textureLod(terrainAtlas, uv, 0.0) * vec4(tint, 1.0);
    // light passing a pane keeps the pane's colour in proportion to its opacity; a clear spot lets it through unchanged
    vec3 transmitted = mix(vec3(1.0), c.rgb, min(1.0, c.a * 2.0));
    shadowColorOut = vec4(transmitted, 1.0);
}
