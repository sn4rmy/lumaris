#ifndef AMBER_SHADING_GLSL
#define AMBER_SHADING_GLSL

// Lighting shared by the lighting pass (the gbuffer) and the translucent pass (water, glass, translucent models).
// The including shader declares `skyColor` (the sky pass's output).

#include "shaders/shadow_map.glsl"
#include "shaders/random.glsl"
#include "shaders/view.glsl"
#include "shaders/sky_light.glsl"
#include "shaders/cloud_shade.glsl"
#include "shaders/skyline.glsl"
#ifndef CLOUD_LAYER_ONLY
#define CLOUD_LAYER_ONLY
#endif
#include "shaders/cloud_field.glsl"  // nearestCloud

const vec2 FADES_BELOW = vec2(-0.06, 0.03);  // up to which height over the horizon (sine) land fades: all of it, nothing
const float FADES_HAZE = 0.6, FADES_LAST = 10.0;  // how far it goes into the haze, and in how many blocks it is gone at the end of the world
const float FADES_HIGH = 24.0;  // blocks above the sea from which land counts as a mountain

uniform sampler2D cloudLayer;  // cloud_light: premultiplied clouds at half resolution
uniform sampler2D cloudRange;  // cloud_range: x first, y mean distance of the clouds
uniform sampler3D fogVolume;   // fog_volume: per slice of the fog grid, the light gathered from the camera (rgb) and what shows through (a)

layout(std430) readonly buffer bolt { vec4 boltAt; float boltFlash; };  // where lightning struck, and how bright it is (lightning.comp)
const vec3 FLASH_COLOUR = vec3(0.9, 1.0, 1.3);

// How bright a flash of lightning is now, 0..1.
float flashNow() {
    return forked_lightning ? boltFlash : frame.lightningFlash;
}

// What the air on the way to a point has of the flash: more where the way goes past the channel.
vec3 flashInAir(vec3 relative) {
    float flash = 0.35 * flashNow();
    if (forked_lightning && flash > 0.0) {
        vec2 way = relative.xz;
        vec2 past = boltAt.xz - way * clamp(dot(boltAt.xz, way) / max(dot(way, way), 1e-3), 0.0, 1.0);
        flash *= 0.15 + 1.6 / (1.0 + dot(past, past) / 1600.0);
    }
    return flash * FLASH_COLOUR;
}

// The light of a flash on a surface (forked_lightning): from the channel, which stands there like a lamp as tall as the sky, and from the
// clouds above it. It has no shadows: a place that sees the sky is taken to see the channel too.
vec3 flashOn(vec3 relative, vec3 n, float skyLight) {
    if (!forked_lightning || boltFlash <= 0.0 || skyLight <= 0.0) return vec3(0.0);
    vec2 away = boltAt.xz - relative.xz;
    float far = length(away);
    // the middle of what a surface sees of the channel is somewhere up in the air
    float channel = max(dot(n, normalize(vec3(away.x, 0.6 * far + 6.0, away.y))), 0.0) / (1.0 + far * far / 2500.0);
    float clouds = (0.6 + 0.4 * n.y) * exp(-far / 180.0);
    return FLASH_COLOUR * (boltFlash * skyLight * skyLight * (2.2 * channel + 0.35 * clouds));
}

// The fog grid between the camera and a point at `relative` (the whole grid with `sky`), at screen point st: rgb the light it adds,
// a how much of the point still shows. A lightning flash lights all of the fog at once, so it is added here, not in the grid, where
// last frames' values would smear it.
vec4 fogInFront(vec3 relative, vec2 st, bool sky) {
    if (!fogActive()) return vec4(0.0, 0.0, 0.0, 1.0);
    float edge = 0.5 / float(FOG_GRID.z);
    // slice s of fog_volume holds the fog up to the far end of the slice
    float w = sky ? 1.0 : sqrt(max(fogViewDepth(relative), 0.0) / FOG_FAR);
    vec4 f = textureLod(fogVolume, vec3(st - frame.jitter.xy * frame.screenSize.zw, clamp(w - edge, edge, 1.0 - edge)), 0.0);
    f.rgb += flashInAir(sky ? viewRay(st) * FOG_FAR : relative) * (1.0 - f.a);
    return f;
}

