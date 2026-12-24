#version 460
#define AMBER_WATER
#include <lumaris.glsl>
#include "shaders/translucent.glsl"
// What the puddles reflect. The lighting pass has made the ground wet and left in the alpha of `lit` how much water stands on it; here
// the water gets its rings and its reflections, the same ones a lake has. Put under what the translucent pass has drawn (water, glass,
// rain in front of the puddle), so this pass can read the lit world and still come out behind them.
uniform sampler2D gbufferMaterial;

void main() {
    ivec2 pixel = ivec2(gl_FragCoord.xy);
    float water = texelFetch(litColor, pixel, 0).a;
    float depth = texelFetch(sceneDepth, pixel, 0).r;
    if (water < 0.01 || depth <= 0.0) discard;
    vec2 st = screenPoint();
    vec3 relative = viewRelativePosition(st, depth);
    vec2 light = texelFetch(gbufferMaterial, pixel, 0).rg;
    vec2 slope = rainRings(relative, 1.0);
    vec3 n = normalize(vec3(slope.x, 1.0, slope.y));
    vec3 v = normalize(relative);
    vec3 r = reflect(v, n);
    r.y = abs(r.y);
    // more than real water gives back from above, or a puddle under a dark sky would be lost on the ground
    float fresnel = 0.05 + 0.95 * pow(1.0 - max(dot(-v, n), 0.0), 3.4);
    // the voxel ray starts in the cell above the ground, also where the puddle lies on a slab
    float inCell = fract(relative.y + frame.cameraFract.y + 0.03);
    // looking down into a puddle, or far away, what the screen does not show would hardly be seen in it
    float reach = water * fresnel > 0.1 ? 12.0 * (1.0 - smoothstep(20.0, 32.0, length(relative))) : 0.0;
    vec3 reflection = waterReflection(relative, r, light.y, inCell < 0.1 ? 0.12 : 1.05 - inCell, reach);
    vec3 glint = sunColor() * pow(max(dot(r, frame.shadowLightDirection.xyz), 0.0), 400.0) * 6.0;
    if (dot(glint, glint) > 1e-6) glint *= sunVisibility(relative, vec3(0.0, 1.0, 0.0), light.y);
    float coverage = water * fresnel;
    vec4 air = airInFront(relative, smoothstep(0.0, 0.6, light.y), clearSkyAt(pixel), cloudsAt(st), st);
    outColor = vec4(throughAir(water * (fresnel * reflection + glint), coverage, air), coverage);
    outMask = vec4(0.0, 0.25 * water, 0.0, 0.0);  // the rings move, for the upscaler
}
