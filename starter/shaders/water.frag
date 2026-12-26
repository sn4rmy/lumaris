#version 460
#include <lumaris.glsl>
#include <lumaris_terrain.glsl>

uniform sampler2D lit;          // the world behind the water
uniform sampler2D scene_depth;
uniform sampler2D sky_color;

#include "shaders/lib.glsl"
#include "shaders/lighting.glsl"

in vec2 uv;
in vec3 tint;
in vec3 normal;
in vec3 position;
in vec2 light;
in float shade;
flat in int blockId;

out vec4 layer;  // colour times alpha, alpha

// Small waves: the slope of a few sines over the world position.
vec3 waves(vec3 n) {
    if (!water_waves || abs(n.y) < 0.9) {
        return n;
    }
    vec2 p = position.xz + frame.cameraPosition.xz;
    vec2 slope = 0.030 * vec2(1.0, 0.3) * cos(dot(p, vec2(1.0, 0.3)) * 1.7 + frame.time * 1.6)
               + 0.020 * vec2(-0.4, 1.0) * cos(dot(p, vec2(-0.4, 1.0)) * 2.3 + frame.time * 2.1)
               + 0.012 * vec2(0.7, -0.8) * cos(dot(p, vec2(0.7, -0.8)) * 4.1 + frame.time * 2.9);
    return normalize(vec3(-slope.x, sign(n.y), -slope.y));
}

void main() {
    vec4 color = terrainSampleAtlas(uv);
    ivec2 pixel = ivec2(gl_FragCoord.xy);
    vec2 screen = gl_FragCoord.xy * frame.screenSize.zw;
    vec3 sky = toLinear(texelFetch(sky_color, pixel, 0).rgb);
    vec3 n = normalize(normal);
    vec3 surface = lightSurface(toLinear(color.rgb * tint), position, n, vec3(light, shade));

    if (blockId != block_water) {  // glass, ice, slime and honey
        layer = vec4(applyFog(surface, position, sky) * color.a, color.a);
        return;
    }

    n = waves(n);
    vec3 view = normalize(position);
    float behind = texelFetch(scene_depth, pixel, 0).r;
    // the more water the light passes, the less of the ground shows; 0 is the sky, so there is nothing behind
    float thickness = behind > 0.0 ? length(worldPosition(screen, behind)) - length(position) : 64.0;
    float clear = exp(-max(thickness, 0.0) * 0.18);

    // water mirrors more at flat angles; under a roof there is no sky to mirror
    float mirror = 0.02 + 0.98 * pow(1.0 - clamp(dot(-view, n), 0.0, 1.0), 5.0);
    vec3 up = reflect(view, n);
    vec3 reflected = mix(toLinear(frame.fogColor.rgb), toLinear(frame.skyColor.rgb), smoothstep(0.0, 0.4, up.y)) * light.y;
    float glint = pow(max(dot(up, frame.shadowLightDirection.xyz), 0.0), 300.0) * sunlight(position, n, light.y);

    float alpha = 1.0 - clear * (1.0 - mirror) * 0.85;
    vec3 water = mix(surface * 0.6, reflected, mirror) + glint * frame.options.sun_strength;
    layer = vec4(applyFog(water, position, sky) * alpha, alpha);
}
