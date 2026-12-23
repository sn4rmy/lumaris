#version 460
#include <lumaris.glsl>

uniform sampler2D lower;   // smaller, already blurred level

in vec2 uv;
out vec4 outColor;

// 9-tap tent filter on the lower level, added to the current level
void main() {
    vec2 t = 1.0 / vec2(textureSize(lower, 0));
    vec3 sum = texture(lower, uv).rgb * 4.0;
    sum += (texture(lower, uv + vec2(-t.x, 0.0)).rgb + texture(lower, uv + vec2(t.x, 0.0)).rgb
          + texture(lower, uv + vec2(0.0, -t.y)).rgb + texture(lower, uv + vec2(0.0, t.y)).rgb) * 2.0;
    sum += texture(lower, uv + vec2(-t.x, -t.y)).rgb + texture(lower, uv + vec2(t.x, -t.y)).rgb
         + texture(lower, uv + vec2(-t.x, t.y)).rgb + texture(lower, uv + vec2(t.x, t.y)).rgb;
    outColor = vec4(sum / 16.0, 0.0);
}
