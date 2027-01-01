#version 460
#include <lumaris.glsl>
#include <lumaris_player.glsl>
#include "shaders/common.glsl"
#include "shaders/gbuffer.glsl"
#include "shaders/maps.glsl"

// Deferred lighting of the gbuffer (terrain, entities, the hand), over the sky pass's sky. The pack has a terrain pass, so it is in
// world mode: what the game still draws (particles, glint...) is an overlay in scene_color, put on top by the taa pass after the
// translucent layer.

uniform sampler2D sceneDepth;
uniform sampler2D gbufferAlbedo;
uniform sampler2D gbufferNormal;
uniform sampler2D gbufferMaterial;
uniform readonly image2D skyImage;  // sky
uniform sampler2D sunDisc;
uniform sampler2D handDepth;

uniform sampler3D glow;
uniform sampler3D glowGlass;  // glow_glass: what glass does to the game's block light
uniform sampler2D mist;
#ifdef LUMARIS_FEATURE_FAR_TERRAIN
#define AMBER_FAR_SUN
#endif
#include "shaders/shading.glsl"
#include <lumaris_voxels.glsl>
#include "shaders/waves.glsl"
#include "shaders/lamp_light.glsl"
#include "shaders/lamp_images.glsl"
#include "shaders/bounce_read.glsl"
uniform readonly image2D rainMap;     // rain_map
uniform readonly image2D rainGround;  // rain_ground
#include "shaders/rain.glsl"
#ifdef LUMARIS_RAYS
#include "shaders/sun_rays.glsl"
uniform readonly image2D sunShadow;  // sun_shadow: how much of the sun the rays saw
#endif

uniform readonly image2D lampLit;    // lamp_lit: the light of the lamps with their shadows
uniform readonly image2D lampSum;    // lamp_sum: the same without shadows
uniform readonly image2D lampGuide;  // lamp_guide: normal and distance of the pixels these were made for

#ifdef AMBER_MAPS
uniform readonly uimage2D surfaceImage;  // gbuffer_surface
const float MAP_GLOW = 3.0;

// How much more or less of the lamps a bump gets than the flat face it is on: the passes for them know only the face.
uniform readonly uimage2D lampWay;  // lamp_way
#include "shaders/lamp_way.glsl"
float lampsOnBump(ivec2 pixel, float dist, vec3 n, vec3 bump) {
    vec2 q = (vec2(pixel) - float(WAY_STEP / 2)) / float(WAY_STEP), f = fract(q);
    ivec2 last = imageSize(lampWay) - 1;
    vec4 sum = vec4(0.0);
    for (int i = 0; i < 4; i++) {
        ivec2 o = ivec2(i & 1, i >> 1);
        uvec2 t = imageLoad(lampWay, clamp(ivec2(floor(q)) + o, ivec2(0), last)).xy;
        // of the same surface
        if (t.y == 0u || dot(faceOf(t.y), n) < 0.9) continue;
        float w = (cornerWeight(o, f) + 1e-3) * exp(-abs(distanceOf(t.y) - dist) / (0.03 * dist + 0.02));
        sum += w * vec4(wayOf(t.x), 1.0);
    }
    if (sum.w < 1e-4) return 1.0;
    sum.xyz /= sum.w;
    // a single lamp gives the bump exactly this (lampOn); of light from all sides every bump gets the same
    float together = length(sum.xyz), onFace = dot(sum.xyz, n);
    return onFace > 0.0 ? mix(1.0, min(sqrt(max(dot(sum.xyz, bump), 0.0) / onFace), 2.0), together) : 1.0;
}
#endif

uniform readonly image2D aoImage;    // ao: how open a surface is, and its depth
#include "shaders/ao.glsl"

