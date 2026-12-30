#version 460
#include <lumaris.glsl>
#include "shaders/atmosphere.glsl"
#include "shaders/random.glsl"
#include "shaders/view.glsl"

// Halos: the air around torches, lanterns and carried lights glows a little, on a clear day too. The voxel light (lanterns.glsl) is
// added up along the way from the camera to the surface, so no wall lets a halo through. Half the resolution, a sample every
// two blocks, in other places in every pixel and frame: the pass that averages the frames smooths them, and puts the halos over the water and the smoke
// (frame_color.glsl). The volumetric fog has halos of its own (fog_light.comp).

uniform sampler2D depth;
uniform sampler2D handDepth;
uniform sampler3D glow;
layout(std430) readonly buffer glow_list { uint brickCount; };  // the parts of the light volume with light in them
in vec2 uv;
out vec3 halo;

const float STRIDE = 2.0;  // blocks between samples
const float HALO = 0.022;  // light per block of air
const float CORE = 0.9;    // how much of it keeps close to the lamp: the rest would fill a room like smoke

void main() {
    halo = vec3(0.0);
    float strength = HALO * frame.options.fog_glow * frame.options.lantern_glow * (1.0 - max(frame.effects.y, frame.effects.z));
    bool water = frame.cameraFluid == FLUID_WATER;
    if (water) strength *= 3.0;  // it scatters much more than air
    if (brickCount == 0u || strength <= 0.0 || fogActive() || (frame.cameraFluid != FLUID_NONE && !water) || texture(handDepth, uv).r > 0.0) return;
    if (withoutSun() && !inTheEnd()) strength *= 0.35;  // the air of the Nether glows by itself, and lava is everywhere
    vec3 relative = pointAt(uv - frame.jitter.xy * frame.screenSize.zw, texture(depth, uv).r);
    float reach = length(relative);
    vec3 dir = relative / reach;
    // the light volume: 31 blocks each way
    vec3 room = (31.0 - sign(dir) * frame.cameraFract.xyz) / max(abs(dir), 1e-5);
    float way = min(reach, min(room.x, min(room.y, room.z)));
    if (way <= 1.0) return;
    int steps = clamp(int(ceil(way / STRIDE)), 3, 16);
    float stride = way / float(steps);
    float shift = fract(gradientNoise(gl_FragCoord.xy) + 0.618034 * float(frame.frameIndex & 1023));
    vec3 sum = vec3(0.0);
    for (int i = 0; i < steps; i++) {
        float d = (float(i) + shift) * stride;
        vec3 p = frame.cameraFract.xyz + dir * d;
        vec3 lamp = textureLod(glow, p / 64.0 + 0.5, 0.0).rgb;
        float near = clamp(max(lamp.r, max(lamp.g, lamp.b)) / 2.5, 0.0, 1.0);
        vec3 far = abs(p);
        // brightest at the lamp itself; a light in the hand would veil the whole view
        sum += lamp * (mix(1.0, near, CORE) * smoothstep(1.0, 5.0, d) * (1.0 - smoothstep(24.0, 31.0, max(far.x, max(far.y, far.z)))));
    }
    // by day the air is bright anyway
    float bright = frame.dayFactor * smoothstep(0.2, 1.0, frame.cameraLight.w);
    halo = sum * (stride * strength * (1.0 - 0.6 * bright));
    if (water) halo *= vec3(0.45, 0.95, 1.0);
}
