#ifndef AMBER_TRANSLUCENT_GLSL
#define AMBER_TRANSLUCENT_GLSL

// Inputs of the translucent pass and its forward shading. The pass blends every output with premultiplied "over": outColor is
// premultiplied linear colour, the layer is put over the lit world by the taa pass. The lit world already went through the air (haze,
// fog, clouds) for its own distance; what this pass draws goes through it here, and only its own light does (throughAir).

uniform sampler2D litColor;    // the lit opaque world
uniform sampler2D sceneDepth;  // depth of the opaque world
uniform sampler2D skyColor;  // the sky pass's output
uniform sampler2D sunDisc;   // the sun, the moon and the stars alone
uniform sampler2D mist;      // scattering

#include "shaders/common.glsl"
#include "shaders/plants.glsl"
#ifdef LUMARIS_FEATURE_FAR_TERRAIN
#define AMBER_FAR_SUN
#define AMBER_FAR_SUN_STEPS 8  // water has no edges that would show it
#endif
#include "shaders/shading.glsl"
#include "shaders/bounce_read.glsl"

#ifndef AMBER_OWN_OUTPUTS
out vec4 outColor;
// r: 1 on translucent parts of the hand (TAA takes no history there); g: how much of the pixel moves on its own, for the upscaler
out vec4 outMask;
#endif

#ifndef AMBER_PIXEL
#define AMBER_PIXEL gl_FragCoord.xy  // the pixel of the screen that is drawn, for a pass of another size
#endif
vec2 screenPoint() {
    return (AMBER_PIXEL) * frame.screenSize.zw;
}

// Behind the opaque world? The GPU finds that out only after a shader that can discard, so without asking, a lake behind a wall is
// shaded in full. Ask after the textures of the surface itself: they need the neighbouring pixels.
bool hidden() {
    return gl_FragCoord.z < texelFetch(sceneDepth, ivec2(gl_FragCoord.xy), 0).r;
}

vec3 clearSkyAt(ivec2 pixel) {
    return packSky(texelFetch(skyColor, pixel, 0), viewRay(screenPoint()));
}

// airInFront() for this pixel. Most of what is drawn here is too near for the sky and the clouds to be seen in front of it.
vec4 airHere(vec3 relative, float skyLight) {
    vec2 st = screenPoint();
    bool fades = fogAmounts(relative).y > 0.0;
    vec3 sky = fades ? clearSkyAt(ivec2(gl_FragCoord.xy)) : vec3(0.0);
    vec4 clouds = fades || max(relative.y, 0.0) + frame.cameraPosition.y > floorY ? cloudsAt(st) : vec4(0.0);
    return airInFront(relative, smoothstep(0.0, 0.6, skyLight), sky, clouds, st, sunInAir(mist, st, normalize(relative)));
}

// The sun shafts in front of a point, as the lighting pass adds them to the opaque world: scattering has them up to the surface behind.
vec3 shaftsBefore(vec3 relative) {
    if (!shafts || !shadows || fog == fog_volumetric) return vec3(0.0);
    vec2 st = screenPoint();
    float behind = length(viewRelativePosition(st, max(texelFetch(sceneDepth, ivec2(AMBER_PIXEL), 0).r, 1e-6)));
    vec2 part = 1.0 - exp(-SHAFTS_FADE * min(vec2(length(relative), behind), SHAFTS_REACH));
    return sunThroughAir(max(frame.sunDirection.y, 0.0), 0.85) * (textureLod(mist, st, 0.0).r * frame.options.mist_strength * min(part.x / max(part.y, 1e-3), 1.0));
}