// How open the place is, from the image of half the size: a pixel lies on a texel or halfway between two or four of them, and those that
// lie on another surface do not count. They are told apart by depth alone, more of it on a surface seen from the side: by its plane it
// takes 0.1 ms longer and looks the same.
float openAt(ivec2 pixel, vec3 relative, vec3 n) {
    ivec2 a = pixel - 1 >> 1, b = min(pixel >> 1, imageSize(aoImage) - 1);
    vec4 up = vec4(imageLoad(aoImage, a).rg, imageLoad(aoImage, ivec2(b.x, a.y)).rg);
    vec4 down = vec4(imageLoad(aoImage, ivec2(a.x, b.y)).rg, imageLoad(aoImage, b).rg);
    float near = 0.01 + 0.003 * length(relative) / max(abs(dot(n, relative)), 0.02);
    vec4 w = max(1.0 - abs(vec4(up.yw, down.yw) / texelFetch(sceneDepth, pixel, 0).r - 1.0) / near, 1e-3);
    return dot(vec4(up.xz, down.xz), w) / dot(w, vec4(1.0));
}

const float HELD_LIGHT = 0.45;
const float CORNERS = 1.7, CORNERS_IN_LEAVES = 0.8;  // how dark corners get: the power of how open they are
const float CORNERS_FAR = 2.0;  // so much darker on far land, for which there are no corners from the game
const float TORCH_FAR = 6.0;     // so much brighter is the game's block light where the lamps of lamps.comp are long out of reach: villages at night, with far land
const vec3 GRASS_THROUGH = vec3(1.15, 1.25, 0.6), LEAF_THROUGH = vec3(1.6, 1.3, 0.6);  // what they make of the light that falls through them
const vec4 LEAF_WAX = vec4(1.1, 1.0, 0.75, 0.2);    // leaves are smooth: on the side of the sun they look this pale (rgb), so much of it (a)
const float LEAF_SKY = 1.0;  // how much of the light of the sky the sides of a crown get; its top 1.35
const float LAMP_BOUNCE = 0.35;  // what the walls and the air pass on: the part of the old, shadowless lamplight that stays
const float LAMP_KEPT = 0.3;     // the same where bounced light tells what the walls pass on; less where that is a lot

// Light of the lamps with their shadows (rgb) and how much of the game's block light here comes from them (a); the rest is from lamps
// this pack does not follow: lava, lamps beyond the volume or past the length of the list.
vec4 lampLight(ivec2 pixel, vec3 relative, vec3 n, bool thin, float blockLight) {
    if (lampGroups[0] == 0u) return vec4(0.0);  // no lamps: the passes for them did not run, their images are old
    float dist = length(relative);
    vec4 lit;  // rgb: the light, a: how much of the block light they explain
    if (lamp_shadow_step == 1) {
        lit = imageLoad(lampLit, pixel);
    } else {
        // from the texels around that lie on the same surface
        ivec2 size = imageSize(lampLit);
        vec2 q = texelOfPixel(vec2(pixel));
        ivec2 b = ivec2(floor(q));
        vec2 f = q - vec2(b);
        lit = vec4(0.0);
        float total = 0.0, fit = 0.0;
        vec4 weight;
        for (int i = 0; i < 4; i++) {
            ivec2 o = ivec2(i & 1, i >> 1);
            ivec2 at = clamp(b + o, ivec2(0), size - 1);
            vec4 g = imageLoad(lampGuide, at);
            float w = cornerWeight(o, f) + 1e-3;
            float same = g.w > 0.0 && dot(g.xyz, n) > 0.95 ? exp(-abs(g.w - dist) / (0.02 * dist + 0.02)) : 0.0;
            fit = max(fit, same);
            w *= same + 1e-5;
            lit += imageLoad(lampLit, at) * w;
            total += w;
            weight[i] = w;
        }
        lit /= total;
        if (fit < 0.1 && dist * abs(frame.projectionMatrixInverse[1][1]) * frame.screenSize.w < 1.0 / 128.0) {
            // an edge or a thin rail that none of them hit: work out its light here and keep only their shadows. Not far away, where a texel of a
            // block is less than four pixels wide: in the leaves of a wood this was a sixth of the pass, and nobody can see it
            vec3 open = vec3(0.0);
            for (int i = 0; i < 4; i++) {
                vec3 s = imageLoad(lampSum, clamp(b + ivec2(i & 1, i >> 1), ivec2(0), size - 1)).rgb;
                open += s * (lampGain(s) * weight[i] / total);
            }
            vec3 arrives = mix(vec3(0.5), min(lit.rgb / max(open, vec3(1e-12)), 1.0), greaterThan(open, vec3(1e-12)));  // where none shines there is no answer
            vec3 camera = cameraInVolume();
            vec3 p = relative + camera + n * (0.02 + 0.001 * dist);
            int near = lampsNear(p);
            vec4 sum = vec4(0.0, 0.0, 0.0, lampsExplain(near, p, blockLight, camera));
            uint left = thin ? lampsListed(near) : lampsFacing(near, n);
            for (int k = -1, i; (i = nextLamp(near, left, k)) >= 0;) {
                float w = lampOn(i, lampNow[i], p, n, thin);
                if (w > 0.0) sum.rgb += w * lampColours(i, lampNow[i], p);
            }
            lit = vec4(sum.rgb * arrives * lampGain(sum.rgb), sum.a);
        }
    }
    return vec4(lit.rgb * frame.options.block_light_strength, lit.a);
}

