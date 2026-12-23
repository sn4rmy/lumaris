#version 460
#include <lumaris.glsl>
#include <lumaris_game.glsl>
#include "shaders/common.glsl"

// The game's sky elements into the pack's HDR sky (linear colour; alpha 0 where the game draws nothing, below the horizon).

in vec4 color;
in vec2 uv;
in vec2 light;
in vec3 position;
in vec3 normal;
out vec4 outSky;
out vec4 outSun;  // the sun alone (alpha only for the game's blending)

void main() {
    vec4 c = color;
    if (gameHas(2)) {
        vec4 t = texture(gameTexture, uv);
        if (t.a == 0.0) {
            discard;
        }
        c *= t;
    }
    vec3 rgb = srgbToLinear(c.rgb);
    int element = gameElement();
    bool sun = false;
    if (element == GAME_SKY_DISC) {
        // the game fades the dome into the fog colour towards the horizon
        float fog = clamp(length(position) / max(frame.fogRange.y, 1.0), 0.0, 1.0);
        rgb = mix(rgb, displayToScene(frame.fogColor.rgb), fog);
    } else if (element == GAME_CELESTIAL) {
        sun = dot(normalize(position), frame.sunDirection.xyz) > 0.9;
        rgb *= sun ? frame.options.sky_sun_brightness : 1.5;
    } else if (element == GAME_STARS) {
        rgb *= 2.0;
    }
    outSky = vec4(rgb, c.a);
    outSun = vec4(sun ? rgb : vec3(0.0), c.a);
}