// Glass, ice, slime, translucent mobs, particles and rain, blended over the world. Most of their colour is light passing through
// them, so they are lit from both sides (like the foliage in the lighting pass), not only on the side facing the sun.
vec4 shadeTranslucent(vec3 base, float alpha, vec3 n, vec3 relative, vec2 light, vec3 soft) {
    float ndl = 0.5 + 0.5 * abs(dot(n, frame.shadowLightDirection.xyz));
    vec3 c = base * (incomingLight(n, ndl, sunVisibility(relative, n, light.y), soft, light.x, 1.0) + flashOn(relative, n, light.y)) * alpha;
    if (underWater() && relative.y < airNow.water.a) c *= skyThroughWater(waterDepthAt(relative));
    c = throughAir(c, alpha, airHere(relative, light.y)) + shaftsBefore(relative) * alpha;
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

// The sky seen along direction r: the sky pass's image with its clouds where r points into the screen, the sky alone elsewhere.
vec3 skyReflection(vec3 r) {
    vec4 clip = frame.projectionMatrix * (frame.viewMatrix * vec4(r, 0.0));
    float w = 0.0;
    vec2 suv = vec2(0.0);
    if (clip.w > 0.0) {
        suv = clip.xy / clip.w * 0.5 + 0.5;
        vec2 edge = smoothstep(vec2(0.0), vec2(0.1), suv) * smoothstep(vec2(0.0), vec2(0.1), 1.0 - suv);
        w = edge.x * edge.y;
    }
    // where a near block is on the screen there is no picture of the sky either
    vec4 seen = w > 0.0 ? textureLod(skyColor, suv, 0.0) : vec4(0.0);
    vec3 alone = min(w, seen.a) < 1.0 ? skyLightAt(r, r.y, 1.0) : vec3(0.0);
    return w > 0.0 ? mix(alone, skyBehindClouds(seen.rgb + alone * (1.0 - seen.a), textureLod(sunDisc, suv, 0.0).rgb, cloudsAt(suv)), w) : alone;
}

// Distance along the view axis of a depth of the opaque world (infinite for the sky).
float viewDepth(float depth) {
    mat4 back = frame.projectionMatrixInverse;
    return -(back[2][2] * depth + back[3][2]) / (back[2][3] * depth + back[3][3]);
}

// A point relative to the camera (w 1) or a direction (w 0) for the search below: divided by w, x and y are a place on the jittered screen
// and z is the depth there. A step along a ray is then an addition.
vec4 onScreen(vec4 p) {
    vec4 clip = frame.projectionMatrix * (frame.viewMatrix * p);
    return vec4(0.5 * clip.xy + (0.5 + frame.jitter.xy * frame.screenSize.zw) * clip.w, clip.zw);
}

// The lit world reflected along r from `origin`, found on the screen: the ray goes out in steps that grow with distance until it
// passes behind the opaque depth, then the crossing is narrowed down. Four steps at a time, so that the GPU waits for the memory once
// instead of four times. a: how far to trust it (0 when nothing was found; fades out at the edges of the screen). away: how far it is.
vec4 screenReflection(vec3 origin, vec3 r, float noise, int fours, out float away) {
    vec4 from = onScreen(vec4(origin, 1.0)), way = onScreen(vec4(r, 0.0));
    float stride = 0.4 + 0.5 * noise;
    float lo = 0.0, hi = 0.0;
    away = 0.0;
    for (int i = 0; i < fours; i++) {
        vec4 t = lo + stride * vec4(1.0, 2.3, 3.99, 6.187);  // each step 1.3 times as long as the one before
        vec4 w = from.w + way.w * t;
        vec4 x = (from.x + way.x * t) / w, y = (from.y + way.y * t) / w, z = (from.z + way.z * t) / w;
        vec4 depth = vec4(textureLod(sceneDepth, vec2(x.x, y.x), 0.0).r, textureLod(sceneDepth, vec2(x.y, y.y), 0.0).r,
                          textureLod(sceneDepth, vec2(x.z, y.z), 0.0).r, textureLod(sceneDepth, vec2(x.w, y.w), 0.0).r);
        // behind something, or off the screen
        vec4 ends = vec4(lessThan(z, depth)) + vec4(lessThan(w, vec4(0.05))) + step(0.5, max(abs(x - 0.5), abs(y - 0.5)));
        if (dot(ends, vec4(1.0)) > 0.0) {
            hi = ends.x > 0.0 ? t.x : ends.y > 0.0 ? t.y : ends.z > 0.0 ? t.z : t.w;
            lo = ends.x > 0.0 ? lo : ends.y > 0.0 ? t.x : ends.z > 0.0 ? t.y : t.z;
            break;
        }
        lo = t.w;
        stride *= 2.8561;
    }
    if (hi == 0.0) return vec4(0.0);
    vec4 p = from + way * hi;
    vec2 q = p.xy / p.w;
    if (p.w < 0.05 || max(abs(q.x - 0.5), abs(q.y - 0.5)) >= 0.5) return vec4(0.0);
    if (p.w - viewDepth(textureLod(sceneDepth, q, 0.0).r) > max(1.2, 1.5 * (hi - lo))) return vec4(0.0);  // passed behind something in front: unknown
    for (int k = 0; k < 4; k++) {
        float mid = 0.5 * (lo + hi);
        p = from + way * mid;
        if (p.z < textureLod(sceneDepth, p.xy / p.w, 0.0).r * p.w) hi = mid; else lo = mid;
    }
    away = hi;
    p = from + way * hi;
    q = p.xy / p.w;
    vec2 edge = smoothstep(vec2(0.0), vec2(0.08), q) * smoothstep(vec2(0.0), vec2(0.08), 1.0 - q);
    return vec4(textureLod(litColor, q, 0.0).rgb, edge.x * edge.y);
}

// A block the screen does not show, seen in the water: its colour from the voxels (the average of its textures, grass and leaves by
// biome), lit by the light in front of the face the ray entered (sky and block light of that voxel, sun through the shadow map).
vec3 reflectedBlock(WorldHit hit, vec3 point) {
    vec3 n = dot(hit.normal, hit.normal) > 0.0 ? hit.normal : vec3(0.0, 1.0, 0.0);
    WorldVoxel front = worldVoxel(hit.block + ivec3(round(n)));
    float skyLight = float(front.skyLight) / 15.0;
    float blockLight = float(front.blockLight) / 15.0;
    int group = int(hit.voxel.groupId);
#ifdef LUMARIS_VOXEL_COLOR
    vec3 albedo = srgbToLinear(worldVoxelColor(hit.block).rgb);
#else
    vec3 albedo = isPlant(group) || group == block_leaves ? vec3(0.10, 0.20, 0.05) : vec3(0.23, 0.22, 0.17);
#endif
    float ndl = max(dot(n, frame.shadowLightDirection.xyz), 0.0);
    vec3 visibility = ndl > 0.0 ? sunVisibility(point, n, skyLight) : vec3(0.0);
    vec3 soft = skyOn(n, skyLight);
    if (bounced_light) soft = softLight(point + frame.cameraFract.xyz + 0.5 * n, n, soft, skyLight, 1.0, bounceFade(point)).rgb;
    vec3 c = albedo * incomingLight(n, ndl, visibility, soft, blockLight, 1.0);
    if (group == block_emissive || group == block_azure) c += LIGHT_COLOUR[lightKind(group)] * float(hit.voxel.emission) / 15.0;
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
    bool thin = isPlant(hit.blockId) || hit.blockId == block_leaves;
    vec3 light = frame.shadowLightDirection.xyz;
    float ndl = max(dot(n, light), 0.0);
    if (thin) ndl = isPlant(hit.blockId) ? mix(ndl, 0.5 + 0.5 * abs(dot(n, light)), 0.7) : leafSun(dot(n, light));
    vec3 start = hit.position + n * (isPlant(hit.blockId) && dot(n, light) < 0.0 ? -0.02 : 0.02);  // blades have two sides
    float sun = shadows ? smoothstep(0.0, 0.3, hit.light.y) : hit.light.y * hit.light.y * hit.light.y * hit.light.y;
    if (ndl <= 0.0 || sun <= 0.0 || shadows && rayBlocked(start, light, sunRayReach(hit.position), REFLECTED)) sun = 0.0;
    vec3 visibility = vec3(sun > 0.0 ? sun * cloudSun(hit.position) : 0.0);
    vec3 soft = skyOn(n, hit.light.y) * ao;
    if (bounced_light) soft = softLight(hit.position + frame.cameraFract.xyz + 0.5 * n, n, skyOn(n, hit.light.y), hit.light.y, ao, bounceFade(hit.position)).rgb;
    vec3 c = albedo * (incomingLight(n, ndl, visibility, soft, hit.light.x, ao) + blockMaterial(hit.blockId).emission);
    if (hit.blockId == block_emissive || hit.blockId == block_azure || hit.entityId == entity_glowing) c += albedo * 1.5;
    vec3 way = normalize(hit.position);
    return applyHaze(c, hit.position, smoothstep(0.0, 0.6, hit.light.y), hazeLight(way, sunInAir(mist, screenPoint(), way)));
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
#ifdef LUMARIS_VOXEL_COLOR
        vec3 albedo = srgbToLinear(worldVoxelColor(ivec3(frame.cameraBlock.x + column.x, int(c.x) - 1, frame.cameraBlock.z + column.y)).rgb);
#else
        vec3 albedo = vec3(0.10, 0.20, 0.05);
#endif
        // a side or an underside: the light of the sky, and a little of the sun
        return vec4(albedo * incomingLight(vec3(0.0, -1.0, 0.0), 0.15, vec3(1.0), airyLight(p, vec3(0.0, -1.0, 0.0), 0.8, false), 0.0, 1.0), 1.0);
    }
    return vec4(0.0);
}

