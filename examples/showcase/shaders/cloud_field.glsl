#ifndef AMBER_CLOUD_FIELD_GLSL
#define AMBER_CLOUD_FIELD_GLSL

// The cloud layer: where it is, how the wind moves it, what lights it and how dense it is at a point. Shared by the cloud passes
// (weather map, light volume, shadow map, the march) and, for the layer's geometry and the wind, by the passes that reproject clouds
// (resolve, taa).
//
// The density follows the model Guerrilla published for the clouds of Horizon (2015, Nubis 2017 and 2022), written here from the
// talks: a weather map says per column how much of the layer is cloud (coverage) and what kind of cloud it is (type). The type gives a
// vertical profile: thin flat stratus, stratocumulus, cumulus that taper into a dome, and in thunderstorms cumulonimbus that reach the
// top of the layer and spread out there into an anvil. Coverage times the profile is the threshold that the noise of the cloud body
// must pass, so sparse coverage leaves small puffs and full coverage a deck. Small billows erode the edges, wispy at the base and
// round at the top, and the result is sharpened so the clouds keep a firm outline.

#include "shaders/view.glsl"

const float floorY = 236.0;
const float ceilingY = 600.0;
const float CLOUD_REPEAT = 4096.0;           // the layer repeats every so many blocks
const float CLOUD_REACH = 2800.0;            // the march ends this far from the camera
const vec2 CLOUD_WIND = vec2(8192.0, 4096.0) / 3600.0;  // blocks per second
const float CLOUD_SHADOW_NEAR = 1024.0;      // blocks across the square around the camera in cloud_shadow
const float CLOUD_SHADOW_SIZE = 192.0;       // and its texels
const float CIRRUS_Y = 920.0;                // a thin high layer, far above the clouds (cloud_march.glsl)

// The noise repeats every so many blocks: the body of the clouds, the billows and the smallest detail. Each fits CLOUD_REPEAT a whole number
// of times, like the weather map, so the wrap of cloud space (every 4096 blocks) and of the time (every hour, the wind goes a whole number of
// repeats in it) does not show.
const float BODY_SIZE = CLOUD_REPEAT / 9.0;
const float BILLOW_SIZE = CLOUD_REPEAT / 17.0;
const float DETAIL_SIZE = CLOUD_REPEAT / 77.0;

// The clouds change on their way: the two noises that eat into their edges rise through them, the small one faster and across the
// wind, so lobes swell, curl and dissolve in place while the wind carries the cloud as a whole. The large shape stands still in cloud
// space, which keeps the light volume and the shadow map valid. In repeats of each noise per hour (x, up, z): whole numbers, because
// frame.time starts over every hour.
const vec3 BILLOW_DRIFT = vec3(6.0, 15.0, 3.0) / 3600.0;     // 0.7 blocks per second
const vec3 DETAIL_DRIFT = vec3(-12.0, 80.0, 24.0) / 3600.0;  // 0.9 blocks per second

// The camera in cloud space: x and z wrap every 4096 blocks (also at 0, near the spawn) and move against the wind.
vec3 cloudCamera() {
    vec2 xz = vec2(frame.cameraBlock.xz & 4095) + frame.cameraFract.xz - CLOUD_WIND * frame.time;
    return vec3(xz.x, frame.cameraPosition.y, xz.y);
}

float cloudRain() {
    return cloud_weather == cloud_weather_auto ? frame.rain : float(cloud_weather != cloud_weather_fair);
}

float cloudStorm() {
    return cloud_weather == cloud_weather_auto ? frame.thunder : float(cloud_weather == cloud_weather_storm);
}

// The light the clouds take: the sun while it is above the horizon and for a while after it has set, since the high clouds see it
// longer than the ground does (cloudSunReach in cloud_march.glsl), then the moon.
bool cloudSunLit() {
    return frame.sunDirection.y > -0.24;
}

vec3 cloudLightDir() {
    return cloudSunLit() ? frame.sunDirection.xyz : frame.moonDirection.xyz;
}

