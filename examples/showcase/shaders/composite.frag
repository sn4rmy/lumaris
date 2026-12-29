#version 460
#include <lumaris.glsl>
#include "shaders/common.glsl"
#include "shaders/random.glsl"

uniform sampler2D sceneColor; // linear colour from the taa pass
uniform sampler2D bloomTexture;

layout(std430) readonly buffer eye { float eyeStops; };

in vec2 uv;
out vec4 outColor;

const int BLOOM_LEVELS = 6;  // bloom_down and bloom_up repeat one time less
const vec4 NIGHT_EYE = vec4(0.50, 1.25, 3.30, 0.72);

// By night the eye sees with its rods: hardly any colour, reds go dark first, and all of it looks blue (the Purkinje shift; after Patry,
// "Real-Time Samurai Cinema", SIGGRAPH 2021). The brighter a place, the more it keeps its colours: lamps stay warm.
vec3 nightSight(vec3 color) {
    if ((frame.dimensionFlags & DIMENSION_SUN) == 0 || frame.sunDirection.y > -0.04) return color;
    // not in a cave: it looks the same by day and by night
    float night = smoothstep(-0.04, -0.22, frame.sunDirection.y) * smoothstep(0.0, 0.3, frame.cameraLight.w) * (1.0 - frame.effects.x);
    float rods = dot(color, vec3(0.033, 0.765, 0.202));  // what they see of each channel (Jensen and others, "Night Rendering", 2000)
    float light = luminance(color) / 0.035;
    float blue = color.b / max(color.r + color.g + color.b, 1e-5);  // the sky and the water are blue already
    return mix(color, rods * NIGHT_EYE.rgb, night * NIGHT_EYE.a * smoothstep(0.62, 0.38, blue) / (1.0 + light * light));
}

void main() {
    vec3 color = texture(sceneColor, uv).rgb;

    if (bloom) {
        // some of the light of bright places lands around them, as in an eye or a lens: they lose what their surroundings get. The
        // levels of the chain are added up, each twice as wide as the one before.
        vec3 around = texture(bloomTexture, uv).rgb / float(BLOOM_LEVELS);
        color += (around - brightPart(color)) * min(0.6 * frame.options.bloom_strength, 1.0);
    }

    color = applyTonemap(nightSight(color * exposureNow()) * exp2(eyeStops));  // 0 stops while eye_adaptation is off

    if (frame.options.vignette) {
        vec2 d = uv - 0.5;
        float v = 1.0 - frame.options.vignette_strength * smoothstep(0.2, 0.85, dot(d, d) * 2.0);
        color *= v;
    }

    float luma = clamp(luminance(color), 0.0, 1.0);
    if (frame.options.palette == palette_amber) {
        // warm lights; the shade is blue at night and keeps its own colours by day
        float day = broadDay();
        vec3 dark = mix(vec3(0.92, 1.03, 1.08), vec3(1.0), day), bright = mix(vec3(1.04, 1.01, 0.93), vec3(1.05, 1.0, 0.90), day);
        color *= mix(dark, bright, smoothstep(0.0, 0.75, luma));
        color = mix(vec3(luma), color, mix(1.055, 1.2, day)) + vec3(0.002, 0.005, 0.009) * ((1.0 - luma) * (1.0 - day));
    } else if (frame.options.palette == palette_coast) {
        color = mix(vec3(luma),color * vec3(0.92,1.04,1.10),0.89);
    }
    // the screen has 256 steps of each colour: half a step of noise, and a smooth sky shows no rings
    outColor = vec4(linearToSrgb(clamp(color, 0.0, 1.0)) + (gradientNoise(gl_FragCoord.xy) - 0.5) / 255.0, 1.0);
}