// The blocks a ray meets in the voxels around the camera (a cliff, a roof, the far shore just off screen) instead of the sky they hide.
// rgb: their light, a: how much of the sky it lets through (skyReflection).
vec4 blockReflection(vec3 relative, vec3 r, float skyLight, float lift, float reach) {
    bool blocks = water_reflections == water_reflections_world || water_reflections == water_reflections_rays;
    WorldHit hit;
    if (blocks && reach > 0.0 && traceWorld(relative + vec3(0.0, lift, 0.0), r, reach, VOXEL_OCCLUDER, hit)) {
        return vec4(reflectedBlock(hit, relative + r * hit.distance), 0.0);
    }
    // under a roof the sky is not what the water sees; the voxels tell that apart, sky light only roughly
    float sky = blocks ? mix(1.0, skyLight * skyLight, 0.4) : skyLight * skyLight;
    if (reach < 48.0 && dot(relative.xz, relative.xz) < 40.0 * 40.0) {
        vec4 land = landReflection(relative, r);
        return vec4(land.rgb * land.a, sky * (1.0 - land.a));
    }
    return vec4(0.0, 0.0, 0.0, sky);
}

// What the water reflects along r: the lit world where the screen shows it; elsewhere, with "rays", what a ray through the real geometry
// and the models around meets, and with "world" the blocks in the voxels. rgb and a as above.
// `lift`: how far above the water the voxel ray starts, to leave the block the water is in; `reach`: how far it goes (0: not at all; below 48 for
// puddles, which ask the rain map for trees and hills then).
vec4 waterReflection(vec3 relative, vec3 r, float skyLight, float lift, float reach) {
    float away;
    vec4 found = water_reflections != water_reflections_sky ? screenReflection(relative, r, pixelNoise(), reach < 48.0 ? 3 : 5, away) : vec4(0.0);
    if (found.a >= 1.0) return vec4(found.rgb, 0.0);
    vec4 other;
#ifdef LUMARIS_RAYS
    if (water_reflections == water_reflections_rays && reach > 0.0) {
        RayHit met;
        float far = rayDistance();
        bool meets = traceRay(relative + vec3(0.0, 0.02, 0.0), r, far, REFLECTED, met);
        // towards the end of the scene hills fade into the sky behind them; while it is still small, just after joining a world, into
        // what the voxels know
        float beyond = meets ? smoothstep(0.75 * far, 0.95 * far, length(met.position)) : 1.0;
        other = beyond > 0.0 && far < 48.0 ? blockReflection(relative, r, skyLight, lift, reach) : vec4(0.0, 0.0, 0.0, 1.0);
        if (beyond < 1.0) other = mix(vec4(reflectedHit(met), 0.0), other, beyond);
    } else
#endif
    other = blockReflection(relative, r, skyLight, lift, reach);
    return mix(other, vec4(found.rgb, 0.0), found.a);
}