// Which pixel of each cloud_cycle x cloud_cycle block of cloud_light is marched this frame: every pixel once per cycle, in an
// order that spreads consecutive frames over the block (Bayer), as in Guerrilla's clouds for Horizon Zero Dawn (2015).
ivec2 cloudCycleOffset(int frameIndex) {
    if (cloud_cycle == 2) {
        const ivec2 order[4] = ivec2[](ivec2(0, 0), ivec2(1, 1), ivec2(1, 0), ivec2(0, 1));
        return order[frameIndex & 3];
    }
    if (cloud_cycle == 4) {
        const ivec2 order[16] = ivec2[](ivec2(0, 0), ivec2(2, 2), ivec2(2, 0), ivec2(0, 2), ivec2(1, 1), ivec2(3, 3), ivec2(3, 1), ivec2(1, 3),
                                        ivec2(1, 0), ivec2(3, 2), ivec2(3, 0), ivec2(1, 2), ivec2(0, 1), ivec2(2, 3), ivec2(2, 1), ivec2(0, 3));
        return order[frameIndex & 15];
    }
    return ivec2(0);
}

// The pixel of cloud_light that texel `trace` of cloud_trace marches this frame.
ivec2 cloudTracePixel(ivec2 trace) {
    return trace * cloud_cycle + cloudCycleOffset(frame.frameIndex);
}

// The size of cloud_light (half the screen).
ivec2 cloudLightSize() {
    return max(ivec2(frame.screenSize.xy * 0.5), ivec2(1));
}

// Can a view ray through this part of the screen (from point lo to point hi) reach any cloud: the layer, or the high cirrus above it? Below
// the layer only rays going up do, above the cirrus only rays going down.
bool cloudsReachable(vec2 lo, vec2 hi) {
    // the way changes evenly over the screen, so it goes up most and least at the corners
    vec4 up = vec4(wayThrough(lo).y, wayThrough(vec2(hi.x, lo.y)).y, wayThrough(vec2(lo.x, hi.y)).y, wayThrough(hi).y);
    float maxUp = max(max(up.x, up.y), max(up.z, up.w));
    float minUp = min(min(up.x, up.y), min(up.z, up.w));
    float eye = frame.cameraPosition.y;
    if (eye < floorY) return maxUp > 0.0;
    if (eye > ceilingY && eye >= CIRRUS_Y) return minUp < 0.0;
    return true;
}

// Where a point relative to last frame's camera was in last frame's clouds (xy: 0..1, z > 0: in front of the camera). Cloud and fog rays
// start at the camera itself, without the small step to the side that view bobbing puts into the projection. That step has to stay
// out here too (w = 0): a tenth of a block is little, but the history would move by it again every frame.
vec3 previousCloudUv(vec3 relative) {
    vec4 clip = frame.prevProjectionMatrix * vec4(mat3(frame.prevViewMatrix) * relative, 0.0);
    return vec3(clip.xy / clip.w * 0.5 + 0.5, clip.w);
}

// The nearest cloud among four texels' distances, 0 when none of them holds a cloud (distance 0, or -1: not traced). Distances must
// not be blended with the 0 of the clear sky next to a cloud: that would put the cloud's edge far too close.
float nearestCloud(vec4 distances) {
    vec4 d = mix(distances, vec4(1e9), lessThanEqual(distances, vec4(0.0)));
    float nearest = min(min(d.x, d.y), min(d.z, d.w));
    return nearest < 1e8 ? nearest : 0.0;
}

#ifndef CLOUD_LAYER_ONLY
uniform sampler3D field;
uniform sampler2D weatherMap;

float remapClamp(float v, float lo, float hi) {
    return clamp((v - lo) / max(hi - lo, 1e-4), 0.0, 1.0);
}

// The light volume (cloud_optics, made by cloud_optics.comp, read by the march): per cell of the layer, how much cloud lies towards
// the light from OPTICS_NEAR blocks away to where the ray leaves the layer (x) and above the cell up to the top (y), as density times
// blocks. The layer is static in cloud space and repeats every 4096 blocks, so the volume covers one repeat and is made again only
// when the light or the weather changes. The march covers the first OPTICS_NEAR blocks itself.
const float OPTICS_NEAR = 32.0;

