#ifndef AMBER_TRANSLUCENT_GLSL
#define AMBER_TRANSLUCENT_GLSL

// Inputs of the translucent pass and its forward shading. The pass blends every output with premultiplied "over": outColor is
// premultiplied linear colour, the layer is put over the lit world by the taa pass. The lit world already went through the air (haze,
// fog, clouds) for its own distance; what this pass draws goes through it here, and only its own light does (throughAir).

uniform sampler2D litColor;    // the lit opaque world
uniform sampler2D sceneDepth;  // depth of the opaque world
uniform sampler2DArrayShadow shadowMap;  // shadow_depth
uniform sampler2DArrayShadow shadowMapTranslucent;  // shadow_depth_translucent (stained glass)
uniform sampler2DArray shadowColor;
uniform sampler2D skyColor;  // the sky pass's output
uniform sampler2D sunDisc;   // the sun alone

#include "shaders/common.glsl"
#include "shaders/shading.glsl"
#include "shaders/bounce_read.glsl"

out vec4 outColor;
// r: 1 on translucent parts of the hand (TAA takes no history there); g: how much of the pixel moves on its own, for the upscaler
out vec4 outMask;

vec2 screenPoint() {
    return gl_FragCoord.xy * frame.screenSize.zw;
}

// Behind the opaque world? The GPU finds that out only after a shader that can discard, so without asking, a lake behind a wall is
// shaded in full. Ask after the textures of the surface itself: they need the neighbouring pixels.
bool hidden() {
    return gl_FragCoord.z < texelFetch(sceneDepth, ivec2(gl_FragCoord.xy), 0).r;
}

vec3 clearSkyAt(ivec2 pixel) {
    return packSky(texelFetch(skyColor, pixel, 0));
}

// Glass, ice, slime, translucent mobs, particles and rain, blended over the world. Most of their colour is light passing through
// them, so they are lit from both sides (like the foliage in the lighting pass), not only on the side facing the sun.
vec4 shadeTranslucent(vec3 base, float alpha, vec3 n, vec3 relative, vec2 light, vec3 soft) {
    float ndl = 0.5 + 0.5 * abs(dot(n, frame.shadowLightDirection.xyz));
    vec3 c = base * incomingLight(ndl, sunVisibility(relative, n, light.y), soft, light.x, 1.0) * alpha;
    vec2 st = screenPoint();
    c = throughAir(c, alpha, airInFront(relative, smoothstep(0.0, 0.6, light.y), clearSkyAt(ivec2(gl_FragCoord.xy)), cloudsAt(st), st));
    return vec4(c, alpha);
}

vec4 shadeTranslucent(vec3 base, float alpha, vec3 n, vec3 relative, vec2 light) {
    return shadeTranslucent(base, alpha, n, relative, light, airyLight(relative, n, light.y, true));
}

#ifdef AMBER_WATER
#include <lumaris_trace.glsl>
#include "shaders/waves.glsl"
uniform readonly image2D rainMap;     // rain_map
uniform readonly image2D rainGround;  // rain_ground
#include "shaders/rain.glsl"
#ifdef LUMARIS_RAYS
#include "shaders/sun_rays.glsl"
#endif

// The sky seen along direction r: the sky pass's image with its clouds where r points into the screen, the game's sky and fog colours
// elsewhere.
vec3 skyReflection(vec3 r) {
    vec3 fallback = mix(displayToScene(frame.fogColor.rgb), displayToScene(frame.skyColor.rgb), smoothstep(-0.05, 0.35, r.y));
    vec4 clip = frame.projectionMatrix * (frame.viewMatrix * vec4(r, 0.0));
    if (clip.w <= 0.0) {
        return fallback;
    }
    vec2 suv = clip.xy / clip.w * 0.5 + 0.5;
    vec2 edge = smoothstep(vec2(0.0), vec2(0.1), suv) * smoothstep(vec2(0.0), vec2(0.1), 1.0 - suv);
    float w = edge.x * edge.y;
    return w > 0.0 ? mix(fallback, skyBehindClouds(packSky(textureLod(skyColor, suv, 0.0)), textureLod(sunDisc, suv, 0.0).rgb, cloudsAt(suv)), w) : fallback;
}

