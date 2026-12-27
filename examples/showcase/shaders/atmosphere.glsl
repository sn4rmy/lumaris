#ifndef AMBER_ATMOSPHERE_GLSL
#define AMBER_ATMOSPHERE_GLSL

// Aerial haze, one model for everything at a distance: lit terrain (lighting pass), water and glass (translucent pass) and the
// clouds. The air is densest at sea level and thins out exponentially above it, so valleys and lowlands far away haze over while
// the view from a mountain or from the air keeps its contrast. Along a straight ray the optical depth of such air has a closed form,
// so it costs a few instructions per pixel. The light the haze adds is the game's horizon colour (what the sky shows there, so far
// terrain melts into the sky behind it) plus a warm lobe around the sun or the moon.

#include "shaders/common.glsl"

// The light of the sky on open ground: by day, with a low sun, at dusk and at night.
const vec3 SKY_NOON = vec3(0.28, 0.41, 0.56);
const vec3 SKY_LOW = vec3(0.27, 0.23, 0.54);
const vec3 SKY_DUSK = vec3(0.10, 0.08, 0.22);
const vec3 SKY_NIGHT = vec3(0.03, 0.035, 0.05);

// Sunlight after its way through the air, with e the sine of the sun's elevation: white high up, golden low, red at the horizon (the
// blue is scattered out along the longer path; air mass after Young 1994), kept bright as it reddens so that sunset
// clouds glow. `honey` (0..1): how much sooner than in thin air alone it turns amber, below about 30 degrees: the pack's golden hour.
// Below the horizon the Earth's shadow.
vec3 sunThroughAir(float e, float honey) {
    float s = clamp(e, 0.0, 1.0);
    float airmass = ((1.002432 * s + 0.148386) * s + 0.0096467) / (((s + 0.149864) * s + 0.0102963) * s + 0.000303978);
    vec3 t = exp(-airmass * vec3(0.020, 0.058, 0.150));
    vec3 air = t / mix(1.0, max(t.r, 1e-3), 0.55);
    vec3 amber = mix(vec3(1.05, 0.30, 0.12), vec3(1.15, 0.50, 0.18), smoothstep(0.0, 0.08, s));
    float golden = honey * (1.0 - smoothstep(0.08, 0.50, s));
    return mix(air, amber, golden) * smoothstep(-0.012, 0.012, e);
}

// The light that casts the shadows: the sun, or the moon while the sun is below the horizon. Both are gone when one takes over from
// the other, so shadows do not jump to the other side.
vec3 sunColor() {
    float e = frame.sunDirection.y;
    vec3 light = e > 0.0 ? 0.89 * sunThroughAir(e, 1.0) * smoothstep(0.0, 0.07, e) : vec3(0.10, 0.12, 0.20) * smoothstep(0.0, 0.14, -e);
    return light * frame.options.sun_strength * (1.0 - 0.75 * frame.rain);
}

// The light of the whole sky on open, level ground: blue at noon, violet while the sun is low and lights the air from the side, then
// dusk and night.
vec3 skyAmbient() {
    float e = frame.sunDirection.y;
    vec3 day = mix(SKY_LOW, SKY_NOON, smoothstep(0.10, 0.50, e)) * (1.0 - 0.2 * frame.rain);
    vec3 dark = mix(SKY_NIGHT, SKY_DUSK, smoothstep(-0.24, -0.07, e));
    return mix(dark, day, smoothstep(-0.09, 0.10, e)) * frame.options.ambient_strength;
}

// The glow of the sky around a low sun, brightest along the horizon on its side.
vec3 skyGlow() {
    float e = frame.sunDirection.y;
    float low = smoothstep(-0.14, 0.02, e) * (1.0 - smoothstep(0.12, 0.50, e));
    return sunThroughAir(max(e, 0.06), 1.0) * (0.55 * low * (1.0 - 0.8 * frame.rain) * frame.options.ambient_strength);
}

// How much of that glow a surface with normal n sees: shade that faces the low sun is warm, the other side stays blue.
float skyGlowOn(vec3 n) {
    vec2 sun = frame.sunDirection.xz * inversesqrt(max(dot(frame.sunDirection.xz, frame.sunDirection.xz), 1e-6));
    float facing = 0.5 + 0.5 * dot(n.xz, sun);
    return facing * facing * (n.y < -0.5 ? 0.5 : 1.0);
}

// The light of the sky on a surface with normal n, by the game's sky light.
vec3 skyOn(vec3 n, float skyLight) {
    return (skyAmbient() * (0.8 + 0.2 * n.y) + skyGlow() * skyGlowOn(n)) * skyLight * skyLight;
}

