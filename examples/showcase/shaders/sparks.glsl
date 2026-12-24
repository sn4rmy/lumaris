#ifndef AMBER_SPARKS_GLSL
#define AMBER_SPARKS_GLSL
// Points of light the fireflies pass draws: embers (embers.comp) and flying sparks (sparks.comp).
const int EMBERS = 320;
const int SPARK_SLOTS = 2048;  // a power of two

// position: xyz relative to the camera, w radius; tint: rgb colour, a strength; streak: xyz half its length, w 1 for a flying spark
struct Spark { vec4 position; vec4 tint; vec4 streak; };
#endif
