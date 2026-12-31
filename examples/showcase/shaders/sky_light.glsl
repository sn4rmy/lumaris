#ifndef AMBER_SKY_LIGHT_GLSL
#define AMBER_SKY_LIGHT_GLSL

// The light of the sky, one function for the sky itself (sky.frag), the haze, the fog and what water mirrors, so that they all meet
// without a seam. Air scatters blue light most, and in a thin flat layer of it, lit by the sun, the light scattered once has a closed
// form; what is scattered more often is a second, simpler term.

#ifndef SKY_PASS
#define READS_NOW
#endif
#include "shaders/sky_now.glsl"
#include "shaders/water.glsl"

#ifdef SKY_PASS
flat in SkyNow now;  // sky passes have no storage: from sky.vert
#endif

// Along direction `dir` (unit), at height y of the sky (the sine of the elevation, below 0 as at the horizon); `dust` (0..1): how much of
// the glow around the sun and the moon there is.
vec3 skyLightAt(vec3 dir, float y, float dust) {
    vec3 game = mix(now.gameTop.rgb, now.game.rgb, clamp(now.gameTop.a / max(y, 1e-4), 0.0, 1.0));
    if (now.gameLow.a > 0.0 && dir.y < 0.0) game = mix(game, now.gameLow.rgb, exp(now.gameLow.a / min(dir.y, -1e-3)));
    if (now.game.a >= 1.0) return game;

    float mu = dot(dir, frame.sunDirection.xyz);
    vec4 once, often;
    if (y > 0.0) {
        skyAir(y, now.cold.a, now.warm.a, now.often.rgb, once, often);
    } else {
        once = now.onceLow;
        often = now.oftenLow;
    }
    vec3 c = (once.rgb * (1.0 + mu * mu) + often.rgb) * mix(now.cold.rgb, now.warm.rgb, (0.5 + 0.5 * mu) * (1.0 - 0.7 * smoothstep(0.0, 0.6, y)));
    if (dust > 0.0) c += now.dust.rgb * (dust * often.a * (0.040 * hgPhase(mu, 0.80) + 0.060 * hgPhase(mu, 0.45)));
    c /= 1.0 + 0.45 * luminance(c);
    c = mix(c, luminance(c) * now.biome.rgb, now.biome.a);

    // the night is lighter along the horizon and around the moon
    float thick = 1.0 - max(y, 0.0);
    c += now.night.rgb * (1.0 + 1.2 * thick * thick * thick);
    if (dust * now.night.a > 0.0) c += vec3(0.10, 0.13, 0.22) * (dust * now.night.a * hgPhase(dot(dir, frame.moonDirection.xyz), 0.80));
    return mix(c, game, now.game.a);
}

// The light a surface with normal n gets without the sky and without lamps.
vec3 placeLight(vec3 n) {
    float below = 0.5 - 0.5 * n.y;
    return 0.004 + now.place.rgb * (0.85 + 0.15 * n.y) + now.lava.rgb * (below * below);
}

// Light that the air scatters towards the camera along `dir`, per unit of density: the sun or moon (times `sun`, how much of it
// reaches the point) and the sky (times `sky`, how much of it the point sees).
vec3 fogLight(vec3 dir, vec3 sun, float sky) {
    float phase = fogPhase(dot(dir, frame.shadowLightDirection.xyz)) * mix(0.5, 1.0, frame.dayFactor);
    return sunColor() * sun * (0.09 * phase) + 0.75 * skyLightAt(dir, 0.0, 0.0) * sky;
}

// The light the air scatters towards the camera along direction `dir`: that of the sky behind it. With the fog grid the same light as in
// the grid, with the sun unshadowed (far away the shadow map does not reach), so the haze beyond the grid continues the fog's colour.
// sunlit: the part of the way on which the sun reaches the air. In front of a hill that hides the sun there is no glow around it.
vec3 hazeLight(vec3 dir, float sunlit) {
    return fogActive() ? fogLight(dir, vec3(1.0), 1.0) : skyLightAt(dir, max(dir.y, 0.0), sunlit);
}

#ifdef READS_NOW
bool inFarAir(float dist) {
    return airNow.farAir.x > 0.0 && dist > FAR_AIR_FROM;
}

// The air over far land in front of a point: rgb the light it adds, a: how much of the point still shows. `open` as in hazeTransmittance:
// it counts only for a camera that is in a cave itself.
vec4 farAirInFront(vec3 relative, float open, float sunlit) {
    float dist = length(relative);
    if (!inFarAir(dist)) return vec4(0.0, 0.0, 0.0, 1.0);
    vec3 dir = relative / dist;
    vec2 depth = farAirDepth(airNow.farAir, dir, dist) * max(open, smoothstep(0.0, 0.2, frame.cameraLight.w));
    float all_ = depth.x + depth.y;
    float t = exp(-all_);
    // the thin air has the light of the sky behind it. The shadow of a hill near by does not reach far into it
    vec3 sky = skyLightAt(dir, max(dir.y, 0.0), mix(sunlit, 1.0, smoothstep(300.0, 1200.0, dist)));
    // drops of water scatter all colours alike, so by day the mist is whiter than the sky; where the land ends it has to look like the sky
    vec3 mist = sunColor() * (0.09 * fogPhase(dot(dir, frame.shadowLightDirection.xyz)) * mix(0.5, 1.0, frame.dayFactor)) + 0.75 * sky;
    mist = mix(mist, vec3(luminance(mist)), 0.6 * smoothstep(0.10, 0.45, frame.sunDirection.y));
    mist = mix(mist, sky, smoothstep(0.3, 0.8, dist / frame.farDistance));
    return vec4(mix(sky, mist, depth.y / max(all_, 1e-6)) * (1.0 - t), t);
}

// That part in front of a surface, under water with the beams in it: `scattering` has it from the shadow map. Without it a guess: what is seen
// right beside the sun hides it from the air in front.
float sunInAir(sampler2D scattered, vec2 st, vec3 dir) {
    if (underWater()) {
        if (!shafts || !shadows) return airNow.waterSky.a;
        // 3 x 3 texels: the noise in them is made so that together they hold nearly every place along the ray
        vec2 d = 0.8 / vec2(textureSize(scattered, 0));
        return 0.25 * (textureLod(scattered, st + d, 0.0).g + textureLod(scattered, st - d, 0.0).g + textureLod(scattered, st + vec2(d.x, -d.y), 0.0).g
                     + textureLod(scattered, st + vec2(-d.x, d.y), 0.0).g);
    }
    if (shafts && shadows && fog != fog_volumetric) return textureLod(scattered, st, 0.0).g;
    return 1.0 - smoothstep(0.6, 0.95, dot(dir, frame.sunDirection.xyz));
}
#endif

// A colour seen at `relative`, through the haze, with `air` the hazeLight() there. For premultiplied colour use hazeTransmittance and
// add air * (1 - t) * alpha.
vec3 applyHaze(vec3 color, vec3 relative, float open, vec3 air) {
    return mix(air, color, hazeTransmittance(relative, open));
}
#endif
