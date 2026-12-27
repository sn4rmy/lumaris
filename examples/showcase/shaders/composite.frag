#version 460
#include <lumaris.glsl>
#include "shaders/common.glsl"
#include "shaders/random.glsl"

uniform sampler2D sceneColor; // linear colour from the taa pass
uniform sampler2D bloomTexture;

in vec2 uv;
out vec4 outColor;

void main() {
    vec3 color = texture(sceneColor, uv).rgb;

    if (bloom) {
        // the bloom chain adds 4 levels on top of each other; normalise
        color += texture(bloomTexture, uv).rgb * (frame.options.bloom_strength / 4.0);
    }

    color = applyTonemap(color * frame.options.exposure);

    if (frame.options.vignette) {
        vec2 d = uv - 0.5;
        float v = 1.0 - frame.options.vignette_strength * smoothstep(0.2, 0.85, dot(d, d) * 2.0);
        color *= v;
    }

    float luma = clamp(luminance(color), 0.0, 1.0);
    if (frame.options.palette == palette_amber) {
        color *= mix(vec3(0.92, 1.03, 1.08), vec3(1.04, 1.01, 0.93), smoothstep(0.0,0.75,luma));
        color = mix(vec3(luma), color, 1.055) + vec3(0.002,0.005,0.009) * (1.0-luma);
    } else if (frame.options.palette == palette_coast) {
        color = mix(vec3(luma),color * vec3(0.92,1.04,1.10),0.89);
    }
    // the screen has 256 steps of each colour: half a step of noise, and a smooth sky shows no rings
    outColor = vec4(linearToSrgb(clamp(color, 0.0, 1.0)) + (gradientNoise(gl_FragCoord.xy) - 0.5) / 255.0, 1.0);
}
