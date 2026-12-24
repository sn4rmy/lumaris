#ifndef AMBER_RAIN_DROPS_GLSL
#define AMBER_RAIN_DROPS_GLSL
// Splashes on the ground and drops that fall from the edges of roofs and from leaves. rain_fall.comp lists the ones to draw this frame,
// the translucent pass draws a small quad for each (its `generated` program).
const int RAIN_SPLASHES = 768;
const int RAIN_DRIPS = 256;

// at: xyz relative to the camera, w a random number 0..1; look: x time since it hit the ground (0..1) or, below 0, minus the length of a
// falling drop in blocks, y size, z block light, w sky light
struct RainDrop { vec4 at; vec4 look; };
#endif
