#ifndef AMBER_ATMOSPHERE_GLSL
#define AMBER_ATMOSPHERE_GLSL

// Aerial haze, one model for everything at a distance: lit terrain (lighting pass), water and glass (translucent pass) and the
// clouds. The air is densest at sea level and thins out exponentially above it, so valleys and lowlands far away haze over while
// the view from a mountain or from the air keeps its contrast. Along a straight ray the optical depth of such air has a closed form,
// so it costs a few instructions per pixel. The light the haze adds is the pack's sky in that direction, so far terrain melts into the
// sky behind it.

#include "shaders/common.glsl"
#include "shaders/other_worlds.glsl"
#include "shaders/now.glsl"

// The light of the sky on open ground: by day, with a low sun, at dusk and at night.
const vec3 SKY_NOON = vec3(0.36, 0.385, 0.43);
const vec3 SKY_LOW = vec3(0.30, 0.27, 0.46);
const vec3 SKY_DUSK = vec3(0.10, 0.08, 0.22);
const vec3 SKY_NIGHT = vec3(0.038, 0.045, 0.064);

// How much air lies along a way with this sine of the elevation (0..1), 1 straight up and 38 along the horizon (Young 1994).
float airMass(float s) {
    return ((1.002432 * s + 0.148386) * s + 0.0096467) / (((s + 0.149864) * s + 0.0102963) * s + 0.000303978);
}

// Sunlight after its way through the air, with e the sine of the sun's elevation: white high up, golden low, red at the horizon (the
// blue is scattered out along the longer path), kept bright as it reddens so that sunset
// clouds glow. `honey` (0..1): how much sooner than in thin air alone it turns amber, below about 30 degrees: the pack's golden hour.
// Below the horizon the Earth's shadow.
vec3 sunThroughAir(float e, float honey) {
    float s = clamp(e, 0.0, 1.0);
    vec3 t = exp(-airMass(s) * vec3(0.020, 0.058, 0.150));
    vec3 air = t / mix(1.0, max(t.r, 1e-3), 0.55);
    vec3 amber = mix(vec3(1.05, 0.30, 0.12), vec3(1.15, 0.50, 0.18), smoothstep(0.0, 0.08, s));
    float golden = honey * (1.0 - smoothstep(0.08, 0.50, s));
    return mix(air, amber, golden) * smoothstep(-0.012, 0.012, e);
}

// The light that casts the shadows: the sun, or the moon while the sun is below the horizon. Both are gone when one takes over from
// the other, so shadows do not jump to the other side. In the End the glow of the sky straight above.
vec3 sunColor() {
#ifdef READS_NOW
    return airNow.sun.rgb;
#else
    if (inTheEnd()) return END_LIGHT * frame.options.sun_strength;
    float e = frame.sunDirection.y;
    vec3 light = e > 0.0 ? 0.89 * sunThroughAir(e, 1.0) * smoothstep(0.0, 0.07, e) : vec3(0.11, 0.13, 0.215) * smoothstep(0.0, 0.14, -e);
    return light * frame.options.sun_strength * (1.0 - 0.75 * frame.rain);
#endif
}

// The light of the whole sky on open, level ground: blue at noon, violet while the sun is low and lights the air from the side, then
// dusk and night.
vec3 skyAmbient() {
#ifdef READS_NOW
    return airNow.ambient.rgb;
#else
    if (inTheEnd()) return END_SKY * frame.options.ambient_strength;
    float e = frame.sunDirection.y;
    vec3 day = mix(SKY_LOW, SKY_NOON, smoothstep(0.10, 0.50, e)) * (1.0 - 0.2 * frame.rain);
    vec3 dark = mix(SKY_NIGHT, SKY_DUSK, smoothstep(-0.24, -0.07, e));
    return mix(dark, day, smoothstep(-0.09, 0.10, e)) * frame.options.ambient_strength;
#endif
}

// The glow of the sky around a low sun, brightest along the horizon on its side; in the End that of the bright side of the sky.
vec3 skyGlow() {
#ifdef READS_NOW
    return airNow.glow.rgb;
#else
    if (inTheEnd()) return END_GLOW * frame.options.ambient_strength;
    float e = frame.sunDirection.y;
    float low = smoothstep(-0.14, 0.02, e) * (1.0 - smoothstep(0.12, 0.50, e));
    return sunThroughAir(max(e, 0.06), 1.0) * (0.55 * low * (1.0 - 0.8 * frame.rain) * frame.options.ambient_strength);
#endif
}

// The side of the sky it is on.
vec2 skyGlowWay() {
#ifdef READS_NOW
    return airNow.way.xy;
#else
    vec2 sun = inTheEnd() ? END_HEART.xz : frame.sunDirection.xz;
    return sun * inversesqrt(max(dot(sun, sun), 1e-6));
#endif
}

