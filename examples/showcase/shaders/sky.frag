#version 460
#include <lumaris.glsl>
#include <lumaris_game.glsl>
#include "shaders/random.glsl"
#include "shaders/milky_way.glsl"
#include "shaders/end_veils.glsl"
#define SKY_PASS
#include "shaders/sky_light.glsl"

// The pack's sky (linear colour) in place of the game's dome, its sun, moon and stars, and of the End's sky.
// Alpha stays 0 where the game draws no sky and where near blocks hide it.

uniform sampler2D gbufferMaterial;
uniform sampler2D milkyWay;
uniform sampler2D endVeils;

in vec4 color;
in vec2 uv;
in vec3 way;
in vec3 starWay;
out vec4 outSky;
out vec4 outSun;  // the sun, the moon and the stars alone, which clouds hide more than the sky (alpha only for the game's blending)

const float SUN_RADIUS = 0.044;
const float MOON_RADIUS = 0.048;  // about the game's

float pixelAngle() {
    return 2.0 / (frame.projectionMatrix[1][1] * frame.screenSize.y);
}

// A round sun, darker towards its rim, in a halo that thin haze makes around it. It melts into the haze as it goes down.
vec3 sunDisc(vec3 dir) {
    if ((frame.dimensionFlags & DIMENSION_SUN) == 0) return vec3(0.0);
    float a = distance(dir, frame.sunDirection.xyz);
    if (a > 0.5) return vec3(0.0);
    float r = min(a / SUN_RADIUS, 1.0);
    float disc = smoothstep(pixelAngle(), -pixelAngle(), a - SUN_RADIUS) * (0.55 + 0.45 * sqrt(1.0 - r * r));
    float halo = 0.10 * exp(-9.0 * max(a - SUN_RADIUS, 0.0)) * smoothstep(0.5, 0.3, a);
    return sunThroughAir(max(frame.sunDirection.y, 0.0), 1.0) * ((disc * frame.options.sky_sun_brightness + halo)
        * smoothstep(-0.07, 0.02, dir.y) * (1.0 - frame.rain));
}

// The dark plains of the Moon as they lie on the real one, north up: the direction from its middle (x to the right, y up) and the radius.
const vec3 MOON_SEAS[10] = vec3[](
    vec3(-0.23, 0.54, 0.34), vec3(0.26, 0.47, 0.20), vec3(0.51, 0.15, 0.26), vec3(0.82, 0.29, 0.15), vec3(0.77, -0.14, 0.21),
    vec3(0.55, -0.26, 0.11), vec3(-0.76, 0.28, 0.36), vec3(-0.62, -0.05, 0.28), vec3(-0.27, -0.33, 0.22), vec3(-0.57, -0.41, 0.13));

// The moon as a ball, at p on its disc (1 at the rim). The phase says from where the sun lights it.
vec3 moonDisc(vec2 p, float height) {
    float r = length(p);
    float rim = pixelAngle() / MOON_RADIUS;
    if (r > 1.0 + rim) return vec3(0.0);
    vec3 n = vec3(p, sqrt(max(1.0 - r * r, 0.0)));
    float rough = 0.6 * softNoise(n * 8.0) + 0.4 * softNoise(n * 19.0) - 0.5;

    float sea = 0.0;
    for (int i = 0; i < MOON_SEAS.length(); i++) {
        vec3 s = MOON_SEAS[i];
        float d = distance(n, vec3(s.xy, sqrt(1.0 - dot(s.xy, s.xy)))) + 0.22 * rough;
        sea = max(sea, smoothstep(1.15 * s.z, 0.75 * s.z, d));
    }
    float ground = mix(0.95, 0.40, sea) + 0.30 * rough + 0.25 * exp(-9.0 * distance(n, vec3(-0.14, -0.68, 0.72)));

    // 0 full, then waning, 4 new, then waxing, lit from the same side as the game's moon. The full moon is as bright at its rim as in the middle.
    float turn = 0.7853982 * float(frame.moonPhase);
    float lit = smoothstep(-0.02, 0.38, dot(n, vec3(sin(turn), 0.0, cos(turn))) + 0.10 * rough);
    // the Earth lights the rest a little, most at the new moon
    vec3 light = vec3(0.60, 0.63, 0.69) * lit + vec3(0.010, 0.014, 0.022) * (1.0 - cos(turn));
    return light * sunThroughAir(max(frame.moonDirection.y, 0.0), 0.4)
        * (max(ground, 0.1) * smoothstep(1.0 + rim, 1.0 - rim, r) * smoothstep(-0.07, 0.02, height));
}

const float STAR_CELLS = 64.0;