// The game's block light, which spreads around corners and casts no shadows.
vec3 torchLight(float blockLight) {
    return TORCH_COLOUR * pow(blockLight, 2.2) * frame.options.block_light_strength;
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
    float mist = morningMist();
    float wet = max(frame.rain, 0.5 * frame.wetness);
    // with the volumetric fog the mist is a layer of its own (fogSea), so the air above it stays clear and far mountains keep their
    // colours; rain makes it as thick as ever
    bool layered = fog == fog_volumetric;
    float thickness = layered ? 0.43 + 0.22 * mist + 1.85 * wet : 1.0 + 1.6 * mist + 1.3 * wet;
    float density = 0.0024 * frame.options.mist_strength * thickness * (0.85 + 0.3 * frame.climate.y);
    return vec2(density, 1.0 / mix(80.0, layered ? 60.0 : 36.0, mist));
}

// How much ground mist there is, 0..about 1 at the default strength: it gathers in the evening and through the night, is thickest
// around sunrise and lifts by mid-morning; rain and swampy biomes bring it at any hour, dry biomes keep it away.
float mistAmount() {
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
    float amount = mistAmount();
    float top = float(frame.worldBounds.z) + mix(6.0, 22.0, clamp(amount, 0.0, 1.0));
    return vec3(0.025 * frame.options.mist_strength * amount, top, 8.0);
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

// Optical depth of the air along direction `dir` (unit) between distances a and b from the camera. Below 24 blocks under sea level
// the air stops getting denser, so deep ravines do not fill up.
float hazeDepthBetween(vec3 dir, float a, float b) {
    if (b <= a) return 0.0;
    vec2 medium = hazeMedium();
    float sea = float(frame.worldBounds.z);
    float y0 = max(frame.cameraPosition.y + dir.y * a, sea - 24.0);
    float y1 = max(frame.cameraPosition.y + dir.y * b, sea - 24.0);
    float k = medium.y * (y1 - y0);
    float shape = abs(k) < 1e-3 ? 1.0 - 0.5 * k : (1.0 - exp(-k)) / k;
    return medium.x * (b - a) * exp(-medium.y * (y0 - sea)) * shape + (fog == fog_volumetric ? fogSeaBetween(dir, a, b) : 0.0);
}

bool hazeActive() {
    return fog != fog_off && (frame.dimensionFlags & DIMENSION_SUN) != 0 && frame.cameraFluid == FLUID_NONE && frame.options.mist_strength > 0.0;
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

// Light that the air scatters towards the camera along `dir`, per unit of density: the sun or moon (times `sun`, how much of it
// reaches the point) and the sky (times `sky`, how much of it the point sees).
vec3 fogLight(vec3 dir, vec3 sun, float sky) {
    float phase = fogPhase(dot(dir, frame.shadowLightDirection.xyz)) * mix(0.5, 1.0, frame.dayFactor);
    return sunColor() * sun * (0.09 * phase) + 0.75 * displayToScene(frame.fogColor.rgb) * sky;
}


// The light the haze scatters towards the camera along direction `dir`. With the fog grid the same light as in the grid, with the
// sun unshadowed (far away the shadow map does not reach), so the haze beyond the grid continues the fog's colour.
vec3 hazeLight(vec3 dir) {
    if (fogActive()) return fogLight(dir, vec3(1.0), 1.0);
    vec3 horizon = displayToScene(frame.fogColor.rgb);
    // the moon's halo is much fainter than the sun's
    float glow = 0.045 * hgPhase(dot(dir, frame.shadowLightDirection.xyz), 0.62) * mix(0.3, 1.0, frame.dayFactor);
    return horizon + sunColor() * glow * (1.0 + morningMist());
}

// How much of a point's own colour reaches the camera through the haze. `open` (0..1) thins it where the sky is hidden: caves and
// rooms (pass the sky light) have no haze. With the fog grid only the part of the way beyond the grid counts here.
float hazeTransmittance(vec3 relative, float open) {
    if (!hazeActive()) return 1.0;
    float dist = length(relative);
    vec3 dir = relative / max(dist, 1e-4);
    return exp(-hazeDepthBetween(dir, hazeStart(dir), dist) * open);
}

// A colour seen at `relative`, through the haze. For premultiplied colour use hazeTransmittance and add hazeLight * (1 - t) * alpha.
vec3 applyHaze(vec3 color, vec3 relative, float open) {
    float t = hazeTransmittance(relative, open);
    return t < 1.0 ? color * t + hazeLight(normalize(relative)) * (1.0 - t) : color;
}

#endif