// Distance along the view axis of a depth of the opaque world (infinite for the sky).
float viewDepth(float depth) {
    vec4 v = frame.projectionMatrixInverse * vec4(0.0, 0.0, depth, 1.0);
    return -v.z / v.w;
}

// Where a point relative to the camera is on the jittered screen; z: its distance along the view axis.
vec3 onScreen(vec3 point) {
    vec4 clip = frame.projectionMatrix * (frame.viewMatrix * vec4(point, 1.0));
    return vec3(clip.xy / clip.w * 0.5 + 0.5 + frame.jitter.xy * frame.screenSize.zw, clip.w);
}

// The lit world reflected along r from `origin`, found on the screen: the ray goes out in steps that grow with distance until it
// passes behind the opaque depth, then the crossing is narrowed down. a: how far to trust it (0 when nothing was found; fades out at
// the edges of the screen).
vec4 screenReflection(vec3 origin, vec3 r, float noise, int steps) {
    float t = 0.0;
    float stride = 0.4 + 0.5 * noise;
    for (int i = 0; i < steps; i++) {
        float last = t;
        t += stride;
        vec3 q = onScreen(origin + r * t);
        if (q.z <= 0.05 || any(lessThan(q.xy, vec2(0.0))) || any(greaterThan(q.xy, vec2(1.0)))) return vec4(0.0);
        float behind = q.z - viewDepth(textureLod(sceneDepth, q.xy, 0.0).r);
        if (behind > 0.0) {
            if (behind > max(1.2, 1.5 * stride)) return vec4(0.0);  // passed behind something in front: unknown
            float lo = last;
            float hi = t;
            for (int k = 0; k < 4; k++) {
                float mid = 0.5 * (lo + hi);
                vec3 m = onScreen(origin + r * mid);
                if (m.z > viewDepth(textureLod(sceneDepth, m.xy, 0.0).r)) hi = mid; else lo = mid;
            }
            q = onScreen(origin + r * hi);
            vec2 edge = smoothstep(vec2(0.0), vec2(0.08), q.xy) * smoothstep(vec2(0.0), vec2(0.08), 1.0 - q.xy);
            return vec4(textureLod(litColor, q.xy, 0.0).rgb, edge.x * edge.y);
        }
        stride *= 1.3;
    }
    return vec4(0.0);
}

// A block the screen does not show, seen in the water: its colour from the voxels (the average of its textures, grass and leaves by
// biome), lit by the light in front of the face the ray entered (sky and block light of that voxel, sun through the shadow map).
vec3 reflectedBlock(WorldHit hit, vec3 point) {
    vec3 n = dot(hit.normal, hit.normal) > 0.0 ? hit.normal : vec3(0.0, 1.0, 0.0);
    WorldVoxel front = worldVoxel(hit.block + ivec3(round(n)));
    float skyLight = float(front.skyLight) / 15.0;
    float blockLight = float(front.blockLight) / 15.0;
    int group = int(hit.voxel.groupId);
#ifdef LUMARIS_VOXEL_COLOUR
    vec3 albedo = srgbToLinear(worldVoxelColour(hit.block).rgb);
#else
    vec3 albedo = group == block_foliage || group == block_leaves ? vec3(0.10, 0.20, 0.05) : vec3(0.23, 0.22, 0.17);
#endif
    float ndl = max(dot(n, frame.shadowLightDirection.xyz), 0.0);
    vec3 visibility = ndl > 0.0 ? sunVisibility(point, n, skyLight) : vec3(0.0);
    vec3 soft = skyOn(n, skyLight);
    if (bounced_light) soft = softLight(point + frame.cameraFract.xyz + 0.5 * n, n, soft, skyLight, 1.0, bounceFade(point)).rgb;
    vec3 c = albedo * incomingLight(ndl, visibility, soft, blockLight, 1.0);
    if (group == block_emissive || group == block_azure) c += vec3(1.0, 0.55, 0.25) * float(hit.voxel.emission) / 15.0;
    return c;
}