// The surface from below: a film with waves on it, through which one sees the world above. Real water shows that only inside a cone and is a mirror
// beyond it, which looks like a hole one has to peep through; so nothing here may depend on the angle alone, only on the waves.
const float FILM_BEND = 1.3;   // how far the waves bend the view, times their slope (0.33 for real water, seen from right below)
const float FILM_BLUR = 0.011; // the ripples too small to be drawn blur it
const float FILM_OWN = 0.28;   // how much of the light comes from the water itself, mirrored by the surface
const int FILM_TAPS = 5;

// Ripples of half a block and less, over those of waves.glsl: from right below, the waves alone are too long to be seen. Numbers as there.
const vec4 RIPPLES[4] = vec4[](vec4(1590.0, -1180.0, 3440.0, 0.034), vec4(-780.0, -2390.0, 3870.0, 0.032), vec4(3010.0, 1040.0, 4350.0, 0.028), vec4(-2690.0, 2980.0, 4890.0, 0.024));

// xy: the slope they add, z: how much the surface bulges there, about -1..1
vec3 ripplesAt(vec2 p, float dist) {
    float t = frame.time * TURN / 3600.0;
    vec2 k = p * (TURN / 1024.0);
    p += vec2(sin(k.y * 311.0 + t * 1500.0) + 0.6 * sin(k.x * 523.0 - t * 1930.0), sin(k.x * 283.0 - t * 1420.0) + 0.6 * sin(k.y * 571.0 + t * 2010.0)) * 0.13;
    vec3 sum = vec3(0.0);
    for (int i = 0; i < 4; i++) {
        float per = length(RIPPLES[i].xy), fades = 1.0 - smoothstep(5000.0, 24000.0, dist * per);
        float phase = TURN * dot(p, RIPPLES[i].xy) / 1024.0 - RIPPLES[i].z * t;
        sum += vec3(RIPPLES[i].xy / per * (RIPPLES[i].w * cos(phase)), -0.4 * sin(phase)) * fades;
    }
    return sum;
}

