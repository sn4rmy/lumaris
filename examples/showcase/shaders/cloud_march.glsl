#ifndef AMBER_CLOUD_MARCH_GLSL
#define AMBER_CLOUD_MARCH_GLSL

// The cloud march along one view ray, shared by clouds.frag and clouds_tiled.comp. Each texel of cloud_trace marches one pixel of
// cloud_light: the one cloudCycleOffset picks this frame in its cloud_cycle x cloud_cycle block. clouds_resolve puts the samples
// together over the cycle.
//
// Lighting after the published talks: optical depth towards the light from a few close samples (the lit edge, Guerrilla, Nubis 2017)
// and the light volume for the rest of the way (Nubis 2023); multiple scattering as octaves that scatter less, are attenuated less and
// are less peaked forward (Wrenninge et al. 2013, as in Hillaire, SIGGRAPH 2016); darker edges where light has only just entered the
// cloud, seen away from the sun (the "powder" term of Guerrilla's Horizon Zero Dawn clouds, 2015); sky light that the cloud above a
// point takes away, so the bases are darker than the tops. The sun's colour depends on how much air its light went through, and the
// high clouds keep it a while after the sun has set for the ground. The air in front is the shared haze.

#include "shaders/atmosphere.glsl"
#include "shaders/cloud_field.glsl"

const float CLOUD_EXTINCTION = 0.115;

uniform sampler3D optics;  // cloud_optics

vec2 opticsAt(vec3 p) {
    float slices = float(textureSize(optics, 0).z);
    float z = clamp((p.y - floorY) / (ceilingY - floorY), 0.5 / slices, 1.0 - 0.5 / slices);
    return textureLod(optics, vec3(p.xz / 2048.0, z), 0.0).rg;
}

// How far below the horizon (as the sine of the angle) the sun can be and still reach a point at height y: the curve of the Earth,
// drawn much tighter than the real one, so the clouds keep the light for a little while after sunset, the high ones longest.
float cloudSunReach(float y) {
    return sqrt(2.0 * max(y - float(frame.worldBounds.z), 0.0) / 80000.0);
}

// Sunlight after its way through the air, with e the sine of the sun's elevation: white high up, golden low, red at the horizon (the
// blue is scattered out along the longer path; air mass after Kasten and Young 1989), kept bright as it reddens so that sunset
// clouds glow. Below about 30 degrees it turns amber faster than the thin air alone would: the pack's golden hour. Below the
// horizon the Earth's shadow.
vec3 sunThroughAir(float e) {
    float s = clamp(e, 0.0, 1.0);
    float airmass = 1.0 / (s + 0.50572 * pow(degrees(asin(s)) + 6.07995, -1.6364));
    vec3 t = exp(-airmass * vec3(0.020, 0.058, 0.150));
    vec3 air = t / mix(1.0, max(t.r, 1e-3), 0.55);
    vec3 amber = mix(vec3(1.05, 0.30, 0.12), vec3(1.15, 0.50, 0.18), smoothstep(0.0, 0.08, s));
    float golden = 0.85 * (1.0 - smoothstep(0.08, 0.50, s));
    return mix(air, amber, golden) * smoothstep(-0.012, 0.012, e);
}

// The light reaching the clouds at height y, before the clouds themselves take any of it away.
vec3 cloudLightColor(float y) {
    float strength = frame.options.sun_strength * 0.53 * (1.0 - 0.68 * cloudRain());
    if (cloudSunLit()) return sunThroughAir(frame.sunDirection.y + cloudSunReach(y)) * strength;
    float moonUp = smoothstep(-0.02, 0.1, frame.moonDirection.y + cloudSunReach(y));
    return vec3(0.095, 0.15, 0.29) * strength * moonUp * smoothstep(-0.24, -0.40, frame.sunDirection.y);
}

// The sky's light on the clouds, from above.
vec3 cloudAmbient() {
    float sunY = frame.sunDirection.y;
    float dusk = (1.0 - smoothstep(0.10, 0.54, abs(sunY))) * smoothstep(-0.22, 0.01, sunY);
    vec3 ambient = mix(vec3(0.026, 0.045, 0.088), vec3(0.43, 0.59, 0.81), frame.dayFactor);
    ambient = mix(ambient, vec3(0.40, 0.23, 0.24), dusk);
    return ambient * (1.0 - 0.54 * cloudStorm()) * (1.0 - 0.25 * cloudRain());
}

// The view ray through a point of the screen (uv 0..1, without jitter), in world axes.
vec3 cloudViewRay(vec2 uv) {
    vec4 view = frame.projectionMatrixInverse * vec4(uv * 2.0 - 1.0, 0.0, 1.0);
    return normalize(mat3(frame.viewMatrixInverse) * view.xyz);
}

// Where along the ray the march samples, per pixel, different in every cycle.
float cloudJitter(ivec2 pixel) {
    float seed = fract(52.9829189 * fract(dot(vec2(pixel) + 0.5, vec2(0.06711056, 0.00583715))));
    int cycle = frame.frameIndex / (cloud_cycle * cloud_cycle);
    return fract(seed + float(cycle & 255) * 0.618034);
}