// How much of that glow a surface with normal n sees: shade that faces the low sun is warm, the other side stays blue.
float skyGlowOn(vec3 n) {
    float facing = 0.5 + 0.5 * dot(n.xz, skyGlowWay());
    return facing * facing * (n.y < -0.5 ? 0.5 : 1.0);
}

// The light of the sky on a surface with normal n, by the game's sky light.
vec3 skyOn(vec3 n, float skyLight) {
    return (skyAmbient() * (0.8 + 0.2 * n.y) + skyGlow() * skyGlowOn(n)) * skyLight * skyLight;
}

// With the sun high up the bright ground lights the sides of blocks from below.
float noonFillNow() {
#ifdef READS_NOW
    return airNow.sun.a;
#else
    return NOON_FILL * smoothstep(0.55, 0.95, frame.sunDirection.y) * (1.0 - frame.rain);
#endif
}

float noonFill(vec3 n, float skyLight) {
    return 1.0 + noonFillNow() * (1.0 - max(n.y, 0.0)) * skyLight;
}

// The eye is used to the brightest thing around: a lamp in the open by day looks weaker than the same lamp at night. How much less of it is
// seen there, 0..1, once a frame (airNow.way.w)...
float lampsLessByDay() {
    if ((frame.dimensionFlags & DIMENSION_SUN) == 0) return 0.0;
    return 0.6 * smoothstep(-0.05, 0.25, frame.sunDirection.y) * (1.0 - 0.4 * frame.rain);
}

// ...and what is left of the lamps in a place with this much light of the sky.
float lampsBeside(float skyLight) {
#ifdef READS_NOW
    return 1.0 - airNow.way.w * skyLight * skyLight;
#else
    return 1.0;
#endif
}

// The game's block light, which spreads around corners and casts no shadows.
vec3 torchLight(float blockLight) {
    return (local_light ? 0.5 : 0.7) * TORCH_COLOUR * pow(blockLight, 2.2) * frame.options.block_light_strength;
}

// The sun or moon mirrored in water: rain clouds hide it, though some of its light still comes through them.
vec3 sunGlint(vec3 r) {
    return sunColor() * (pow(max(dot(r, frame.shadowLightDirection.xyz), 0.0), 400.0) * 6.0 * (1.0 - frame.rain));
}

// Henyey-Greenstein phase function, 1 for isotropic scattering.
float hgPhase(float cosine, float g) {
    float a = 1.0 + g * g - 2.0 * g * cosine;
    return (1.0 - g * g) * inversesqrt(a) / a;
}

// 1 around sunrise, 0 by mid-morning: a low mist that lifts as the sun climbs.
float morningMist() {
    float t = mod(frame.worldTime + 1000.0, 24000.0);  // 0 an hour before sunrise, 1000 at sunrise
    return smoothstep(0.0, 900.0, t) * (1.0 - smoothstep(1800.0, 4500.0, t));
}

// Extinction per block at sea level (x) and how fast it falls off with height, 1 / scale height (y).
vec2 hazeMedium() {
#ifdef READS_NOW
    return airNow.haze.xy;
#else
    float mist = morningMist();
    float wet = max(frame.rain, 0.5 * frame.wetness);
    if (fog == fog_dawn) {
        // only around sunrise, and lying low
        return vec2(0.0024 * frame.options.mist_strength * mist * (1.3 + wet) * (0.85 + 0.3 * frame.climate.y), 1.0 / 36.0);
    }
    // with the volumetric fog the mist is a layer of its own (fogSea), so the air above it stays clear and far mountains keep their
    // colours; rain makes it as thick as ever
    bool layered = fog == fog_volumetric;
    float thickness = layered ? 0.43 + 0.22 * mist + 1.85 * wet : 1.0 + 1.6 * mist + 1.3 * wet;
    float density = 0.0024 * frame.options.mist_strength * thickness * (0.85 + 0.3 * frame.climate.y);
    return vec2(density, 1.0 / mix(80.0, layered ? 60.0 : 36.0, mist));
#endif
}

// How much ground mist there is, 0..about 1 at the default strength: it gathers in the evening and through the night, is thickest
// around sunrise and lifts by mid-morning; rain and swampy biomes bring it at any hour, dry biomes keep it away.
float mistAmount() {
    if (fog == fog_dawn) return 0.4 * morningMist() * (1.0 - 0.85 * biomeWeight(biome_arid)) * frame.options.ground_fog;
    float hour = mod(frame.worldTime / 1000.0 + 6.0, 24.0);  // 0 at midnight
    float u = mod(hour - 20.0, 24.0);                        // hours since 8 pm
    float cycle = (0.75 * smoothstep(0.0, 8.0, u) + 0.25 * smoothstep(8.0, 9.5, u)) * (1.0 - smoothstep(11.0, 13.5, u));
    float weather = 0.55 * frame.rain + 0.25 * frame.thunder;
    float amount = max(cycle, max(weather, 0.6 * biomeWeight(biome_misty)));
    return amount * (1.0 - 0.85 * biomeWeight(biome_arid)) * frame.options.ground_fog;
}