// The game's block light, which knows nothing of glass, in the colour that the voxel light has from the glass on its way.
vec3 glassTorchLight(float blockLight, vec4 glass, float fade) {
    vec3 torch = torchLight(blockLight);
    return glass.a > 0.0 ? mix(torch, glass.rgb * (mean3(torch) / glass.a), fade) : torch;
}

// The same without glass_light. The game's light is orange whatever gives it: around soul fire, portals and redstone it takes the colour of the voxel
// light.
vec3 colouredTorchLight(float blockLight, vec3 near, float fade) {
    vec3 torch = torchLight(blockLight);
    float cool = smoothstep(0.15, 0.5, near.b / max(near.r + near.b, 1e-4));
    float red = smoothstep(0.65, 0.9, (near.r - near.g) / max(near.r, 1e-4));
    return mix(torch, near * (mean3(torch) / max(mean3(near), 1e-4)), max(cool, red) * fade);
}

// How deep a surface lies under water (0: not under water), from the voxels: the water block in front of it and those above.
float depthUnderWater(vec3 relative, vec3 n) {
    vec3 p = relative + frame.cameraFract.xyz + n * 0.02;
    if (any(greaterThan(abs(p), vec3(40.0)))) return 0.0;  // the voxels reach 48 blocks, from a centre on a section boundary
    ivec3 block = frame.cameraBlock.xyz + ivec3(floor(p));
    WorldVoxel v = worldVoxel(block);
    if ((v.flags & VOXEL_FLUID) == 0u || v.emission != 0u) return 0.0;  // lava gives light
    float depth = float(block.y + 1) - (float(frame.cameraBlock.y) + p.y);
    for (int i = 1; i <= 12; i++) {
        if ((worldVoxel(block + ivec3(0, i, 0)).flags & VOXEL_FLUID) == 0u) break;
        depth += 1.0;
    }
    return max(depth - 0.11, 0.0);
}

// Is there water in front of a surface? Farther than the voxels reach, everything below the surface counts.
bool inWater(vec3 relative, vec3 n) {
    if (relative.y > airNow.water.a) return false;
    vec3 p = relative + frame.cameraFract.xyz + n * 0.02;
    return any(greaterThan(abs(p), vec3(40.0))) || (worldVoxel(frame.cameraBlock.xyz + ivec3(floor(p))).flags & VOXEL_FLUID) != 0u;
}