// The light of a lightning flash on the clouds at a screen point: the cloud above the strike glows from inside, brightest around the
// channel and fading over a hundred blocks or so (after the internal glow of Guerrilla's superstorms, Nubis 2022); the rest of the sky
// flickers dimly. Without a known strike nearby (beyond the entities the pack sees), all clouds light up as before.
vec3 lightningOnClouds(vec2 st) {
    float flash = flashNow();
    vec4 strike = boltAt;
    if (flash <= 0.0) return vec3(0.0);
    float glow = 1.0;
    if (strike.w > 0.0) {
        vec3 ray = viewRay(st);
        float dist = textureLod(cloudRange, st, 0.0).g;
        vec3 at = ray * (dist > 0.0 ? dist : 800.0);
        float off = length(at.xz - strike.xz);
        glow = mix(1.0, 0.015 + 0.6 * exp(-off / 50.0) + 0.08 * exp(-off / 180.0), strike.w);
    }
    return flash * glow * FLASH_COLOUR;
}

// The clouds at a point of the screen, smoothed over the half-resolution texels around it, with the lightning that lights them.
vec4 cloudsAt(vec2 st) {
    vec2 d = (cloud_quality == cloud_quality_low ? 0.55 : 0.32) / vec2(textureSize(cloudLayer, 0));
    vec4 c = 0.25 * (textureLod(cloudLayer, st + d, 0.0) + textureLod(cloudLayer, st - d, 0.0)
                   + textureLod(cloudLayer, st + vec2(d.x, -d.y), 0.0) + textureLod(cloudLayer, st + vec2(-d.x, d.y), 0.0));
    c.rgb += c.a * lightningOnClouds(st);
    return c;
}

vec3 behindClouds(vec3 color, vec4 clouds) {
    return color * (1.0 - clouds.a) + clouds.rgb;
}

// The sky behind the clouds, with `sun` the sun's part of it. The sun's direct light goes through a cloud as through a far thicker one
// than the light of the sky does: it is many times brighter than the sky, and a cloud that looks solid has to hide it. Thin wisps
// still let a dimmed disc through.
vec3 skyBehindClouds(vec3 sky, vec3 sun, vec4 clouds) {
    float t = 1.0 - clouds.a;
    float t2 = t * t;
    float t4 = t2 * t2;
    return max(behindClouds(sky, clouds) - sun * (t - t4 * t4), vec3(0.0));
}

// Does the game draw the chunk this many chunks away from the camera's? A circle, one chunk wider than the render distance.
bool chunkDrawn(vec2 chunk) {
    vec2 d = max(abs(chunk) - 1.0, 0.0);
    return dot(d, d) * 256.0 < frame.fogRange.y * frame.fogRange.y;
}

// How near a point is to the last chunk there is: 1 right at its end, 0 from FADES_LAST blocks before it.
float worldEnds(vec3 relative) {
    vec2 p = relative.xz + vec2(frame.cameraBlock.xz & 15) + frame.cameraFract.xz;
    vec2 chunk = floor(p / 16.0), out_ = sign(relative.xz);
    vec2 left = mix(p - chunk * 16.0, chunk * 16.0 + 16.0 - p, step(0.0, out_));  // to the borders of the chunk, away from the camera
    float end = FADES_LAST;
    if (!chunkDrawn(chunk + vec2(out_.x, 0.0))) end = min(end, left.x);
    if (!chunkDrawn(chunk + vec2(0.0, out_.y))) end = min(end, left.y);
    if (!chunkDrawn(chunk + out_)) end = min(end, length(left));
    return chunkDrawn(chunk) ? 1.0 - smoothstep(0.0, FADES_LAST, end) : 1.0;
}

// How far a surface has faded into the sky at the end of the render distance, 0..1. Low land fades by distance alone, so new chunks never show
// up at a jump. What stands above the horizon stays up to the last chunk, or a mountain is a ghost of itself with the clouds showing through.
// The rest of a mountain only goes into a haze before its last blocks, or its top floats when seen from high up.
float farFade(vec3 relative) {
    float reach = max(length(relative.xz), abs(relative.y));
    float fade = clamp((reach - frame.fogRange.x) / max(frame.fogRange.y - frame.fogRange.x, 1e-3), 0.0, 1.0);
    if (fade <= 0.0 || withoutSun()) return fade;
    float low = 1.0 - smoothstep(FADES_BELOW.x, FADES_BELOW.y, relative.y / length(relative));
    float high = smoothstep(0.0, FADES_HIGH, relative.y + frame.cameraPosition.y - float(frame.worldBounds.z));
    return low > 0.0 ? low * mix(fade, mix(FADES_HAZE * fade, 1.0, worldEnds(relative)), high) : 0.0;
}