// The stars lie in the cells of a grid on the faces of a cube, at most one in each; `share`: how many cells have one. Few are bright.
vec3 starsAt(vec3 dir, float share) {
    vec3 a = abs(dir);
    int axis = a.x > a.y && a.x > a.z ? 0 : a.y > a.z ? 1 : 2;
    int u = (axis + 1) % 3, v = (axis + 2) % 3;
    float side = sign(dir[axis]);
    vec2 cell = floor((vec2(dir[u], dir[v]) / a[axis] * 0.5 + 0.5) * STAR_CELLS);
    uint state = hash(uint(cell.x) + 256u * uint(cell.y) + 65536u * uint(axis * 2 + int(side > 0.0)));
    if (random(state) > share) return vec3(0.0);
    vec2 place = (cell + 0.1 + 0.8 * vec2(random(state), random(state))) / STAR_CELLS * 2.0 - 1.0;
    vec3 star;
    star[axis] = side;
    star[u] = place.x;
    star[v] = place.y;
    float d = distance(dir, normalize(star)) / pixelAngle();
    if (d > 4.0) return vec3(0.0);
    // a dot of about a pixel, the bright ones a little larger
    bool big = random(state) < 0.14;
    float rank = random(state);
    d /= 0.62 + (big ? 0.45 * smoothstep(0.7, 1.0, rank) : 0.0);
    float light = (big ? 1.7 : 0.3) * (0.06 + 0.94 * pow(rank, 7.0));
    float twinkle = 1.0 + 0.28 * sin(frame.time * (1.5 + 3.0 * random(state)) + 6.2831853 * random(state));
    vec3 tint = mix(vec3(1.0, 0.80, 0.60), vec3(0.70, 0.83, 1.10), smoothstep(0.1, 0.6, random(state)));
    return tint * (light * twinkle * exp(-0.5 * d * d));
}

// The starry sky along a direction in its own frame: the Milky Way, dense with small stars, and stars everywhere else.
vec3 starrySky(vec3 dir) {
    float band = texture(milkyWay, milkyWayPoint(dir)).r;
    return mix(vec3(0.018, 0.030, 0.066), vec3(0.050, 0.060, 0.090), band * band) * band + starsAt(dir, 0.6 + 0.4 * band);
}

vec3 turned(vec3 dir, float angle) {
    float c = cos(angle), s = sin(angle);
    return vec3(c * dir.x - s * dir.z, dir.y, s * dir.x + c * dir.z);
}

// The sky of the End: veils of blue and turquoise light with stars behind them, brightest on one side. They turn once in an hour, the
// wisps in them the other way, so the veils change all the time, but slowly.
vec3 endSky(vec3 dir) {
    float turn = 6.2831853 / 3600.0 * frame.time;
    float veil = textureLod(endVeils, endVeilsPoint(turned(dir, turn)), 0.0).r;
    float wisps = textureLod(endVeils, endVeilsPoint(turned(dir, 1.0 - turn)), 0.0).g;
    float light = veil * (0.35 + 0.95 * wisps);
    float heart = 0.5 + 0.5 * dot(dir, END_HEART);
    heart *= heart * heart;
    float flash = frame.endFlash.w * exp(-2.2 * distance(dir, frame.endFlash.xyz));
    vec3 colour = mix(vec3(0.020, 0.050, 0.200), vec3(0.045, 0.330, 0.360), smoothstep(0.10, 0.65, light));
    colour += vec3(0.05, 0.30, 0.30) * smoothstep(0.45, 1.0, light);
    vec3 c = skyLightAt(dir, dir.y, 1.0) * (1.0 + 0.9 * heart);
    c += colour * (END_VEILS * light * (0.30 + 1.1 * heart + 2.0 * flash) * smoothstep(-0.75, 0.10, dir.y));
    c += vec3(0.05, 0.16, 0.19) * flash;
    return c + starsAt(dir, 0.8) * (0.9 - 0.6 * smoothstep(0.2, 0.9, light));
}

void main() {
    if (texelFetch(gbufferMaterial, ivec2(gl_FragCoord.xy), 0).a > 0.0) discard;  // nobody sees it there
    vec3 dir = normalize(way);
    int element = gameElement();
    outSun = vec4(0.0);
    if (element == GAME_SKY_DISC) {
        vec3 sun = sunDisc(dir);
        outSky = vec4(skyLightAt(dir, dir.y, 1.0) + sun, 1.0);
        outSun = vec4(sun, 1.0);
        return;
    }
    if (element == GAME_END_SKY) {
        outSky = vec4(endSky(dir) * (1.0 - max(frame.effects.y, frame.effects.z)), 1.0);
        return;
    }
    if (element == GAME_STARS) {
        // the long way through the air near the horizon hides them, and so does the light of day
        float clear = exp(-0.22 * (airMass(clamp(dir.y, 0.0, 1.0)) - 1.0)) * smoothstep(0.0, 0.06, dir.y);
        clear *= smoothstep(0.02, -0.14, frame.sunDirection.y) * (1.0 - now.game.a);
        clear *= smoothstep(-pixelAngle(), pixelAngle(), distance(dir, frame.moonDirection.xyz) - MOON_RADIUS);  // the moon is in front
        vec3 stars = clear > 0.004 ? starrySky(normalize(starWay)) * (2.0 * color.r * clear) : vec3(0.0);
        if (max(stars.r, stars.b) < 1e-4) discard;
        outSky = vec4(stars, 1.0);
        outSun = outSky;
        return;
    }
    if (element == GAME_CELESTIAL && dot(dir, frame.moonDirection.xyz) > 0.9) {
        outSky = vec4(moonDisc(normalize(starWay).xy / MOON_RADIUS, dir.y), color.a);
        outSun = outSky;
        return;
    }
    vec4 c = color;
    if (gameHas(2)) {
        vec4 t = texture(gameTexture, uv);
        if (t.a == 0.0) {
            discard;
        }
        c *= t;
    }
    vec3 light = srgbToLinear(c.rgb);
    if (element == GAME_CELESTIAL) light = 1.5 * mix(light, luminance(light) * vec3(0.55, 1.15, 1.20), 0.8);  // the flash in the End: a little brighter, in the colours of its sky
    outSky = vec4(light, c.a);
}