// The high cirrus where the view ray crosses CIRRUS_Y, one sample: streaks drawn out along the wind, in patches of a few hundred blocks,
// moving faster than the clouds below. Thin ice: one forward-peaked scattering of the light and the sky's light. Premultiplied.
// Its coordinates repeat every 2048 blocks like the rest of the cloud field, so the wrap of cloud space does not show.
vec4 cirrusAlong(vec3 ray, vec3 eye, vec3 ambient, out float t) {
    t = 0.0;
    if (ray.y < 0.02 || eye.y >= CIRRUS_Y) return vec4(0.0);
    t = (CIRRUS_Y - eye.y) / ray.y;
    vec2 q = eye.xz + ray.xz * t - 2.0 * CLOUD_WIND * frame.time;
    float u = dot(q, vec2(2.0, 1.0)) / 2048.0;        // along the wind
    float v = dot(q, vec2(-1.0, 2.0)) / 2048.0 * 4.0;  // across it, four times finer
    float patches = textureLod(field, vec3(q / 2048.0, 0.71), 0.0).a;
    float amount = smoothstep(0.46, 0.72, patches) * (1.0 - 0.8 * cloudRain());
    if (amount <= 0.0) return vec4(0.0);
    // long silky strands that bend a little; in some patches they break up into ripples (cirrocumulus)
    v += 0.35 * (patches - 0.5);
    float streak = textureLod(field, vec3(u, v, 0.23), 0.0).a;
    float fibers = textureLod(field, vec3(u * 3.0, v * 2.5, 0.47), 0.0).a;
    float ripples = smoothstep(0.60, 0.80, textureLod(field, vec3(q / 2048.0 + 0.5, 0.13), 0.0).a);
    float dots = textureLod(field, vec3(u * 2.0, v * 2.0, 0.59), 0.0).b;
    float fine = 1.0 - smoothstep(1800.0, 4500.0, t);
    float c = smoothstep(0.52, 0.88, 0.70 * streak + 0.40 * mix(0.5, mix(fibers, dots, 0.45 * ripples), fine)) * amount;
    if (c < 0.003) return vec4(0.0);
    float alpha = 0.42 * c * (1.0 - smoothstep(3000.0, 8000.0, t));
    float cosine = dot(ray, cloudLightDir());
    float phase = 0.55 * hgPhase(cosine, 0.75) + 0.45;
    vec3 rgb = cloudLightColor(CIRRUS_Y) * (0.34 * phase) + ambient * 0.75;
    float haze = hazeTransmittance(ray * min(t, 6000.0), 1.0);
    rgb = rgb * haze + hazeLight(ray) * (1.0 - haze);
    return vec4(rgb * alpha, alpha);
}