// How much of the clouds at this pixel are in front of a surface at `relative`: those nearer than it, and beyond the render
// distance (where the surface fades into the sky) all of them.
float cloudCover(vec3 relative, vec2 st) {
    float first = nearestCloud(textureGather(cloudRange, st, 0));
    float mean = nearestCloud(textureGather(cloudRange, st, 1));
    float cover = mean > 0.0 ? smoothstep(first, max(mean, first + 2.0), length(relative)) : 0.0;
    float far = farFade(relative);
    return max(cover, far * far * (3.0 - 2.0 * far));
}

// The sky pass's output over the air, for what the game leaves empty: where it draws no sky, as in blindness and in the Nether.
vec3 packSky(vec4 sky, vec3 dir) {
    if (sky.a >= 1.0) return sky.rgb;
    return sky.rgb + (withoutSun() ? skyLightAt(dir, max(dir.y, 0.0), 1.0) : displayToScene(frame.fogColor.rgb)) * (1.0 - sky.a);
}

// pointAt() for a point of the screen as it was drawn, with the jitter.
vec3 viewRelativePosition(vec2 screenUv, float depth) {
    return pointAt(screenUv - frame.jitter.xy * frame.screenSize.zw, depth);
}

// The hand is drawn with its own projection and no jitter; its positions are relative to the camera in world axes like the rest.
vec3 handRelativePosition(vec2 screenUv, float depth) {
    vec4 view = frame.handProjectionMatrixInverse * vec4(screenUv * 2.0 - 1.0, depth, 1.0);
    return (frame.viewMatrixInverse * vec4(view.xyz / view.w, 1.0)).xyz;
}

// gradientNoise(), moving every frame with TAA so that the temporal filter averages it out.
float pixelNoise() {
#ifndef LUMARIS_FRAGMENT_SHADER
    return 0.5;
#else
    vec2 p = gl_FragCoord.xy + (taa ? 5.588238 * float(frame.frameIndex & 63) : 0.0);
    return gradientNoise(p);
#endif
}

// Eight points of a Vogel disk of radius 1.
const vec2 SHADOW_DISK[8] = vec2[](vec2(0.2500, 0.0000), vec2(-0.3193, 0.2925), vec2(0.0487, -0.5569), vec2(0.4027, 0.5248),
                                    vec2(-0.7386, -0.1302), vec2(0.6993, -0.4455), vec2(-0.2333, 0.8707), vec2(-0.4470, -0.8588));

// One lookup in the shadow map. With `traced` > 0 rays have looked for blocks that far towards the light: then only what is further away
// counts, and models (0 in the alpha of shadow_color), which the rays do not ask for.
float shadowTap(vec2 st, int cascade, float reference, float traced) {
    float lit = texture(shadowMap, vec4(st, float(cascade), reference));
    if (traced > 0.0 && lit < 1.0) {
        float blocks = textureLod(shadowColor, vec3(st, float(cascade)), 0.0).a;
        lit = min(max(lit, blocks), texture(shadowMap, vec4(st, float(cascade), reference - traced * shadowCascadeDepthPerBlock(cascade))));
    }
    return lit;
}