// Where a point above the water is on the screen. Beyond the edge: back into it, there is no picture outside.
vec2 filmPlace(vec3 p, vec2 st) {
    vec4 at = onScreen(vec4(p, 1.0));
    return at.w < 0.05 ? st : 1.0 - abs(1.0 - abs(at.xy / at.w));
}

// How far behind the surface the world is at a place on the screen, up to `most`; -1: in front of it.
float filmBehind(vec2 st, float near, float most) {
    float depth = textureLod(sceneDepth, st, 0.0).r;
    return depth > gl_FragCoord.z ? -1.0 : depth > 0.0 ? clamp(length(viewRelativePosition(st, depth)) - near, 0.0, most) : most;
}

vec4 seenFromBelow(vec3 n, vec3 relative) {
    vec2 st = screenPoint();
    if (!underWater()) {
        // from a glass tunnel: the light goes through two surfaces of the water, and what they change adds up, so only a little
        vec2 bent = st + n.xz * 0.03 / max(1.0, length(relative) * 0.15);
        if (textureLod(sceneDepth, bent, 0.0).r > gl_FragCoord.z) bent = st;
        return vec4(textureLod(litColor, bent, 0.0).rgb, 1.0);
    }
    float near = length(relative);
    vec3 v = relative / near;
    vec2 at = wrappedPoint(relative);
    vec3 ripples = ripplesAt(at, near);
    vec2 slope = n.xz / max(-n.y, 0.2) + ripples.xy;  // of the height of the surface, along x and z
    float along = dot(slope, v.xz);
    // rays leave the water away from the slope; looking along the surface it is their height that changes
    vec3 way = v + vec3(slope.x, 1.5 * along, slope.y) * FILM_BEND;
    way.y = max(way.y, 0.01);
    // things right above the water hardly move, neither those behind this pixel nor those the bent ray would land on
    float behind = max(filmBehind(st, near, 400.0), 0.0), far = behind;
    float there = filmBehind(filmPlace(relative + normalize(way) * far, st), near, far);
    if (there >= 0.0) far = there;
    float turn = TURN * pixelNoise();
    vec3 seen = vec3(0.0);
    for (int i = 0; i < FILM_TAPS; i++) {
        float r = FILM_BLUR * sqrt((float(i) + 0.5) / float(FILM_TAPS)), a = turn + 2.399963 * float(i);
        vec2 q = filmPlace(relative + normalize(way + vec3(cos(a), 0.0, sin(a)) * r) * far, st);
        if (textureLod(sceneDepth, q, 0.0).r > gl_FragCoord.z) q = st;
        seen += textureLod(litColor, q, 0.0).rgb;
    }
    seen /= float(FILM_TAPS);
    // The sides of the waves that lean towards the eye mirror the water, the others let more of the world through. None on what lies on
    // the water: the game leaves out the surface under the middle of a raft.
    float bulge = clamp(waveCurvature(at, near) * 5.0 + ripples.z, -1.0, 1.0);
    float touches = smoothstep(0.2, 1.5, behind);
    float own = clamp(FILM_OWN * (1.0 + 0.9 * bulge + 7.0 * along), 0.05, 0.7) * touches;
    vec3 left;
    vec3 front = waterInFront(v, near, sunInAir(mist, st, v), left);
    vec3 down = normalize(vec3(v.x - 2.0 * slope.x, -max(v.y, 0.15), v.z - 2.0 * slope.y));
    vec3 film = front + left * waterLight(down, 0.0, WATER_REACH, 1.0);
    seen = front + max(seen - front, vec3(0.0)) * (1.0 - 0.22 * bulge * touches);  // a wave gathers the light of the sky, or spreads it
    return vec4(mix(seen, film, own), 1.0 - own);
}