// The sea of fog: while there is mist (mistAmount) the low land fills up to a level a little above sea level, flat on top, as morning
// fog looks from a hill: valleys, lakes, rivers and plains under it, hills and the view from above clear. x: density at the bottom,
// y: the top (world y), z: the blocks over which it thins out below the top.
vec3 fogSea() {
#ifdef READS_NOW
    return airNow.sea.xyz;
#else
    float amount = mistAmount();
    float top = float(frame.worldBounds.z) + mix(6.0, 22.0, clamp(amount, 0.0, 1.0));
    return vec3(0.025 * frame.options.mist_strength * amount, top, 8.0);
#endif
}

float fogSeaDensity(float y, vec3 sea) {
    return sea.x * clamp((sea.y - y) / sea.z, 0.0, 1.0);
}

// Integral over height of clamp(u, 0, 1), u = (top - y) / thickness, from u = 0.
float fogSeaColumn(float u) {
    return u <= 0.0 ? 0.0 : u < 1.0 ? 0.5 * u * u : u - 0.5;
}

// Optical depth of the sea of fog along direction `dir` between distances a and b: its density depends on height only, so the
// average over the segment is the integral over the heights it crosses.
float fogSeaBetween(vec3 dir, float a, float b) {
    vec3 sea = fogSea();
    if (sea.x <= 0.0) return 0.0;
    float y0 = frame.cameraPosition.y + dir.y * a;
    float y1 = frame.cameraPosition.y + dir.y * b;
    if (abs(y1 - y0) < 0.01) return fogSeaDensity(0.5 * (y0 + y1), sea) * (b - a);
    float u0 = (sea.y - y0) / sea.z;
    float u1 = (sea.y - y1) / sea.z;
    return sea.x * sea.z * (fogSeaColumn(u0) - fogSeaColumn(u1)) / (y1 - y0) * (b - a);
}

// Optical depth along direction `dir` (unit) between distances a and b from the camera of air that thins out with height (medium as in
// hazeMedium). Below 24 blocks under sea level it stops getting denser, so deep ravines do not fill up.
float airBetween(vec2 medium, vec3 dir, float a, float b) {
    float sea = float(frame.worldBounds.z);
    float y0 = max(frame.cameraPosition.y + dir.y * a, sea - 24.0);
    float y1 = max(frame.cameraPosition.y + dir.y * b, sea - 24.0);
    float k = medium.y * (y1 - y0);
    float shape = abs(k) < 1e-3 ? 1.0 - 0.5 * k : (1.0 - exp(-k)) / k;
    return medium.x * (b - a) * exp(-medium.y * (y0 - sea)) * shape;
}

// The same for the haze, with the sea of fog in it.
float hazeDepthBetween(vec3 dir, float a, float b) {
    if (b <= a) return 0.0;
    return airBetween(hazeMedium(), dir, a, b) + (fog == fog_volumetric || fog == fog_dawn ? fogSeaBetween(dir, a, b) : 0.0);
}

bool hazeActive() {
#ifdef READS_NOW
    return fog != fog_off && airNow.way.z > 0.0;
#else
    return fog != fog_off && (fog != fog_dawn || morningMist() > 0.0) && (frame.dimensionFlags & DIMENSION_SUN) != 0 && frame.cameraFluid == FLUID_NONE && frame.options.mist_strength > 0.0;
#endif
}

// ---- The air over far land ----
// Land beyond the chunks (Distant Horizons) is seen for thousands of blocks, and the haze above is made for a few hundred. So there is more
// air, from FAR_AIR_FROM blocks on, in two layers (farAirInFront, sky_light.glsl): thin air everywhere, in which one hill after the other
// goes pale until the last is gone before the land ends, and mist that lies low, in valleys and on water.

const float FAR_AIR_FROM = 150.0;
const float FAR_AIR_SOFT = 150.0;  // blocks it takes to begin
const float FAR_AIR_ENDS = 2.4;    // optical depth at sea level over the whole of the land