// Soft shadow in one cascade, about shadow_softness texels wide. With TAA: eight hardware 2x2 comparisons on a disk that turns every
// frame and from pixel to pixel, so a few frames together hold far more taps; without it a fixed 4x4 grid.
vec3 shadowSample(vec3 relative, vec3 n, float ndl, int cascade, float traced) {
    float texelBlocks = shadowCascadeTexel(cascade);
    // normal offset: look up a point slightly off the surface, more at grazing light, so a face does not shadow itself
    vec3 p = relative + n * texelBlocks * (1.0 + 2.0 * (1.0 - ndl));
    vec3 s = shadowCascadeCoord(p, cascade);
    float reference = s.z - texelBlocks * 1.5 * shadowCascadeDepthPerBlock(cascade);
    float softness = max(shadow_softness, 0.01);
    float lit = 0.0;
    if (taa) {
        float angle = 6.2831853 * pixelNoise();
        mat2 turn = mat2(cos(angle), sin(angle), -sin(angle), cos(angle));
        vec2 radius = frame.shadowMapSize.zw * (2.0 * softness);
        int skip = traced > 0.0 ? 2 : 1;  // little is left for the map to tell
        for (int i = 0; i < 8; i += skip) {
            lit += shadowTap(s.xy + turn * SHADOW_DISK[i] * radius, cascade, reference, traced);
        }
        lit *= 0.125 * float(skip);
    } else {
        vec2 texelStep = frame.shadowMapSize.zw * softness;
        for (int y = 0; y < 4; y++) {
            for (int x = 0; x < 4; x++) {
                lit += shadowTap(s.xy + (vec2(x, y) - 1.5) * texelStep, cascade, reference, traced);
            }
        }
        lit *= 0.0625;
    }
    return lit * sunThroughGlass(s.xy, cascade, reference);
}

// The filter's reach in texture units: lookups stay inside the cascade they are taken from.
float shadowMargin() {
    return 3.0 * frame.shadowMapSize.z * max(shadow_softness, 0.01);
}

// rgb: sun (or moon) visibility from the shadow map, 0..1 per channel (stained glass tints it); a: how much to trust it (0 outside the
// area the maps cover).
vec4 shadowVisibility(vec3 relative, vec3 n, float ndl, float traced) {
    float margin = shadowMargin();
    int cascade = shadowCascadeFor(relative, margin);
    if (cascade < 0) {
        return vec4(1.0, 1.0, 1.0, 0.0);
    }
    vec3 lit = shadowSample(relative, n, ndl, cascade, traced);
    // near the cascade's edge, fade into the next cascade, or out of the shadow map after the last one
    float fade = shadowCascadeFade(shadowCascadeCoord(relative, cascade), margin, 0.1);
    if (fade > 0.0 && cascade + 1 < frame.shadowCascadeCount) {
        lit = mix(lit, shadowSample(relative, n, ndl, cascade + 1, traced), fade);
        fade = 0.0;
    }
    return vec4(lit, 1.0 - fade);
}

#ifdef AMBER_FAR_SUN
#include "shaders/far_shadow.glsl"
#endif

// How much of the sun reaches a point: the shadow map where it reaches, sky light outside it, and on far land what stands in the way in the
// picture (AMBER_FAR_SUN). `traced`: see shadowTap.
vec3 sunVisibility(vec3 relative, vec3 n, float skyLight, float traced) {
    if (skyLight <= 0.0) return vec3(0.0);  // in a cave the answer below is 0 as well
    // outside the shadow map, sky light stands in for "is the sun visible from here"
    float skyVisibility = skyLight * skyLight * skyLight * skyLight;
    if (!shadows) {
        return vec3(skyVisibility * cloudSun(relative));
    }
    vec4 shadow = shadowVisibility(relative, n, max(dot(n, frame.shadowLightDirection.xyz), 0.0), traced);
#ifdef AMBER_FAR_SUN
    // the map may reach further than the chunks, but there is no far land in it
    if (frame.farDistance > 0.0) shadow.a *= 1.0 - smoothstep(frame.chunkDistance - 48.0, frame.chunkDistance - 8.0, length(relative.xz));
    if (far_shadows && shadow.a < 1.0 && frame.farDistance > 0.0) {
        // the bottom of a lake: every block of water takes some of the sky light, and none of it means that something hides the sun
        if (relative.y + frame.cameraPosition.y < float(frame.worldBounds.z)) skyVisibility = smoothstep(0.0, 0.3, skyLight);
        skyVisibility *= farSun(relative, n);
    }
#endif
    // a little sky light check as well: keeps caves deeper than the map's reach towards the light dark
    return mix(vec3(skyVisibility), shadow.rgb * smoothstep(0.0, 0.3, skyLight), shadow.a) * (cloudSun(relative) * landSun(relative));
}