// The sun on far water: waves too small to be drawn there make a wide path of it (the mirror images of all their slopes, after Cox and Munk).
const float FAR_GLINT = 0.14, FAR_GLINT_MOST = 2.5;
vec3 farGlint(vec3 v, float cosine, float gust) {
    vec3 light = frame.shadowLightDirection.xyz, h = normalize(light - v);
    float spread = 0.007 * gust, slope = dot(h.xz, h.xz) / max(h.y * h.y, 1e-4);
    float facing = 1.0 - clamp(dot(light, h), 0.0, 1.0);
    float mirrors = 0.02 + 0.98 * facing * facing * facing * facing * facing;
    return sunColor() * (min(FAR_GLINT * mirrors * exp(-slope / spread) / (3.14159 * spread * max(cosine, 0.08)), FAR_GLINT_MOST) * (1.0 - frame.rain));
}

// Water: what is behind it (bent by the waves, absorbed with depth), the world and the sky reflected at grazing angles, the sun's
// glint. From below (`fromBelow`) see seenFromBelow.
// rgb: the water's colour over the lit world; a: how much of what is behind still shows (see waterOutput).
vec4 shadeWater(vec3 waterColor, vec3 n, vec3 relative, vec2 light, bool fromBelow) {
    vec2 screenUv = screenPoint();
    vec3 v = normalize(relative);
    n = waveNormal(n, relative);
    if (rain_splashes && rainfall() > 0.0 && abs(n.y) > 0.9) {
        vec2 rings = rainRings(relative, rainOn(relative, vec3(0.0, 1.0, 0.0), light.y, false, 0.0).x);
        n = normalize(n + vec3(rings.x, 0.0, rings.y));
    }
    if (fromBelow) return seenFromBelow(n, relative);
    float cosine = clamp(dot(-v, n), 0.0, 1.0);  // can come out a hair above 1, and pow of a negative number is not a number
    float fresnel = 0.02 + 0.98 * pow(1.0 - cosine, 5.0);
    vec3 r = reflect(v, n);
    r.y = abs(r.y);  // waves can tip a grazing reflection below the surface
    // The reflection comes first, with its long searches: what is known before them has to be kept in the GPU's registers all the while.
    // seen from above it gives back a few hundredths of the light: the sky will do, nobody misses the hill in it
    float worth = smoothstep(0.028, 0.045, fresnel);
    vec4 near = worth > 0.0 ? waterReflection(relative, r, light.y, 0.12, 48.0) : vec4(0.0);
    vec3 reflection = near.rgb * worth;
    float sky = mix(light.y * light.y, near.a, worth);
    if (sky > 0.0) reflection += sky * skyReflection(r);
    vec3 visibility = sunVisibility(relative, n, light.y);
    vec3 up = vec3(0.0, 1.0, 0.0);
    vec3 soft = skyOn(up, light.y);
    if (bounced_light) soft = softLight(relative + frame.cameraFract.xyz + 0.5 * up, up, soft, light.y, 1.0, bounceFade(relative)).rgb;
    vec3 scatter = waterColor * (incomingLight(up, 0.5, visibility, soft, light.x, 1.0) + flashOn(relative, up, light.y)) * 0.3;

    vec2 bentUv = screenUv + n.xz * 0.03 / max(1.0, length(relative) * 0.15);
    float behind = textureLod(sceneDepth, bentUv, 0.0).r;
    if (behind > gl_FragCoord.z) {
        // the bent sample is in front of the water (reverse-Z: larger is closer): look straight through instead
        bentUv = screenUv;
        behind = textureLod(sceneDepth, bentUv, 0.0).r;
    }
    vec3 background = textureLod(litColor, bentUv, 0.0).rgb;

    float thickness = behind > 0.0 ? max(length(viewRelativePosition(bentUv, behind)) - length(relative), 0.0) : 64.0;
    // a little of the water's own colour even where it is shallow, so the surface is never invisible
    vec3 transmittance = exp(-thickness * vec3(0.30, 0.07, 0.05)) * 0.8;
    float through = dot(transmittance, vec3(1.0 / 3.0));

    vec3 glint = sunGlint(r);
    float far = farWater(length(relative));
    if (far > 0.0) glint = mix(glint, farGlint(v, cosine, gustAt(wrappedPoint(relative))), far);
    glint *= visibility;
    // The water's own light (scattered inside, reflected, the glint) goes through the air in front of the surface. What is seen
    // through it is the lit world, which went through the air already. The light of that air (haze, a cloud the camera is in) reaches
    // the eye without passing the water, so the water must not tint it.
    vec3 own = (1.0 - fresnel) * scatter * (1.0 - transmittance) + fresnel * reflection + glint;
    float coverage = 1.0 - (1.0 - fresnel) * through;
    vec4 air = airHere(relative, light.y);
    background = transmittance * max(background - air.rgb, vec3(0.0)) + through * air.rgb;
    return vec4((1.0 - fresnel) * background + throughAir(own, coverage, air), (1.0 - fresnel) * through);
}

