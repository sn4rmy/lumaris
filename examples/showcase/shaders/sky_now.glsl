#ifndef AMBER_SKY_NOW_GLSL
#define AMBER_SKY_NOW_GLSL

// What the sky looks like this frame: all that is the same in every direction, worked out once a frame (sky_now.comp and, for the sky
// pass, sky.vert) for skyLightAt() in sky_light.glsl.

#include "shaders/atmosphere.glsl"

const float SKY_BRIGHT = 0.90, SKY_WARMTH = 2.0;
// The pack's tint: overhead, along the horizon, and with a low sun on the side away from it and on its own
const vec3 SKY_ZENITH = vec3(0.68, 0.90, 1.12);
const vec3 SKY_HORIZON = vec3(0.80, 0.93, 1.08);
const vec3 SKY_COLD = vec3(0.98, 0.76, 1.16);
const vec3 SKY_WARM = vec3(1.12, 0.62, 0.30);

// Optical depth of the air straight up, a little dust with it, and of the ozone (after Hillaire 2020, table 1).
const vec3 AIR_DEPTH = vec3(0.066, 0.128, 0.285);
const vec3 OZONE_DEPTH = vec3(0.0098, 0.028, 0.0013);

const vec3 RAIN_GREY = vec3(1.00, 1.34, 1.71);  // the sky in rain, against the light of the game's, which is lilac: as grey as the clouds and a little lighter

struct SkyNow {
    vec4 cold;     // rgb: tint away from the sun, a: strength of the light scattered once
    vec4 warm;     // rgb: tint towards the sun, a: how much air the sunlight goes through
    vec4 often;    // rgb: strength of the light scattered more than once
    vec4 dust;     // rgb: the glow around the sun
    vec4 onceLow;  // what skyAir() says for the horizon and all below it, where most of the land is seen
    vec4 oftenLow;
    vec4 night;    // rgb: the sky of the night, a: strength of the glow around the moon
    vec4 biome;    // rgb: colour of the biome's own sky, a: how much it counts
    vec4 game;     // rgb: the game's fog colour, a: how much the game's sky counts instead of the pack's
    vec4 gameTop;  // rgb: the game's sky colour, a: at which height of the sky it gives way to the fog colour
    vec4 gameLow;  // rgb: what glows below where there is no sun, a: how far down that is, 0 without it
    vec4 place;    // rgb: the light every surface gets without the sky and without lamps (placeLights)
    vec4 lava;     // rgb: what the lava below adds on those that face down
};

// How much light the air at height y of the sky scatters, once and more often (SkyNow.cold.a, warm.a and often.rgb); a: how much dust
// lies along that way.
void skyAir(float y, float strength, float sunAir, vec3 more, out vec4 once, out vec4 often) {
    float air = airMass(0.5 * (y + sqrt(y * y + 0.03)));
    vec3 x = max(AIR_DEPTH * abs(air - sunAir), 1e-3);
    vec3 tint = mix(SKY_HORIZON, SKY_ZENITH, smoothstep(0.0, 0.6, y));
    once = vec4(tint * (strength * air) * AIR_DEPTH * exp(-AIR_DEPTH * min(air, sunAir)) * (1.0 - exp(-x)) / x, 0.0);
    often = vec4(tint * more * (1.0 - exp(-1.6 * air * AIR_DEPTH)), 1.0 - exp(-0.05 * air));
}