// Extinction per block at sea level and 1 / scale height as in hazeMedium, xy of the thin air, zw of the mist.
vec4 farMedium() {
    if (frame.farDistance <= 0.0 || (frame.dimensionFlags & DIMENSION_SUN) == 0 || frame.cameraFluid != FLUID_NONE) return vec4(0.0);
    float wet = max(frame.rain, 0.5 * frame.wetness);
    float e = frame.sunDirection.y;
    // the mist comes in the evening, stays for the night and lifts in the morning
    float low = 1.0 - smoothstep(0.10, 0.55, e);
    float mist = fog == fog_dawn ? mix(0.0055, 0.0140, low) * (1.0 + wet) * frame.options.mist_strength : 0.0;
    // from the shore one looks through it lengthwise
    mist *= mix(0.6, 1.0, smoothstep(8.0, 70.0, frame.cameraPosition.y - float(frame.worldBounds.z)));
    return vec4(FAR_AIR_ENDS / frame.farDistance * (1.0 + wet) * frame.options.far_haze, 1.0 / 250.0, mist * frame.options.far_haze, 1.0 / 22.0);
}

// Optical depth of both up to a distance.
vec2 farAirDepth(vec4 medium, vec3 dir, float dist) {
    float way = dist - FAR_AIR_FROM;
    if (way <= 0.0) return vec2(0.0);
    return way / (way + FAR_AIR_SOFT) * vec2(airBetween(medium.xy, dir, FAR_AIR_FROM, dist), airBetween(medium.zw, dir, FAR_AIR_FROM, dist));
}

// ---- Volumetric fog ----
// With `fog` set to volumetric, the air nearer than FOG_FAR blocks along the view axis lives in a grid of cells that follows the view
// (froxels, after Wronski 2014 and Hillaire 2015): FOG_GRID.x x FOG_GRID.y columns over the screen, FOG_GRID.z slices in depth, closer
// together near the camera (depth grows with the square of the slice). fog_light fills each cell with the density of the air there and
// the light it scatters towards the camera: the sun through the shadow map, the stained glass and the clouds' shadow, the sky where it
// is open, the torches and lanterns of the voxel light. fog_integrate adds the cells up along every column, and a surface takes the fog
// in front of it with one lookup (fogInFront, shading.glsl). Beyond the grid the closed-form haze below continues to the surface.

const ivec3 FOG_GRID = ivec3(160, 90, 64);
const float FOG_FAR = 160.0;

bool fogActive() {
    return fog == fog_volumetric && hazeActive();
}

// View depth (blocks along the view axis) of slice coordinate s, 0..FOG_GRID.z.
float fogSliceDepth(float s) {
    float x = s / float(FOG_GRID.z);
    return FOG_FAR * x * x;
}

// View-space direction through texture coordinate uv, one unit of view depth long (z = -1). Through the far plane (depth 0): the
// projection holds the view bobbing, which moves the camera by up to a tenth of a block, twice as far as the near plane is away.
vec3 fogViewRay(vec2 uv) {
    vec3 far = (frame.projectionMatrixInverse * vec4(uv * 2.0 - 1.0, 0.0, 1.0)).xyz;
    return far / -far.z;
}

float fogViewDepth(vec3 relative) {
    return -(mat3(frame.viewMatrix) * relative).z;
}

// Sun shafts (scattering.frag): how far they are looked for, and how soon they fade with distance.
const float SHAFTS_REACH = 84.0, SHAFTS_FADE = 0.018;

// How far along direction `dir` (unit) the closed-form haze starts: where the fog grid ends, or at the camera without the grid.
float hazeStart(vec3 dir) {
    if (!fogActive()) return 0.0;
    vec3 forward = -frame.viewMatrixInverse[2].xyz;
    return FOG_FAR / max(dot(dir, forward), 0.05);
}

// Phase of the fog: strongly forward, as droplets and dust scatter (a bright glow close around the sun, shafts seen towards it), a
// broader forward lobe and a little light scattered back.
float fogPhase(float cosine) {
    return 0.35 * hgPhase(cosine, 0.7) + 0.45 * hgPhase(cosine, 0.3) + 0.2 * hgPhase(cosine, -0.25);
}

// How much of a point's own colour reaches the camera through the haze. `open` (0..1) thins it where the sky is hidden: caves and
// rooms (pass the sky light) have no haze. With the fog grid only the part of the way beyond the grid counts here.
float hazeTransmittance(vec3 relative, float open) {
    if (!hazeActive()) return 1.0;
    float dist = length(relative);
    vec3 dir = relative / max(dist, 1e-4);
    // the mouth of a cave on far land is a dark spot, with the haze of the whole way before it; only a camera in a cave looks through clear air
    if (frame.farDistance > 0.0) open = max(open, smoothstep(60.0, 160.0, dist) * smoothstep(0.0, 0.2, frame.cameraLight.w));
    return exp(-hazeDepthBetween(dir, hazeStart(dir), dist) * open);
}

#endif
