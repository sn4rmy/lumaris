#ifndef AMBER_OTHER_WORLDS_GLSL
#define AMBER_OTHER_WORLDS_GLSL

// The light of places without a sun: the Nether, the End and what mods add. The air itself glows there, far things stand dark in front
// of it, and that is most of the mood (after Gjol and Svendsen, "INSIDE Rendering", GDC 2016, and Ng, "The Art of Firewatch", GDC 2015).

#include "shaders/common.glsl"

// The Nether. PLACE_LIGHT: light without a source, times that of the game; PLACE_HUE: how much of the biome's colour is in it.
// AIR_LIGHT: how bright the air is, AIR_HUE: how strong its colour. LAVA_UP: the light of the lava below on what faces down, LAVA_AIR: in the air.
const float PLACE_LIGHT = 8.0, PLACE_HUE = 0.50, AIR_LIGHT = 0.66, AIR_HUE = 1.15, LAVA_UP = 1.0, LAVA_AIR = 1.3;
// Blocks: how the air takes the place of things. Only over far land (Distant Horizons, which switches the game's fog off): the game's ends the view after 96.
const float NETHER_HAZE = 120.0, NETHER_CLEAR = 10.0;

// The End. The light from straight above, that of the sky from everywhere, and what the bright side of the sky adds from there.
const vec3 END_LIGHT = vec3(0.055, 0.125, 0.215), END_SKY = vec3(0.030, 0.060, 0.105), END_GLOW = vec3(0.030, 0.100, 0.130);
const vec3 END_ZENITH = vec3(0.007, 0.020, 0.055), END_HORIZON = vec3(0.020, 0.080, 0.110), END_VOID = vec3(0.008, 0.026, 0.050);
const float END_VEILS = 0.70, END_HAZE = 160.0;  // blocks

const vec3 LAVA_LIGHT = vec3(1.0, 0.30, 0.06);
const vec3 END_FLASH = vec3(0.12, 0.28, 0.40);
const vec3 END_HEART = vec3(-0.6124, 0.3420, -0.7128);  // towards the bright side of the End's sky

bool withoutSun() {
    return (frame.dimensionFlags & DIMENSION_SUN) == 0;
}

bool inTheEnd() {
    return (frame.dimensionFlags & DIMENSION_END_SKY) != 0;
}

// 1 where a sea of lava lies under everything: under a ceiling, in the heat. Dimensions of mods may be like that too, or cold.
float overLava() {
    return (frame.dimensionFlags & (DIMENSION_CEILING | DIMENSION_SUN)) == DIMENSION_CEILING ? smoothstep(1.2, 1.9, frame.climate.x) : 0.0;
}

// The game's fog has another colour in every biome of the Nether: that colour alone, its strongest part 1.
vec3 biomeHue() {
    vec3 c = srgbToLinear(frame.fogColor.rgb);
    return c / max(max(c.r, max(c.g, c.b)), 1e-4);
}

// The light every surface gets without the sky and without lamps, and what the lava below adds to those that face down.
void placeLights(out vec3 light, out vec3 lava) {
    light = lava = vec3(0.0);
    if (!withoutSun()) return;
    float game = PLACE_LIGHT * luminance(srgbToLinear(frame.ambientLight.rgb)) * frame.options.ambient_strength;
    if (inTheEnd()) {
        light = 0.1 * game * vec3(0.30, 0.75, 1.10);  // the End has its sky for that
        return;
    }
    vec3 hue = mix(vec3(1.0), biomeHue(), PLACE_HUE);
    light = hue * inversesqrt(max(luminance(hue), 0.05)) * game;
    lava = LAVA_LIGHT * (LAVA_UP * game * overLava());
}

// The flash in the End's sky lights the land for some seconds.
vec3 endFlashOn(vec3 n, float skyLight) {
    if (!inTheEnd()) return vec3(0.0);
    return END_FLASH * (frame.endFlash.w * (0.3 + 0.7 * max(dot(n, frame.endFlash.xyz), 0.0)) * skyLight * skyLight * frame.options.ambient_strength);
}
#endif