// rgb: premultiplied radiance, a: coverage; range: distance of the first cloud and the mean distance of the cloud along the ray.
void marchClouds(vec3 ray, float jitter, out vec4 cloud_light, out vec2 cloud_range) {
    cloud_light = vec4(0.0);
    cloud_range = vec2(0.0);
    if ((frame.dimensionFlags & DIMENSION_SUN) == 0 || frame.cameraFluid != FLUID_NONE) return;
    vec3 eye = cloudCamera();
    vec3 ambient = cloudAmbient();
    vec4 layer = vec4(0.0);
    float first = 0.0;
    float depth = 0.0;

    float dy = abs(ray.y) < 1e-5 ? 1e-5 : ray.y;
    vec2 slab = (vec2(floorY, ceilingY) - eye.y) / dy;
    float start = max(0.0, min(slab.x, slab.y));
    float end = min(CLOUD_REACH, max(slab.x, slab.y));
    if (start < end) {
        float path = end - start;
        vec3 light = cloudLightDir();
        float cosine = dot(ray, light);
        float rain = cloudRain();
        // sunlight the ground throws back onto the cloud base
        vec3 ground = cloudLightColor(floorY) * vec3(0.30, 0.27, 0.21) * (0.10 * max(light.y, 0.0));

        // phase of each scattering octave: a forward lobe with a sharper core (the bright rim of a cloud in front of the sun) and a
        // weaker back lobe, flatter for every octave
        float phase0 = 0.62 * hgPhase(cosine, 0.55) + 0.12 * hgPhase(cosine, 0.86) + 0.26 * hgPhase(cosine, -0.25);
        float phase1 = 0.72 * hgPhase(cosine, 0.28) + 0.28 * hgPhase(cosine, -0.12);
        float phase2 = 0.72 * hgPhase(cosine, 0.14) + 0.28 * hgPhase(cosine, -0.06);
        float forward = 0.5 + 0.5 * cosine;
        forward *= forward;

        // how much the cloud beyond the close samples shades: under a low sun the way through the layer is long and light also gets
        // round the distant clouds, which at full strength would be dull grey
        float farShade = mix(0.4, 0.8, smoothstep(0.08, 0.38, light.y));
        bool low = cloud_quality == cloud_quality_low;
        bool high = cloud_quality == cloud_quality_high;
        // fewer steps looking up through the layer, more along the long rays towards the horizon
        int steps = clamp(int(path / (low ? 9.0 : high ? 4.0 : 5.5)), low ? 14 : high ? 36 : 24, low ? 28 : high ? 96 : 60);
        float warp = smoothstep(150.0, 650.0, path) * 0.77;  // long rays: samples closer together near the camera
        vec3 color = vec3(0.0);
        float trans = 1.0;
        float moment = 0.0;
        first = end;
        float sunE = frame.sunDirection.y;
        bool sunLit = cloudSunLit();
        float strength = frame.options.sun_strength * 0.53 * (1.0 - 0.68 * rain);
        vec3 moonLight = sunLit ? vec3(0.0) : cloudLightColor(0.5 * (floorY + ceilingY));
        for (int i = 0; i < steps; ++i) {
            float f = (float(i) + jitter) / float(steps);
            float t = start + path * mix(f, f * f, warp);
            vec3 p = eye + ray * t;
            float inside;
            float density = cloudAt(p, true, t, inside);
            if (density < 0.001) continue;
            float ds = path / float(steps) * mix(1.0, 2.0 * f, warp);
            float alpha = 1.0 - exp(-CLOUD_EXTINCTION * density * ds);
            float mass = trans * alpha;
            first = min(first, t);
            // optical depth towards the light: the first 16 blocks from close samples (2 on low, 4 on medium, 6 on high), the rest
            // from the light volume. Its cells are 32 blocks wide, too coarse for the lit side of a cloud, so the close samples reach
            // half a cell.
            vec2 o = opticsAt(p);
            float optical = farShade * o.x + (low ? 6.0 * density + 10.0 * densityAt(p + light * 10.0, false, t)
                : high ? 2.0 * densityAt(p + light * 1.0, true, t) + 2.0 * densityAt(p + light * 3.0, true, t)
                       + 3.0 * densityAt(p + light * 5.5, true, t) + 3.0 * densityAt(p + light * 8.5, true, t)
                       + 3.0 * densityAt(p + light * 11.5, false, t) + 3.0 * densityAt(p + light * 14.5, false, t)
                : 3.0 * densityAt(p + light * 1.5, true, t) + 3.0 * densityAt(p + light * 4.5, true, t)
                       + 5.0 * densityAt(p + light * 8.5, false, t) + 5.0 * densityAt(p + light * 13.5, false, t));
            float tau = 0.125 * optical;
            float sunlight = phase0 * exp(-tau) + 0.55 * phase1 * exp(-0.3 * tau) + 0.24 * phase2 * exp(-0.07 * tau);
            float powder = mix(1.0 - 0.45 * exp(-5.0 * density), 1.0, forward);
            float top = smoothstep(floorY, ceilingY, p.y);
            // the sky lights the outside of a cloud where little cloud lies above it, and hardly the inside: tops bright, bases dim and
            // a little blue (the idea is from Nubis 2023). Thin wisps are open to it wherever they are
            float open = 0.18 + 0.82 * sqrt(1.0 - inside * min(density, 1.0)) * exp(-0.045 * o.y);
            vec3 sky = ambient * open + ground * (1.0 - top);
            vec3 lightColor = sunLit ? sunThroughAir(sunE + cloudSunReach(p.y)) * strength : moonLight;
            color += mass * (sky + lightColor * (0.46 * sunlight * powder));
            moment += mass * t;
            trans *= 1.0 - alpha;
            if (trans < 0.03) break;
        }
        float alpha = 1.0 - trans;
        if (alpha >= 0.002) {
            depth = moment / alpha;
            vec3 radiance = color / alpha;
            if (trans < 0.03) alpha = 1.0;  // the march stopped early: the little light left would not change the colour
            // a soft limit only for the glare around the sun: the tone curve already bends the bright side of the clouds, and bending it
            // twice took their shading away
            float peak = max(radiance.r, max(radiance.g, radiance.b));
            float glare = max(0.0, peak - 0.85);
            radiance *= (min(peak, 0.85) + glare / (1.0 + 2.0 * glare)) / max(peak, 1e-4);
            float haze = hazeTransmittance(ray * depth, 1.0);
            radiance = radiance * haze + hazeLight(ray) * (1.0 - haze);
            float horizon = 1.0 - smoothstep(900.0, 1580.0, depth);
            layer = vec4(radiance * alpha, alpha) * horizon;
        } else {
            first = 0.0;
        }
    }

    // the cirrus far above, behind the layer
    float cirrusT = 0.0;
    vec4 cirrus = layer.a < 0.98 ? cirrusAlong(ray, eye, ambient, cirrusT) : vec4(0.0);
    vec4 total = layer + (1.0 - layer.a) * cirrus;
    if (total.a < 0.002) return;
    float behind = (1.0 - layer.a) * cirrus.a;
    cloud_light = total;
    cloud_range = vec2(layer.a > 0.002 ? first : cirrusT, (depth * layer.a + cirrusT * behind) / total.a);
}

#endif
