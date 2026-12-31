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

// The kinds of light by their colour: fire, soul fire and what leads to the End, portals to the Nether, and redstone torches. The first two
// are as strong as each other (LAMP_STRENGTH in lamp_gain.glsl), violet a little stronger: it looks darker than it is. No channel over 1.2
// (LAMP_COLOURS in lamps.glsl).
const int LIGHT_WARM = 0, LIGHT_COOL = 1, LIGHT_VIOLET = 2, LIGHT_RED = 3;
const vec3 LIGHT_COLOUR[4] = vec3[](vec3(1.0, 0.54, 0.25), vec3(0.16, 0.72, 1.0), vec3(0.75, 0.27, 1.15), vec3(1.2, 0.16, 0.08));

int lightKind(int group) {
    return group == block_azure || group == block_end_portal ? LIGHT_COOL : group == block_nether_portal ? LIGHT_VIOLET
        : group == block_redstone ? LIGHT_RED : LIGHT_WARM;
}

float luminance(vec3 c) {
    return dot(c, vec3(0.2126, 0.7152, 0.0722));
}

// The part of a colour that is brighter than bloom_threshold, with a soft knee around it: what the glow around bright things is made of.
vec3 brightPart(vec3 c) {
    float brightness = max(c.r, max(c.g, c.b));
    float knee = bloom_threshold * 0.5;
    float soft = clamp(brightness - bloom_threshold + knee, 0.0, 2.0 * knee);
    soft = soft * soft / (4.0 * knee + 1e-4);
    return c * (max(soft, brightness - bloom_threshold) / max(brightness, 1e-4));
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

const float KNEE = 0.60, WHITE = 5.0, PALE = 0.25, NOON_FILL = 0.1;
const vec2 KNEE_ACES = vec2(0.4537, 1.1564), KNEE_REINHARD = vec2(0.5307, 0.9250);

// The curves run into white at a scene colour of 1, and snow in the sun is twice that. From KNEE on, in light of the screen, a softer
// shoulder takes over, as steep as the curve where they meet (KNEE_...: at which scene colour, how steep), and only reaches white at
// WHITE times the way it would have been in a straight line.
float toneCurve(float x) {
    vec2 knee = tonemap == tonemap_aces ? KNEE_ACES : KNEE_REINHARD;
    if (x > knee.x) return KNEE + (1.0 - KNEE) * reinhardCurve(min(knee.y * (x - knee.x) / (1.0 - KNEE), WHITE), WHITE);
    return tonemap == tonemap_aces ? acesCurve(x * ACES_SCALE) / acesCurve(ACES_SCALE) : reinhardCurve(x * REINHARD_SCALE, REINHARD_SCALE);
}

float toneCurveInverse(float m) {
    m = min(m, 1.0);
    vec2 knee = tonemap == tonemap_aces ? KNEE_ACES : KNEE_REINHARD;
    if (m > KNEE) return knee.x + (1.0 - KNEE) / knee.y * reinhardCurveInverse((m - KNEE) / (1.0 - KNEE), WHITE);
    return tonemap == tonemap_aces ? acesCurveInverse(m * acesCurve(ACES_SCALE)) / ACES_SCALE : reinhardCurveInverse(m, REINHARD_SCALE) / REINHARD_SCALE;
}

// An S-curve on luminance, which keeps hue and saturation: deeper shadows, brighter lights. In bright places part of it works on each
// channel by itself, as film does, so that strong light grows pale (after the tone mapping of Gran Turismo 7, SIGGRAPH 2025).
vec3 applyTonemap(vec3 color) {
    if (tonemap == tonemap_none) return color;
    float lum = luminance(color);
    vec3 c = color * (toneCurve(lum) / max(lum, 1e-4));
    vec3 film = vec3(toneCurve(color.r), toneCurve(color.g), toneCurve(color.b));
    // what is too strong for the screen in one channel is cut there: orange around a low sun and in lamps turns golden
    return mix(min(c, 1.0), film, PALE * smoothstep(0.3, 1.2, max(color.r, max(color.g, color.b))));
}

// 1 in the open by day; 0 at night, in caves and where there is no sun.
float broadDay() {
    if ((frame.dimensionFlags & DIMENSION_SUN) == 0) return 0.0;
    return smoothstep(-0.12, 0.12, frame.sunDirection.y) * smoothstep(0.0, 0.5, frame.cameraLight.w);
}

// The eye gets used to daylight, and the picture takes less of it than of a cave or of the night.
float exposureNow() {
    return frame.options.exposure * mix(1.0, 0.8, broadDay());
}

// The linear scene colour that the composite pass (frame.options.exposure and tonemap, without bloom and frame.options.vignette) shows as this display (sRGB)
// colour. For colours the game means for the screen, such as the fog colour: through the tonemap's toe a dark fog would turn black.
vec3 displayToScene(vec3 display) {
    vec3 color = srgbToLinear(display);
    float mapped = luminance(color);
    float lum = mapped;
    if (tonemap != tonemap_none) lum = toneCurveInverse(mapped);
    return color * (lum / max(mapped, 1e-4)) / exposureNow();
}

#endif
