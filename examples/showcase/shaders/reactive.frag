#version 460
// How little of earlier frames the upscaler should keep, per pixel: things that move on their own (particles, rain, waves, embers),
// which have no motion vectors. Only while upscaling.
uniform sampler2D litColor;
uniform sampler2D translucentLayer;
uniform sampler2D translucentMask;
uniform sampler2D sceneColor;  // the game's overlay
out float reactive;

void main() {
    ivec2 p = ivec2(gl_FragCoord.xy);
    vec4 layer = texelFetch(translucentLayer, p, 0);
    vec2 mask = texelFetch(translucentMask, p, 0).rg;
    float amount = max(mask.g, 0.5 * texelFetch(sceneColor, p, 0).a);
    if (layer.a == 0.0) {
        // embers only add light
        float glow = dot(layer.rgb, vec3(1.0));
        amount = max(amount, glow / (glow + dot(texelFetch(litColor, p, 0).rgb, vec3(1.0)) + 1e-4));
    }
    // more than this makes the picture flicker
    reactive = min(amount, 0.9);
}
