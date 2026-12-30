#version 460
#include <lumaris.glsl>
#include <lumaris_game.glsl>
#include "shaders/translucent.glsl"

// Particles, rain and snow in the translucent layer.

in vec4 color;
in vec2 uv;
in vec2 light;
in vec3 position;
in vec3 normal;
flat in int particleId;

void main() {
    int element = gameElement();
    vec4 albedo = color;
    if (gameHas(2)) {
        albedo *= texture(gameTexture, uv);
    }
    if (element == GAME_WEATHER && cloud_quality != cloud_quality_off) {
        albedo.a *= 1.0-smoothstep(192.0,224.0,frame.cameraPosition.y+position.y);
    }
    if (albedo.a < (element == GAME_WEATHER || particleId == particle_floating ? 0.004 : 0.1) || hidden()) {
        discard;
    }
    if (hot_sparks && particleId == particle_fireworks) {
        // burning stars, not coloured paper
        vec3 c = srgbToLinear(albedo.rgb);
        outColor = vec4(2.2 * (c + 0.01 * max(c.r, max(c.g, c.b))) * albedo.a, albedo.a);
        outMask = vec4(0.0, albedo.a, 0.0, 0.0);
        return;
    }
    if (particleId == particle_floating) {
        // What floats in the water is violet in the game: pale specks here, so faint that they do not look like squares. The game draws them
        // before the water and they hide it, so there are none in front of its surface: they would be holes in it.
        vec3 way = normalize(position);
        float behind = length(viewRelativePosition(screenPoint(), max(texelFetch(sceneDepth, ivec2(gl_FragCoord.xy), 0).r, 1e-6)));
        if (underWater() && way.y * behind > airNow.water.a - 0.1) discard;
        albedo = vec4(0.62, 0.68, 0.62, 0.25 * albedo.a * smoothstep(0.5, 5.0, length(position)));
    }
    // The game's rain and its drops are a deep blue; drops of water have the colour of the light around them.
    float grey = max(albedo.g, 0.5 * (albedo.r + albedo.b));
    if (element == GAME_WEATHER || particleId == particle_drops) {
        albedo.rgb = mix(vec3(grey) * vec3(1.02, 1.12, 1.22), albedo.rgb, 0.12);
    }
    // particles and rain face the camera: light them from both sides like thin glass
    vec3 n = dot(normal, normal) > 0.0 ? normal : -normalize(position);
    // rain falls in the open: many layers of it, and none of them asks for more than the light there
    outColor = shadeTranslucent(srgbToLinear(albedo.rgb), albedo.a, n, position, light, airyLight(position, n, light.y, element != GAME_WEATHER));
    outMask = vec4(0.0, albedo.a, 0.0, 0.0);
}
