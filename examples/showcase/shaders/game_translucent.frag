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
    // particles and rain face the camera: light them from both sides like thin glass
    vec3 n = dot(normal, normal) > 0.0 ? normal : -normalize(position);
    outColor = shadeTranslucent(srgbToLinear(albedo.rgb), albedo.a, n, position, light);
    outMask = vec4(0.0, albedo.a, 0.0, 0.0);
}