// Density at a cloud-space point, 0 outside clouds. `detail` erodes the edges with small billows; `reach` (distance from the camera)
// fades the smallest of them before they become smaller than a pixel. `depth`: how deep inside the cloud's large shape the point is,
// 0 at its outside .. 1 in the core of a dense column (coverage times the vertical profile), before the noise cuts into it.
float cloudAt(vec3 p, bool detail, float reach, out float depth) {
    depth = 0.0;
    float h = (p.y - floorY) / (ceilingY - floorY);
    if (h <= 0.0 || h >= 1.0) return 0.0;
    p.xz += vec2(52.0, 20.0) * h * h;  // the tops lean with the wind
    vec4 w = textureLod(weatherMap, p.xz / CLOUD_REPEAT, 0.0);
    float cover = w.r;
    float type = w.g;
    float storm = w.b;
    if (cover < 0.015) return 0.0;
    vec4 n = textureLod(field, p / BODY_SIZE, 0.0);
    // the column's vertical profile: a base filled within a few blocks, uneven (rags of cloud hang lower here and there, more under
    // rain decks); stratus full up to a flat top, cumulus tapering into a dome from lower down; storm cells reach the top and spread
    // out over their whole cell there (the anvil)
    float top = min(mix(0.24, 0.95, type) + 0.24 * storm, 1.0);
    float hn = h / top;
    float anvilBand = storm * smoothstep(0.68, 0.84, h);
    if (hn >= 1.0 && anvilBand <= 0.0) return 0.0;  // above the tops, before the noise is read
    float lift = (0.35 + 0.14 * w.a) * (n.a - 0.35);
    float anvil = anvilBand * (1.0 - smoothstep(0.93, 1.0, h));
    float profile = smoothstep(0.0, mix(0.26, 0.08, type), hn - lift) * (1.0 - smoothstep(mix(0.70, 0.22, type), 1.0, hn));
    profile = max(profile, 0.85 * anvil);
    float dimensional = profile * cover;
    if (dimensional < 0.015) return 0.0;
    depth = min(dimensional, 1.0);
    // the body; cumulus get round lumps of 10-40 blocks on it, more of them higher up
    float body = n.r + type * smoothstep(0.05, 0.45, hn) * 0.30 * (n.g - 0.5);
    float cloud = remapClamp(body, 1.0 - dimensional, 1.0);
    if (cloud <= 0.0) return 0.0;
    if (detail) {
        // erode the edges: inverted billows (wisps) at the base and in the anvil, round billows higher up in cumulus. The lobes of
        // 5-20 blocks still show from far away; the warp twists them into swirls
        vec4 m = textureLod(field, p / BILLOW_SIZE - BILLOW_DRIFT * frame.time + 0.10 * (n.gba - 0.5), 0.0);
        float round = clamp(type * 1.3 - 0.15, 0.0, 1.0) * smoothstep(0.05, 0.4, hn) * (1.0 - anvil);
        // wisps and lobes from different channels: a pattern blended with its own inverse would flatten out to grey in between
        float erosion = mix(1.0 - m.b, 0.7 * m.g + 0.3 * m.b, round);
        // the soft channel moves with the billows: where it is high the edge is eaten less, so whole lobes of 20-40 blocks grow and melt away
        float strength = 0.62 * (1.0 - 0.3 * smoothstep(900.0, 2400.0, reach)) * (2.0 - 2.0 * m.a);
        if (cloud_quality != cloud_quality_low) {
            // small billows on the rim near the camera, down to a block on high
            float nearDetail = 1.0 - smoothstep(cloud_quality == cloud_quality_high ? 500.0 : 320.0, 950.0, reach);
            if (nearDetail > 0.0) {
                vec4 d = textureLod(field, (p / DETAIL_SIZE - DETAIL_DRIFT * frame.time).zxy + 0.25 * (m.gba - 0.5), 0.0);
                float lobes = cloud_quality == cloud_quality_high ? 0.6 * d.g + 0.4 * d.b : d.g;
                erosion = mix(erosion, mix(1.0 - d.b, lobes, round), 0.5 * nearDetail);
            }
        }
        cloud = remapClamp(cloud, erosion * strength, 1.0);
        if (cloud <= 0.0) return 0.0;
    }
    // sharpen: these clouds are ten times smaller than real ones, so they are made denser to keep a firm outline instead of a
    // soft fade; storms and rain clouds are denser still
    return pow(min(cloud * 3.5, 1.0), 0.75) * (0.72 + 0.28 * cover) * (1.0 + 0.5 * storm + 0.35 * w.a);
}

float densityAt(vec3 p, bool detail, float reach) {
    float depth;
    return cloudAt(p, detail, reach, depth);
}

#endif

#endif
