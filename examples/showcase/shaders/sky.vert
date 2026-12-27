#version 460
#include <lumaris.glsl>
#include <lumaris_game.glsl>
#include "shaders/view.glsl"
#include "shaders/sky_now.glsl"

// The game's sky elements. The pack paints the sky and the stars itself, so the dome and the first of the star quads become one triangle
// over the whole screen; the sunrise glow, the other stars and the game's square sun are folded away. The moon is painted on the game's
// quad (sky.frag), and the End stays.

out vec4 color;
out vec2 uv;
out vec3 way;      // from the camera into the sky, not of length 1
out vec3 starWay;  // the same in the frame of the starry sky, which turns with it; the moon: to its right, its top and towards it
flat out SkyNow now;

void main() {
    GameVertex v = gameVertex();
    color = v.color * gameDraw.colorModulator;
    uv = v.uv;
    way = v.position;
    starWay = way;
    now = skyNow();
    gl_Position = gameClipPosition(v.position);

    int element = gameElement();
    bool stars = element == GAME_STARS;
    if (stars || element == GAME_SKY_DISC) {
        // the vertices after the third repeat the second one: whatever winding the game's pipeline shows, one triangle has it
        vec2 corner = gl_VertexIndex == 0 ? vec2(-1.0) : gl_VertexIndex == 2 ? vec2(3.0, -1.0) : vec2(-1.0, 3.0);
        gl_Position = vec4(corner, 0.0, 1.0);
        way = wayThrough(corner * 0.5 + 0.5 - frame.jitter.xy * frame.screenSize.zw);
        starWay = transpose(mat3(gameDraw.modelView)) * (mat3(gamePass.viewRotation) * way);
    } else if (element == GAME_SUNRISE || (element == GAME_CELESTIAL && dot(normalize(v.position), frame.sunDirection.xyz) > 0.9)) {
        gl_Position = vec4(2.0, 2.0, 0.0, 1.0);
    } else if (element == GAME_CELESTIAL) {
        // the game's quad lies across the way to the moon: its x points to the right as seen from the ground, its z up
        mat3 quad = transpose(mat3(gamePass.viewRotation)) * mat3(gameDraw.modelView);
        starWay = vec3(dot(way, normalize(quad[0])), dot(way, normalize(quad[2])), dot(way, frame.moonDirection.xyz));
    }
}