// A net of bright lines like those on the floor of a pool: where a sum of three bent, drifting waves comes near zero. Whole waves on
// 1024 blocks and whole swings an hour, like the waves above it (waves.glsl).
float causticNet(vec2 p) {
    p *= TURN / 1024.0;
    float t = frame.time * TURN / 3600.0;
    vec2 q = p + 0.45 * TURN / 1024.0 * vec2(sin(p.y * 277.0 + t * 516.0), sin(p.x * 310.0 - t * 458.0));
    float f = sin(q.x * 668.0 + t * 401.0) + sin(q.y * 750.0 - t * 344.0) + sin((q.x - q.y) * 538.0 + t * 516.0);
    return exp(-4.0 * f * f);
}

// Sunlight focused by the waves onto the ground below: broad patches where the big waves curve like a lens, and the fine net of the
// small ones, sharpest a block or two down. Both blur out in deep water; the net also fades with distance, where it would shimmer.
float caustics(vec3 relative, float depth) {
    vec3 light = frame.shadowLightDirection.xyz;
    vec2 p = wrappedPoint(relative) + light.xz / max(light.y, 0.2) * depth;  // where the sun ray crossed the surface
    float dist = length(relative);
    float focus = 1.0 - 0.9 * depth * waveCurvature(p, dist);
    float broad = mix(1.0, 0.86 / max(focus, 0.22), exp(-depth / 7.0));
    float strength = smoothstep(0.2, 1.5, depth) * exp(-depth / 9.0) * (1.0 - smoothstep(10.0, 28.0, dist)) * (1.0 - 0.6 * frame.rain);
    // the net averages to about 0.28, so the light stays the same on the whole
    return broad * mix(1.0, 0.5 + 1.8 * causticNet(p), strength);
}

// A wet surface is darker and richer in colour: water fills its pores, and light bounces around in them before it comes out. The bottom
// of a puddle is darker still, and muddy.
vec3 wetColour(vec3 base, float wet, float puddle, bool soaks) {
    vec3 c = base * mix(vec3(1.0), sqrt(sqrt(base)) * (soaks ? 0.68 : 0.78), wet);
    return mix(c, 0.42 * mix(c, vec3(luminance(c)), 0.35), puddle);
}

// Is this point of the hand part of a lamp it holds? The two hands are told apart by their side of the picture; what the other one swings may
// come a little over the middle.
bool lampInHand(vec3 relative) {
    float side = dot(relative, frame.viewMatrixInverse[0].xyz) * (playerIs(PLAYER_LEFT_HANDED) ? -1.0 : 1.0);
    return side > 0.1 && isLamp(frame.heldLight.z) || side < -0.1 && isLamp(frame.heldLight.w);
}

// What lamps in the hands give the hands and all they hold, over the game's light (hand_light in pack.json), which has no direction.
vec3 heldLight(vec3 relative, vec3 n) {
    vec3 sum = vec3(0.0);
    for (int i = 0; i < 2; i++) {
        float level = float(frame.heldLight[i]) / 15.0;
        if (level == 0.0) continue;
        float side = (i == 0) == playerIs(PLAYER_LEFT_HANDED) ? -1.0 : 1.0;
        vec3 to = normalize(mat3(frame.viewMatrixInverse) * vec3(0.5 * side, -0.15, -0.8) - relative);
        sum += LIGHT_COLOUR[lightKind(frame.heldLight[i + 2])] * (level * level * (0.65 + 0.35 * dot(n, to)));
    }
    return sum * (HELD_LIGHT * frame.options.block_light_strength);
}

in vec2 uv;

vec3 clearSkyAt(ivec2 pixel) {
    return packSky(imageLoad(skyImage, pixel), viewRay(uv));
}

out vec4 outColor;  // rgb: linear colour, a: how much water stands on the ground, for the puddles pass