// The air where there is no sun, with `far` the game's fog colour: lighter than the game's, so that things stand out dark against it.
void otherAir(inout SkyNow s, vec3 far) {
    float seen = 1.0 - max(frame.effects.y, frame.effects.z);
    if (inTheEnd()) {
        s.game.rgb = END_HORIZON * seen;
        s.gameTop = vec4(END_ZENITH * seen, 0.12);
        s.gameLow = vec4(END_VOID * seen, 0.25);
        return;
    }
    // with night vision the game makes its fog as bright as it gets
    float strong = max(far.r, max(far.g, far.b)) * (1.0 - 0.85 * frame.effects.x);
    // biomes with a bright fog get less of a lift
    vec3 hue = biomeHue();
    vec3 air = max(mix(vec3(luminance(hue)), hue, AIR_HUE), vec3(0.02)) * (AIR_LIGHT * sqrt(strong) * seen);
    float height = max(frame.cameraPosition.y - float(frame.worldBounds.z), 3.0);
    vec3 lava = LAVA_LIGHT * (0.32 * LAVA_AIR * seen);
    s.game.rgb = mix(air, lava, 0.4 * overLava() * exp(-height / 20.0));
    s.gameTop = vec4(0.45 * air, 0.30);
    s.gameLow = vec4(mix(air, lava, 0.8 * overLava()), height / 60.0);
}

SkyNow skyNow() {
    SkyNow s;
    float e = frame.sunDirection.y;
    float high = smoothstep(0.05, 0.45, e);
    float air = min(airMass(max(e, 0.0)), 26.0);
    // ozone takes the orange out of a low sun's light, which keeps the sky overhead blue at sunset
    vec3 tint = exp(-1.1 * air * OZONE_DEPTH) * SKY_BRIGHT;
    s.cold = vec4(tint * mix(SKY_COLD, vec3(1.0), high), 0.375 * smoothstep(-0.16, 0.04, e));
    s.warm = vec4(tint * mix(SKY_WARM, vec3(1.0), high), air);
    s.often = vec4(exp(-0.11 * air * AIR_DEPTH) * (0.5 * smoothstep(-0.28, 0.12, e)), 0.0);
    s.dust = vec4(sunThroughAir(max(e, 0.0), 1.0) * mix(SKY_WARMTH * SKY_WARM, vec3(1.0), high)
        * ((1.0 + 0.5 * morningMist()) * smoothstep(-0.32, 0.04, e)), 0.0);

    skyAir(0.0, s.cold.a, s.warm.a, s.often.rgb, s.onceLow, s.oftenLow);

    // never quite black; the glow of the moon goes with its phase
    float dark = (1.0 - 0.6 * smoothstep(-0.2, 0.1, e)) * smoothstep(0.35, 0.0, e);
    s.night = vec4(vec3(0.0052, 0.0110, 0.031) * dark, 0.022 * dark * abs(4.0 - float(frame.moonPhase)) * 0.25);

    // some biomes have a sky of their own, like the grey one of the pale garden, and so may dimensions of mods: away from #78a7ff
    vec3 top = srgbToLinear(frame.skyColor.rgb);
    float light = luminance(top);
    vec3 hue = top / max(light, 1e-4);
    s.biome = vec4(hue, 0.85 * smoothstep(0.3, 1.4, distance(hue, vec3(0.485, 0.995, 2.577))) * smoothstep(0.002, 0.03, light));

    // the game's sky: all of it under water, in lava and where there is no sun; in rain, blindness and darkness as far as they have come.
    // In rain only its light counts, not its colour.
    bool sun = (frame.dimensionFlags & DIMENSION_SUN) != 0;
    float hidden = !sun || frame.cameraFluid != FLUID_NONE ? 1.0 : max(frame.effects.y, frame.effects.z);
    float share = max(frame.rain, hidden);
    float own = share > 0.0 ? 1.0 - hidden / share : 0.0;
    vec3 far = displayToScene(frame.fogColor.rgb);
    s.game = vec4(mix(far, luminance(far) * RAIN_GREY, own), share);
    s.gameTop = vec4(mix(top, light * RAIN_GREY, own), sun ? 16.0 / max(frame.fogRange.y, 1.0) : 1e6);
    s.gameLow = vec4(0.0);
    vec3 place, lava;
    placeLights(place, lava);
    s.place = vec4(place, 0.0);
    s.lava = vec4(lava, 0.0);
    if (!sun && frame.cameraFluid == FLUID_NONE) otherAir(s, far);
    return s;
}
#endif
