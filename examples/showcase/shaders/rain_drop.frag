#version 460
#include <lumaris.glsl>
#include <lumaris_terrain.glsl>
#include "shaders/translucent.glsl"
in vec2 local;
in vec3 position;
flat in vec4 look;
flat in float seed;

void main() {
    float alpha = 0.0;
    if (look.x >= 0.0) {
        // six droplets thrown up in arcs
        float t = look.x;
        for (int k = 0; k < 6; k++) {
            float a = fract(seed * 17.0 + float(k) * 0.618);
            float b = fract(seed * 31.0 + float(k) * 0.381);
            vec2 at = vec2((float(k) - 2.5) / 2.5 * (0.25 + 0.6 * t) + 0.2 * (a - 0.5), 4.0 * (0.35 + 0.6 * b) * t * (1.0 - t));
            float r = length((local - at) * vec2(1.0, 1.3)) / (0.13 - 0.05 * t);
            alpha = max(alpha, 1.0 - smoothstep(0.5, 1.0, r));
        }
        alpha *= 0.45 * (1.0 - t * t);
    } else {
        alpha = 0.5 * (1.0 - local.x * local.x) * smoothstep(0.0, 0.2, local.y) * (1.0 - smoothstep(0.5, 1.0, local.y));
    }
    if (alpha < 0.03 || hidden()) discard;
    outColor = shadeTranslucent(vec3(0.72, 0.80, 0.88), alpha, -normalize(position), position, look.zw);
    outMask = vec4(0.0, alpha, 0.0, 0.0);
}