#ifdef LUMARIS_RAYS
const uint REFLECTED = RAYS_TERRAIN | RAYS_ENTITIES | RAYS_SELF;

// What a ray met that the screen does not show: the block or model as the lighting pass would light it, with the sun if a second ray finds it.
vec3 reflectedHit(RayHit hit) {
    vec3 n = hit.normal;
    float ao = clamp(hit.shade / gameFaceShade(n), 0.0, 1.0);
    // waves bend each ray differently: far away the average of the texture is enough
    vec3 albedo = srgbToLinear(rayTexture(hit, clamp(log2(hit.distance * 0.12), 0.0, 4.0)).rgb);
    bool thin = hit.blockId == block_foliage || hit.blockId == block_leaves;
    vec3 light = frame.shadowLightDirection.xyz;
    float ndl = max(dot(n, light), 0.0);
    if (thin) ndl = mix(ndl, 0.5 + 0.5 * abs(dot(n, light)), 0.7);
    vec3 start = hit.position + n * (hit.blockId == block_foliage && dot(n, light) < 0.0 ? -0.02 : 0.02);  // blades have two sides
    float sun = shadows ? smoothstep(0.0, 0.3, hit.light.y) : hit.light.y * hit.light.y * hit.light.y * hit.light.y;
    if (ndl <= 0.0 || sun <= 0.0 || shadows && rayBlocked(start, light, sunRayReach(hit.position), REFLECTED)) sun = 0.0;
    vec3 visibility = vec3(sun > 0.0 ? sun * cloudSun(hit.position) : 0.0);
    vec3 soft = skyOn(n, hit.light.y) * ao;
    if (bounced_light) soft = softLight(hit.position + frame.cameraFract.xyz + 0.5 * n, n, skyOn(n, hit.light.y), hit.light.y, ao, bounceFade(hit.position)).rgb;
    vec3 c = albedo * (incomingLight(ndl, visibility, soft, hit.light.x, ao) + blockMaterial(hit.blockId).emission);
    if (hit.blockId == block_emissive || hit.blockId == block_azure || hit.entityId == entity_glowing) c += albedo * 1.5;
    return applyHaze(c, hit.position, smoothstep(0.0, 0.6, hit.light.y));
}
#endif

// Trees and hills seen in a puddle, where the short voxel ray found nothing: it goes through leaves, and ends before a far slope. The rain
// map holds the height of the land and of the crowns, and a few steps over it find what hides the sky along r. a: 1 where something does.
vec4 landReflection(vec3 relative, vec3 r) {
    const float AT[6] = float[](2.5, 5.0, 8.5, 13.0, 21.0, 34.0);
    float shift = 0.75 + 0.4 * pixelNoise();
    for (int i = 0; i < 6; i++) {
        vec3 p = relative + frame.cameraFract.xyz + r * (AT[i] * shift);
        ivec2 column = ivec2(floor(p.xz));
        vec4 c = rainColumn(column);
        float under = c.x - float(frame.cameraBlock.y) - p.y;
        if (c.w == RAIN_UNKNOWN || under < 0.0 || (c.w == RAIN_LEAVES && under > 5.0)) continue;
#ifdef LUMARIS_VOXEL_COLOUR
        vec3 albedo = srgbToLinear(worldVoxelColour(ivec3(frame.cameraBlock.x + column.x, int(c.x) - 1, frame.cameraBlock.z + column.y)).rgb);
#else
        vec3 albedo = vec3(0.10, 0.20, 0.05);
#endif
        // a side or an underside: the light of the sky, and a little of the sun
        return vec4(albedo * incomingLight(0.15, vec3(1.0), airyLight(p, vec3(0.0, -1.0, 0.0), 0.8, false), 0.0, 1.0), 1.0);
    }
    return vec4(0.0);
}

