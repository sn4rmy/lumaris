#version 460
#include <lumaris.glsl>
#include <lumaris_game.glsl>
#include "shaders/translucent.glsl"

float rainfall() {
    return frame.rain * frame.climate.z;
}

// Particles, rain and snow in the translucent layer.

in vec4 color;
in vec2 uv;
in vec2 light;
in vec3 position;
in vec3 normal;

void main() {
    int element = gameElement();
    vec4 albedo = color;
    if (gameHas(2)) {
        albedo *= texture(gameTexture, uv);
    }
    if (element == GAME_WEATHER && cloud_quality != cloud_quality_off) {
        albedo.a *= 1.0-smoothstep(192.0,224.0,frame.cameraPosition.y+position.y);
    }
    if (albedo.a < (element == GAME_WEATHER ? 0.004 : 0.1)) {
        discard;
    }
    // The game's rain and its splashes are a deep blue; drops of water have the colour of the light around them. Particles do not say what
    // they are, so while it rains the ones as blue as water are taken for it.
    float grey = max(albedo.g, 0.5 * (albedo.r + albedo.b));
    if (element == GAME_WEATHER || (rainfall() > 0.0 && albedo.b > 1.35 * albedo.g && albedo.g > albedo.r)) {
        albedo.rgb = mix(vec3(grey) * vec3(1.02, 1.12, 1.22), albedo.rgb, 0.12);
    }
    // particles and rain face the camera: light them from both sides like thin glass
    vec3 n = dot(normal, normal) > 0.0 ? normal : -normalize(position);
    outColor = shadeTranslucent(srgbToLinear(albedo.rgb), albedo.a, n, position, light);
    outMask = vec4(0.0, albedo.a, 0.0, 0.0);
}