vec3 sunVisibility(vec3 relative, vec3 n, float skyLight) {
    return sunVisibility(relative, n, skyLight, 0.0);
}

// Light arriving at a surface: the sun, the soft light (skyOn, or what bounce_read.glsl makes of it) and block light. `ndl` is the sun
// term (callers may soften it).
vec3 incomingLight(vec3 n, float ndl, vec3 visibility, vec3 soft, float blockLight, float ao) {
    return sunColor() * ndl * visibility + soft + torchLight(blockLight) * ao + placeLight(n) * (withoutSun() ? ao : 1.0);
}

// How much of the game's fog applies at `relative`: x environmental fog (lava, blindness) towards the fog colour, y the render-distance
// fog into the sky behind. Under water both are the water's (water.glsl), but for the sky over it.
vec2 fogAmounts(vec3 relative) {
    float spherical = length(relative);
    float environmental = clamp((spherical - frame.fogRange.z) / max(frame.fogRange.w - frame.fogRange.z, 1e-3), 0.0, 1.0);
    float distance = farFade(relative);
    if (underWater()) return vec2(0.0, relative.y > airNow.water.a ? distance : 0.0);
    environmental *= frame.fogColor.a;
    if (inTheEnd()) environmental = max(environmental, 1.0 - exp(-spherical / END_HAZE));
    else if (frame.farDistance > 0.0 && (frame.dimensionFlags & (DIMENSION_CEILING | DIMENSION_SUN)) == DIMENSION_CEILING) {
        environmental = max(environmental, 1.0 - exp(-max(spherical - NETHER_CLEAR, 0.0) / NETHER_HAZE));
    }
    return vec2(environmental, distance);
}

// The game's fog: what the camera is in (water, lava, powder snow, blindness...) has the light `air` (hazeLight), render-distance fog
// fades into the sky behind. `glows` (0..1): what gives light itself shines through the air of places without a sun.
vec3 applyFog(vec3 color, vec3 relative, vec3 air, vec3 sky, float glows) {
    vec2 fog = fogAmounts(relative);
    if (withoutSun() && frame.cameraFluid == FLUID_NONE) fog.x *= 1.0 - 0.5 * glows;
    return mix(mix(color, air, fog.x), sky, fog.y);
}

// Everything between the camera and a surface at `relative`: the haze (`open`: the surface's sky light, no haze in caves), the game's
// fog towards `sky` (the clear sky behind), the clouds in front and, nearest to the camera, the fog grid. sunlit: sunInAir(). rgb: the
// light all this adds, a: how much of the surface still shows.
vec4 airInFront(vec3 relative, float open, vec3 sky, vec4 clouds, vec2 st, float sunlit) {
    float t = hazeTransmittance(relative, open);
    vec2 fog = fogAmounts(relative);
    vec3 light = t < 1.0 || fog.x > 0.0 ? hazeLight(relative / max(length(relative), 1e-3), sunlit) : vec3(0.0);
    if (forked_lightning && t < 1.0) light += flashInAir(relative);
    vec4 air = vec4(light * (1.0 - t), t);
    vec4 farAir = farAirInFront(relative, open, sunlit);
    air = air * farAir.a + vec4(farAir.rgb, 0.0);
    air = mix(air, vec4(light, 0.0), fog.x);
    air = mix(air, vec4(sky, 0.0), fog.y);
    float cover = clouds.a > 0.0 ? cloudCover(relative, st) : 0.0;
    air = air * (1.0 - clouds.a * cover) + vec4(clouds.rgb * cover, 0.0);
    if (underWater()) {
        vec3 left;
        vec3 water = waterInFront(relative / max(length(relative), 1e-3), waterFar(relative), sunlit, left);
        return vec4(air.rgb * left + water, air.a * dot(left, vec3(1.0 / 3.0)));
    }
    vec4 fogNear = fogInFront(relative, st, false);
    return air * fogNear.a + vec4(fogNear.rgb, 0.0);
}

// Premultiplied colour that covers `coverage` of the pixel, seen through the air; the rest of the pixel is the lit world behind, which
// went through the air already.
vec3 throughAir(vec3 color, float coverage, vec4 air) {
    return color * air.a + air.rgb * coverage;
}

#endif