// The blocks a ray meets in the voxels around the camera (a cliff, a roof, the far shore just off screen) instead of the sky they hide.
vec3 blockReflection(vec3 relative, vec3 r, float skyLight, float lift, float reach) {
    bool blocks = water_reflections == water_reflections_world || water_reflections == water_reflections_rays;
    WorldHit hit;
    if (blocks && reach > 0.0 && traceWorld(relative + vec3(0.0, lift, 0.0), r, reach, VOXEL_OCCLUDER, hit)) {
        return reflectedBlock(hit, relative + r * hit.distance);
    }
    // under a roof the sky is not what the water sees; the voxels tell that apart, sky light only roughly
    vec3 sky = skyReflection(r) * (blocks ? mix(1.0, skyLight * skyLight, 0.4) : skyLight * skyLight);
    if (reach < 48.0 && dot(relative.xz, relative.xz) < 40.0 * 40.0) {
        vec4 land = landReflection(relative, r);
        sky = mix(sky, land.rgb, land.a);
    }
    return sky;
}

// What the water reflects along r: the lit world where the screen shows it; elsewhere, with "rays", what a ray through the real geometry
// and the models around meets, and with "world" the blocks in the voxels.
// `lift`: how far above the water the voxel ray starts, to leave the block the water is in; `reach`: how far it goes (0: not at all; below 48 for
// puddles, which ask the rain map for trees and hills then).
vec3 waterReflection(vec3 relative, vec3 r, float skyLight, float lift, float reach) {
    vec4 found = water_reflections != water_reflections_sky ? screenReflection(relative, r, pixelNoise(), reach < 48.0 ? 13 : 22) : vec4(0.0);
    if (found.a >= 1.0) {
        return found.rgb;
    }
#ifdef LUMARIS_RAYS
    if (water_reflections == water_reflections_rays && reach > 0.0) {
        RayHit met;
        float far = rayDistance();
        bool meets = traceRay(relative + vec3(0.0, 0.02, 0.0), r, far, REFLECTED, met);
        // towards the end of the scene hills fade into the sky behind them; while it is still small, just after joining a world, into
        // what the voxels know
        float beyond = meets ? smoothstep(0.75 * far, 0.95 * far, length(met.position)) : 1.0;
        vec3 other = beyond == 0.0 ? vec3(0.0) : far < 48.0 ? blockReflection(relative, r, skyLight, lift, reach) : skyReflection(r);
        if (beyond < 1.0) other = mix(reflectedHit(met), other, beyond);
        return mix(other, found.rgb, found.a);
    }
#endif
    return mix(blockReflection(relative, r, skyLight, lift, reach), found.rgb, found.a);
}