void main() {
    ivec2 pixel = ivec2(gl_FragCoord.xy);
    vec4 albedo = texelFetch(gbufferAlbedo, pixel, 0);
    int blockId = surfaceId(albedo.a);
    if (blockId < 0 || debug_view == debug_view_scene) {
        vec3 sky = skyBehindClouds(clearSkyAt(pixel), texelFetch(sunDisc, pixel, 0).rgb, cloudsAt(uv));
        vec4 fogNear = fogInFront(vec3(0.0), uv, true);
        outColor = vec4(sky * fogNear.a + fogNear.rgb, 0.0);
        if (underWater()) outColor.rgb = seenThroughWater(sky, viewRay(uv), WATER_REACH, sunInAir(mist, uv, viewRay(uv)));
        return;
    }
    vec4 normal = texelFetch(gbufferNormal, pixel, 0);
    vec3 n = unpackNormal(normal.xyz);
    vec3 bump = n;  // the normal with the bumps of the resource pack
    float open = 1.0;
    vec4 mapOf = vec4(0.0);
#ifdef AMBER_MAPS
    Surface mapped = unpackSurface(imageLoad(surfaceImage, pixel).xy);
    bump = mapped.n;
    open = mapped.open;
    mapOf = mapped.specular;
#endif
    vec3 material = texelFetch(gbufferMaterial, pixel, 0).rgb;
    float blockLight = material.r;
    float skyLight = material.g;
    float ao = material.b;

    if (debug_view == debug_view_albedo) { outColor = vec4(srgbToLinear(albedo.rgb), 1.0); return; }
    if (debug_view == debug_view_normal) { outColor = vec4(srgbToLinear(bump * 0.5 + 0.5), 1.0); return; }
    if (debug_view == debug_view_maps) { outColor = vec4(srgbToLinear(mapOf.rga), 1.0); return; }
    if (debug_view == debug_view_light) { outColor = vec4(srgbToLinear(vec3(blockLight, skyLight, ao)), 1.0); return; }
    if (debug_view == debug_view_block_id) {
        vec3 c = blockId == 0 ? vec3(0.2) : fract(vec3(0.62, 0.38, 0.77) * float(blockId) * 3.1);
        outColor = vec4(srgbToLinear(c), 1.0);
        return;
    }

    vec3 base = srgbToLinear(albedo.rgb);
    vec3 lightDir = frame.shadowLightDirection.xyz;
    float hand = texelFetch(handDepth, pixel, 0).r;
    vec3 relative = hand > 0.0 ? handRelativePosition(uv, hand) : viewRelativePosition(uv, texelFetch(sceneDepth, pixel, 0).r);

    // under water, seen from under water: how deep, and how much of the sky is over the water there
    bool drowned = underWater() && (hand > 0.0 || inWater(relative, n));
    float deep = !drowned ? 0.0 : hand > 0.0 ? airNow.water.a : waterDepthAt(relative);
    float skySeen = drowned ? waterOpen(skyLight, deep) : skyLight;

    float wet = 0.0;
    float puddle = 0.0;
    if (wet_ground != wet_ground_off && hand == 0.0 && normal.a != SURFACE_ENTITY && blockId != block_snow && blockId != block_end_portal && groundWetness() > 0.001) {
        bool plant = isPlant(blockId) || blockId == block_leaves;
        vec2 rain = rainOn(relative, n, skyLight, wet_ground == wet_ground_puddles && n.y > 0.95 && !plant, sqrt(luminance(base)));
        wet = rain.x * groundWetness() * (plant ? 0.5 : mix(0.55, 1.0, max(n.y, 0.0)));
        puddle = rain.y * (blockId == block_soil ? 0.9 : 1.0);
        base = wetColour(base, wet, puddle, blockId == block_soil);
    }

    // corners: the game knows of whole blocks around, also of those the picture does not show, the picture of everything in it, mobs too
    vec3 aoTint = vec3(ao);
    if (ambient_occlusion && hand == 0.0) {
        bool plant = isPlant(blockId);
        float corners = blockId == block_leaves ? CORNERS_IN_LEAVES : CORNERS;
#ifdef AMBER_FAR_SUN
        if (frame.farDistance > 0.0) corners *= mix(1.0, CORNERS_FAR, smoothstep(frame.chunkDistance - 48.0, frame.chunkDistance, length(relative.xz)));
#endif
        ao = pow(min(ao, openAt(pixel, relative, plant ? vec3(0.0, 1.0, 0.0) : n)), corners);
        aoTint = aoOnColour(ao, base);
    }
    if (debug_view == debug_view_ao) { outColor = vec4(srgbToLinear(vec3(ao)), 1.0); return; }

    float ndl = max(dot(bump, lightDir), 0.0);
#ifdef AMBER_MAPS
    // a bump cannot catch the sun on a face that is turned away from it
    ndl *= smoothstep(0.0, 0.05, dot(n, lightDir)) * mapped.sun;
#endif
    float shine = 0.0;  // how much of the light comes through from behind
    if (isPlant(blockId) || blockId == block_leaves) {
        // thin leaves and grass let light through: soften the falloff, and glow against the sun
        float facing = dot(n, lightDir);
        shine = smoothstep(0.3, -0.3, facing);
        float against = max(dot(normalize(relative), lightDir), 0.0);
        against *= against;
        against *= 0.7 * against;
        ndl = blockId == block_leaves ? leafSun(facing) + against : mix(ndl, 0.5 + 0.5 * abs(facing), 0.7) + against;
    }
    // a face turned away from the light gets none of it: no shadow lookups there
    float seen = ndl > 0.0 || debug_view == debug_view_cascades ? 1.0 : 0.0;
    float traced = 0.0;
#ifdef LUMARIS_RAYS
    // pixel by pixel one or the other where the rays hand over to the shadow map
    if (shadows && ray_shadows && hand == 0.0 && seen > 0.0 && sunRayShare(relative) > pixelNoise()) {
        seen = imageLoad(sunShadow, pixel).r;
        traced = max(sunRayReach(relative), 0.1);
    }
#endif
    vec3 visibility = seen > 0.0 ? seen * sunVisibility(relative + lightDir * throughLeaves(blockId), n, skySeen, traced) : vec3(0.0);
    if (debug_view == debug_view_shadow) {
        outColor = vec4(vec3(visibility * ndl), 1.0);
        return;
    }
    if (debug_view == debug_view_cascades) {
        // which cascade each point takes its shadow from: red, green, blue, yellow; grey outside the maps
        const vec3 colors[4] = vec3[](vec3(1.0, 0.0, 0.0), vec3(0.0, 1.0, 0.0), vec3(0.0, 0.0, 1.0), vec3(1.0, 1.0, 0.0));
        int cascade = shadowCascadeFor(relative, shadowMargin());
        vec3 tint = cascade < 0 ? vec3(0.3) : colors[cascade];
        outColor = vec4(tint * (0.35 + 0.65 * visibility.g), 1.0);
        return;
    }

    if (drowned) {
        vec3 sun = waterSunWay();
        visibility *= sunThroughWater(deep) * mix(1.0, waterBeams(wrappedPoint(relative) + sun.xz / sun.y * deep), 0.5 * exp(-deep / 40.0));
        if (water_caustics && hand == 0.0) visibility *= caustics(relative, deep);
    } else if (water_caustics && hand == 0.0 && dot(visibility, vec3(1.0)) > 0.0) {
        // under water the sun loses red first on its way down, and the waves focus it into moving lines
        float depth = depthUnderWater(relative, n);
        if (depth > 0.0) {
            visibility *= exp(-depth / max(lightDir.y, 0.25) * vec3(0.18, 0.042, 0.03)) * caustics(relative, depth);
        }
    }
    // light from the voxels around, up to 31 blocks from the camera
    vec3 near = vec3(0.0);
    vec4 nearGlass = vec4(0.0);
    float nearFade = 0.0;
    if (local_light) {
        vec3 p = relative + frame.cameraFract.xyz + 0.48 * n;
        float reach = max(max(abs(p.x), abs(p.y)), abs(p.z));
        nearFade = 1.0 - smoothstep(24.0, 31.0, reach);
        if (nearFade > 0.0) {
            near = textureLod(glow, p / 64.0 + 0.5, 0.0).rgb;
            if (glass_light != glass_light_off) nearGlass = textureLod(glowGlass, p / 64.0 + 0.5, 0.0);
        }
    }
    vec3 soft = skyOn(bump, skyLight);
    float cells = 0.0;
    if (bounced_light) {
        // blades of grass and flowers stand in the light of the ground they grow on
        bool grass = isPlant(blockId) && hand == 0.0;
        vec3 at = frame.cameraFract.xyz + (hand == 0.0 ? relative + 0.5 * (grass ? vec3(0.0, 1.0, 0.0) : n) : vec3(0.0));
        vec4 bounced = softLight(at, grass ? vec3(0.0, 1.0, 0.0) : bump, skyOn(bump, skyLight), skyLight, 1.0, hand == 0.0 ? bounceFade(relative) : 1.0);
        soft = bounced.rgb;
        cells = bounced.a;
        if (debug_view == debug_view_bounced) { outColor = vec4(soft, 1.0); return; }
    }
    if (drowned) {
        // the game's light, and with it that of the cells, ends 15 blocks down
        vec3 own = skyOn(n, skySeen) * skyThroughWater(deep);
        soft = bounced_light ? mix(soft, own, smoothstep(3.0, 12.0, deep)) : own;
    }
    vec3 flash = flashOn(relative, isPlant(blockId) ? vec3(0.0, 1.0, 0.0) : n, skySeen);
    if (drowned) flash *= skyThroughWater(deep);
    soft = (soft * noonFill(n, skyLight) + endFlashOn(n, skyLight) + flash) * aoTint * open;
#ifdef AMBER_MAPS
    // light without a direction shows no bumps; most of it comes from above and past the viewer
    vec3 most = normalize(vec3(0.0, 1.0, 0.0) - normalize(relative));
    soft *= (1.0 + 0.5 * dot(bump, most)) / (1.0 + 0.5 * dot(n, most));
#endif
    float beside = lampsBeside(skyLight);
    if (blockId == block_leaves) soft *= LEAF_SKY + (1.35 - LEAF_SKY) * max(n.y, 0.0);  // the light of the sky comes through them too
    vec3 lit = base * incomingLight(n, ndl, visibility, soft, blockLight, ao);
    lit += base * sunColor() * visibility * (ndl * shine) * ((blockId == block_leaves ? LEAF_THROUGH : GRASS_THROUGH) - 1.0);
    if (blockId == block_leaves) lit += (luminance(base) * LEAF_WAX.rgb - base) * sunColor() * visibility * (ndl * (1.0 - shine) * LEAF_WAX.a);
    vec3 torch = torchLight(blockLight);  // is in there already
    vec3 torchHere = glass_light == glass_light_off ? colouredTorchLight(blockLight, near, nearFade) : glassTorchLight(blockLight, nearGlass, nearFade);
    if (frame.farDistance > 0.0 && !withoutSun()) torchHere *= mix(1.0, TORCH_FAR, smoothstep(60.0, 220.0, length(relative)));
    float spread = 1.0;  // how much of the shadowless lamplight stays
    if (local_light && lamp_shadows && hand == 0.0) {
        vec4 lamps_ = lampLight(pixel, relative, n, isPlant(blockId) || blockId == block_leaves, blockLight);
        // the lamps themselves stay as bright as they are
        spread = blockId == block_emissive || blockId == block_azure ? 1.0 : mix(1.0, mix(LAMP_BOUNCE, LAMP_KEPT / (1.0 + 3.0 * luminance(soft)), cells), lamps_.a);
#ifdef AMBER_MAPS
        lamps_.rgb *= lampsOnBump(pixel, length(relative), n, bump) * open;
#endif
        lit += base * lamps_.rgb * mix(vec3(1.0), aoTint, 0.6) * beside;
    }
    lit += base * (aoTint * torchHere * spread * beside - ao * torch);
    LumarisMaterial surface = blockMaterial(blockId);
    lit += base * surface.emission;
    if (mapOf.a == 0.0 && (isLamp(blockId) || hand > 0.0 && lampInHand(relative))) lit += base * 1.5;
    if (local_light && hand > 0.0) lit += base * (heldLight(relative, bump) * open * beside);
#ifdef AMBER_MAPS
    if (mapOf.a < GLOWS_ELSEWHERE) lit += base * (MAP_GLOW * mapOf.a);
#endif
    if (blockId == block_end_portal && hand == 0.0) {
        // a window, not a surface: nothing shines on it (end_portal.frag)
        lit = base * (1.0 + 5.0 * luminance(base));
        near = vec3(0.0);
    }
    vec3 surfaceColor;
    float dist = length(relative);
    vec3 dir = relative / max(dist, 0.001);
    // most of the picture is too near for the sky and the clouds to be seen in front of it, and often the air is clear
    float haze = hand == 0.0 ? hazeTransmittance(relative, smoothstep(0.0, 0.6, skyLight)) : 1.0;
    vec2 gameFog = fogAmounts(relative);
    vec3 air = haze < 1.0 || gameFog.x > 0.0 ? hazeLight(dir, hand == 0.0 ? sunInAir(mist, uv, dir) : 1.0) : vec3(0.0);
    if (forked_lightning && haze < 1.0) air += flashInAir(relative);
    // the sky pass leaves out what near blocks hide; a wet surface still mirrors it
    vec3 clearSky = gameFog.y > 0.0 ? clearSkyAt(pixel) : wet > 0.0 ? skyLightAt(dir, max(dir.y, 0.0), 1.0) : vec3(0.0);
    if (hand == 0.0) {
        lit += near * (base + 0.07) * frame.options.lantern_glow * 0.5 * nearFade * spread * beside;
        float glint = pow(max(0.0, dot(reflect(dir, bump), lightDir)), 48.0);
        // a wet surface shines too: a film of water mirrors the horizon at a flat angle, and the sun when it is back
        float film = wet * (1.0 - puddle) * (blockId == block_soil ? 0.22 : 1.0) * mix(0.3, 1.0, max(n.y, 0.0));
        lit += ((block_reflections ? 0.0 : surface.reflectivity) + 0.3 * film * (1.0 - frame.rain)) * glint * visibility * sunColor();
        if (film > 0.0) {
            float grazing = 1.0 - max(dot(-dir, n), 0.0);
            grazing *= grazing;
            lit += film * skyLight * skyLight * (0.03 + 0.36 * grazing * grazing) * clearSky;
        }
        surfaceColor = mix(air, lit, haze);
        if (inFarAir(dist)) {
            vec4 farAir = farAirInFront(relative, smoothstep(0.0, 0.6, skyLight), sunInAir(mist, uv, dir));
            surfaceColor = surfaceColor * farAir.a + farAir.rgb;
        }
        if (shafts && shadows && fog != fog_volumetric) {
            surfaceColor += sunThroughAir(max(frame.sunDirection.y, 0.0), 0.85) * textureLod(mist, uv, 0.0).r * frame.options.mist_strength;
        }
        surfaceColor = applyFog(surfaceColor, relative, air, clearSky, blockId == block_emissive || blockId == block_azure ? 1.0 : 0.0);
        if (gameFog.y > 0.0 || max(relative.y, 0.0) + frame.cameraPosition.y > floorY) {
            surfaceColor = mix(surfaceColor, behindClouds(surfaceColor, cloudsAt(uv)), cloudCover(relative, uv));
        }
        vec4 fogNear = fogInFront(relative, uv, false);
        surfaceColor = surfaceColor * fogNear.a + fogNear.rgb;
        if (underWater()) surfaceColor = seenThroughWater(surfaceColor, dir, waterFar(relative), sunInAir(mist, uv, dir));
    } else {
        surfaceColor = applyFog(lit, relative, air, clearSky, 0.0);
    }
    outColor = vec4(surfaceColor, puddle);
}
