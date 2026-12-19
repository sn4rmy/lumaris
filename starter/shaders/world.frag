#version 460
#include <lumaris.glsl>
#include <lumaris_terrain.glsl>

in vec2 uv;
in vec3 tint;     // biome colour of grass, leaves and water
in vec3 normal;
in vec2 light;    // x: from torches and lava, y: from the sky
in float shade;   // ambient occlusion

out vec4 albedo;
out vec4 surface_normal;
out vec4 surface_light;

void main() {
    vec4 color = terrainSampleAtlas(uv);
    if (color.a < terrainAlphaCutout) {
        discard;  // the gaps between leaves
    }
    albedo = vec4(color.rgb * tint, 1.0);  // alpha 1: there is something in this pixel
    surface_normal = vec4(normal, 0.0);
    surface_light = vec4(light, shade, 1.0);
}