// Ice: like glass, and it mirrors the picture and the sky like the packed ice next to it (gloss.glsl), but always sharp and without the
// blocks that the picture does not show: this shader has the search for the water already.
vec4 shadeIce(vec3 base, float alpha, vec3 n, vec3 relative, vec2 light) {
    vec4 plain = shadeTranslucent(base, alpha, n, relative, light);
    vec3 v = normalize(relative), r = reflect(v, n);
    float grazing = 1.0 - clamp(dot(-v, n), 0.0, 1.0);
    float share = 0.09 + 0.8 * grazing * grazing * grazing * grazing * grazing;
    float away;
    vec4 found = water_reflections != water_reflections_sky ? screenReflection(relative + 0.01 * n, r, pixelNoise(), 3, away) : vec4(0.0);
    float open = light.y * light.y * smoothstep(-0.1, 0.1, r.y) * (1.0 - found.a);
    vec3 mirrored = found.rgb * found.a;
    if (open > 0.0) mirrored += open * skyReflection(r);
    share *= found.a + open;
    vec3 glint = sunGlint(r);
    if (dot(glint, glint) > 1e-6) glint *= sunVisibility(relative, n, light.y);
    return vec4(plain.rgb * (1.0 - share) + share * mirrored / max(found.a + open, 1e-3) + glint, plain.a + share * (1.0 - plain.a));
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
