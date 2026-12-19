#version 460
#include <lumaris.glsl>

uniform sampler2D albedo;
uniform sampler2D surface_normal;
uniform sampler2D surface_light;
uniform sampler2D scene_depth;
uniform sampler2D hand_depth;
uniform sampler2D sky_color;

#include "shaders/lib.glsl"
#include "shaders/lighting.glsl"

in vec2 uv;
out vec4 lit;

void main() {
    ivec2 pixel = ivec2(gl_FragCoord.xy);
    vec3 sky = toLinear(texelFetch(sky_color, pixel, 0).rgb);
    vec4 surface = texelFetch(albedo, pixel, 0);
    if (surface.a == 0.0) {
        lit = vec4(sky, 1.0);
        return;
    }
    float hand = texelFetch(hand_depth, pixel, 0).r;
    vec3 position = hand > 0.0 ? handPosition(uv, hand) : worldPosition(uv, texelFetch(scene_depth, pixel, 0).r);
    vec3 normal = normalize(texelFetch(surface_normal, pixel, 0).xyz);
    vec3 light = texelFetch(surface_light, pixel, 0).rgb;

    vec3 color = lightSurface(toLinear(surface.rgb), position, normal, light);
    lit = vec4(applyFog(color, position, sky), 1.0);
}
