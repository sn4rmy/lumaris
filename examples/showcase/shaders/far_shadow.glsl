#ifndef AMBER_FAR_SHADOW_GLSL
#define AMBER_FAR_SHADOW_GLSL
// Shadows of the sun on far land (Distant Horizons), which the shadow map does not reach: a walk from the surface towards the light, which looks
// in the depth of the picture for something in the way. Chunks and far land are in one depth, so both cast. The including shader declares
// `sceneDepth`.

#ifndef AMBER_FAR_SUN_STEPS
#define AMBER_FAR_SUN_STEPS 16
#endif
const int FAR_SUN_STEPS = AMBER_FAR_SUN_STEPS;
const float FAR_SUN_REACH = 0.3;  // of the distance to the camera: what a shadow is long there
const vec2 FAR_SUN_BLOCKS = vec2(60.0, 500.0);  // but at least and at most so many blocks
const float FAR_SUN_THICK = 6.0;  // blocks that something in the picture is taken to be thick, besides the length of a step
const float FAR_SUN_GUESS = 0.6;  // shadow where a low sun's light comes from beyond the edge of the picture

// How much of the sun reaches a surface at `relative` with the normal n, 0..1.
float farSun(vec3 relative, vec3 n) {
    float dist = length(relative);
    vec3 way = frame.shadowLightDirection.xyz;
    float reach = clamp(dist * FAR_SUN_REACH, FAR_SUN_BLOCKS.x, FAR_SUN_BLOCKS.y);
    mat4 toClip = frame.projectionMatrix * frame.viewMatrix;
    // off the surface, more so far away, where a pixel is wider
    vec4 start = toClip * vec4(relative + n * (0.05 + 0.0005 * dist), 1.0);
    vec4 along = toClip * vec4(way * reach, 0.0);
    float shift = taa ? pixelNoise() : 0.5, last = 0.0;
    for (int i = 0; i < FAR_SUN_STEPS; i++) {
        float s = (float(i) + shift) / float(FAR_SUN_STEPS), t = s * s + 0.1 / reach;
        vec4 at = start + along * t;
        vec2 st = at.xy / at.w * 0.5 + 0.5;
        if (at.w <= 0.0 || st != clamp(st, vec2(0.0), vec2(1.0))) {
            // nobody knows what is there. Lit, and every shadow would end at the edge
            return 1.0 - FAR_SUN_GUESS * (1.0 - smoothstep(0.15, 0.6, way.y)) * (1.0 - s) * (1.0 - s);
        }
        float depth = texelFetch(sceneDepth, ivec2(st * frame.screenSize.xy), 0).r;
        if (depth * at.w > at.z) {  // reversed: nearer than the walk
            float behind = at.w + viewSpaceAt(st, depth).z;
            if (behind > 0.05 + 0.0005 * dist && behind < FAR_SUN_THICK + 2.0 * (t - last) * reach) return smoothstep(0.8, 1.0, t);
        }
        last = t;
    }
    return 1.0;
}
#endif