// Water: what is behind it (bent by the waves, absorbed with depth), the world and the sky reflected at grazing angles, the sun's
// glint. From below (`fromBelow`: the camera is in the water) the surface shows the world above inside a cone, and beyond it reflects
// the water itself (total internal reflection); the water between the camera and the surface is the game's fog.
// rgb: the water's colour over the lit world; a: how much of what is behind still shows (see waterOutput).
vec4 shadeWater(vec3 waterColor, vec3 n, vec3 relative, vec2 light, bool fromBelow) {
    vec2 screenUv = screenPoint();
    vec3 v = normalize(relative);
    n = waveNormal(n, relative);
    if (rain_splashes && rainfall() > 0.0 && abs(n.y) > 0.9) {
        vec2 rings = rainRings(relative, rainOn(relative, vec3(0.0, 1.0, 0.0), light.y, false, 0.0).x);
        n = normalize(n + vec3(rings.x, 0.0, rings.y));
    }
    vec3 visibility = sunVisibility(relative, n, light.y);
    vec3 up = vec3(0.0, 1.0, 0.0);
    vec3 soft = skyOn(up, light.y);
    if (bounced_light) soft = softLight(relative + frame.cameraFract.xyz + 0.5 * up, up, soft, light.y, 1.0, bounceFade(relative)).rgb;
    vec3 scatter = waterColor * incomingLight(0.5, visibility, soft, light.x, 1.0) * 0.3;

    vec2 bentUv = screenUv + n.xz * 0.03 / max(1.0, length(relative) * 0.15);
    float behind = textureLod(sceneDepth, bentUv, 0.0).r;
    if (behind > gl_FragCoord.z) {
        // the bent sample is in front of the water (reverse-Z: larger is closer): look straight through instead
        bentUv = screenUv;
        behind = textureLod(sceneDepth, bentUv, 0.0).r;
    }
    vec3 background = textureLod(litColor, bentUv, 0.0).rgb;
    float cosine = clamp(dot(-v, n), 0.0, 1.0);  // can come out a hair above 1, and pow of a negative number is not a number

    if (fromBelow) {
        vec3 t = refract(v, n, 1.333);
        if (dot(t, t) == 0.0) {
            return vec4(scatter, 0.0);
        }
        float fresnel = 0.02 + 0.98 * pow(1.0 - clamp(dot(t, -n), 0.0, 1.0), 5.0);
        return vec4(mix(background, scatter, fresnel), 1.0 - fresnel);
    }

    float thickness = behind > 0.0 ? max(length(viewRelativePosition(bentUv, behind)) - length(relative), 0.0) : 64.0;
    // a little of the water's own colour even where it is shallow, so the surface is never invisible
    vec3 transmittance = exp(-thickness * vec3(0.30, 0.07, 0.05)) * 0.8;
    float through = dot(transmittance, vec3(1.0 / 3.0));

    vec3 r = reflect(v, n);
    r.y = abs(r.y);  // waves can tip a grazing reflection below the surface
    float fresnel = 0.02 + 0.98 * pow(1.0 - cosine, 5.0);
    // seen from above it gives back a few hundredths of the light: the sky will do, nobody misses the hill in it
    float worth = smoothstep(0.028, 0.045, fresnel);
    vec3 reflection = worth < 1.0 ? skyReflection(r) * light.y * light.y : vec3(0.0);
    if (worth > 0.0) reflection = mix(reflection, waterReflection(relative, r, light.y, 0.12, 48.0), worth);
    vec3 glint = sunGlint(r) * visibility;
    // The water's own light (scattered inside, reflected, the glint) goes through the air in front of the surface. What is seen
    // through it is the lit world, which went through the air already. The light of that air (haze, a cloud the camera is in) reaches
    // the eye without passing the water, so the water must not tint it.
    vec3 own = (1.0 - fresnel) * scatter * (1.0 - transmittance) + fresnel * reflection + glint;
    float coverage = 1.0 - (1.0 - fresnel) * through;
    vec4 air = airInFront(relative, smoothstep(0.0, 0.6, light.y), clearSkyAt(ivec2(gl_FragCoord.xy)), cloudsAt(screenUv), screenUv);
    background = transmittance * max(background - air.rgb, vec3(0.0)) + through * air.rgb;
    return vec4((1.0 - fresnel) * background + throughAir(own, coverage, air), (1.0 - fresnel) * through);
}

// The water's colour is computed over the lit world alone, but translucent things behind it (glass under water, a slime behind
// the surface) are already in the layer. Written as (rgb - k * lit, 1 - k), the "over" blend leaves the water's colour plus k times
// what those things changed, so they stay visible through the water.
vec4 waterOutput(vec4 water) {
    vec3 lit = texelFetch(litColor, ivec2(gl_FragCoord.xy), 0).rgb;
    return vec4(water.rgb - water.a * lit, 1.0 - water.a);
}
#endif

#endif
