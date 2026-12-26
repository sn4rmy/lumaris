#ifndef AMBER_COMMON_GLSL
#define AMBER_COMMON_GLSL

vec3 srgbToLinear(vec3 c) {
    return mix(c / 12.92, pow((c + 0.055) / 1.055, vec3(2.4)), step(0.04045, c));
}

vec3 linearToSrgb(vec3 c) {
    c = max(c, vec3(0.0));
    return mix(c * 12.92, 1.055 * pow(c, vec3(1.0 / 2.4)) - 0.055, step(0.0031308, c));
}

const vec3 TORCH_COLOUR = vec3(1.0, 0.72, 0.45);  // of the game's block light

// The kinds of light by their colour: fire, soul fire and what leads to the End, and portals to the Nether. The first two are as
// strong as each other (LAMP_STRENGTH in lamps.glsl), violet a little stronger: it looks darker than it is.
const int LIGHT_WARM = 0, LIGHT_COOL = 1, LIGHT_VIOLET = 2;
const vec3 LIGHT_COLOUR[3] = vec3[](vec3(1.0, 0.52, 0.22), vec3(0.16, 0.72, 1.0), vec3(0.75, 0.27, 1.15));

int lightKind(int group) {
    return group == block_azure || group == block_end_portal ? LIGHT_COOL : group == block_nether_portal ? LIGHT_VIOLET : LIGHT_WARM;
}

float luminance(vec3 c) {
    return dot(c, vec3(0.2126, 0.7152, 0.0722));
}

// The game darkens faces by direction (up 1.0, down 0.5, north/south 0.8, east/west 0.6) and multiplies ambient occlusion in.
// Lighting is done by this pack, so divide the directional part back out and keep only the occlusion.
float gameFaceShade(vec3 n) {
    if (n.y > 0.5) return 1.0;
    if (n.y < -0.5) return 0.5;
    return abs(n.z) > abs(n.x) ? 0.8 : 0.6;
}

// Narkowicz 2015 fit of the ACES filmic curve
float acesCurve(float x) {
    return (x * (2.51 * x + 0.03)) / (x * (2.43 * x + 0.59) + 0.14);
}

// x >= 0 with acesCurve(x) = m, for m below the curve's limit (about 1.03)
float acesCurveInverse(float m) {
    float a = 2.51 - 2.43 * m;
    float b = 0.03 - 0.59 * m;
    return (-b + sqrt(max(b * b + 0.56 * a * m, 0.0))) / (2.0 * a);
}

// Extended Reinhard with white point w
float reinhardCurve(float x, float w) {
    return x * (1.0 + x / (w * w)) / (1.0 + x);
}

float reinhardCurveInverse(float m, float w) {
    float b = 1.0 - m;
    return (-b + sqrt(b * b + 4.0 * m / (w * w))) * (w * w) / 2.0;
}

const float ACES_SCALE = 0.6;
const float REINHARD_SCALE = 1.5;

// The vanilla scene is already display-referred (0..1), so the curves are normalised to keep white at 1 and are applied to
// luminance only, which keeps hue and saturation. The effect is an S-curve: deeper shadows, brighter highlights.
vec3 applyTonemap(vec3 color) {
    float lum = luminance(color);
    float mapped = lum;
    if (tonemap == tonemap_aces) {
        mapped = acesCurve(lum * ACES_SCALE) / acesCurve(ACES_SCALE);
    } else if (tonemap == tonemap_reinhard) {
        mapped = reinhardCurve(lum * REINHARD_SCALE, REINHARD_SCALE);
    }
    return color * (mapped / max(lum, 1e-4));
}

// The linear scene colour that the composite pass (frame.options.exposure and tonemap, without bloom and frame.options.vignette) shows as this display (sRGB)
// colour. For colours the game means for the screen, such as the fog colour: through the tonemap's toe a dark fog would turn black.
vec3 displayToScene(vec3 display) {
    vec3 color = srgbToLinear(display);
    float mapped = luminance(color);
    float lum = mapped;
    if (tonemap == tonemap_aces) {
        lum = acesCurveInverse(min(mapped, 1.0) * acesCurve(ACES_SCALE)) / ACES_SCALE;
    } else if (tonemap == tonemap_reinhard) {
        lum = reinhardCurveInverse(min(mapped, 1.0), REINHARD_SCALE) / REINHARD_SCALE;
    }
    return color * (lum / max(mapped, 1e-4)) / frame.options.exposure;
}

#endif
