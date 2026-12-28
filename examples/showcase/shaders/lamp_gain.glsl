#ifndef AMBER_LAMP_GAIN_GLSL
#define AMBER_LAMP_GAIN_GLSL
// What makes light of the three channels of the lamps (lamps.glsl).

const float LAMP_POWER = 2.2;
const float LAMP_LIMIT = 0.8;  // less than the sun gives by day; many lamps together come near this, so a hall full of torches does not burn out

// How strong coloured lamplight is, as one number: 1 for LIGHT_COLOUR (violet a little more), and about 1 for that of a pane
// made as bright as they are.
const vec3 LAMP_STRENGTH = vec3(0.6, 0.556, 0.504);

float lampStrength(vec3 channels) {
    return glass_light == glass_light_off ? channels.r + channels.g + channels.b : dot(channels, LAMP_STRENGTH);
}

// What makes light of the sum of what the lamps give, in those channels.
float lampGain(vec3 sum) {
    float all_ = LAMP_POWER * lampStrength(sum);
    return all_ > 1e-4 ? LAMP_POWER * LAMP_LIMIT * (1.0 - exp(-all_ / LAMP_LIMIT)) / all_ : 0.0;
}
#endif
