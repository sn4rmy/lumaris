#ifndef AMBER_RAIN_MAP_GLSL
#define AMBER_RAIN_MAP_GLSL
// A texel of rain_tops and rain_map: x the top of the cell that stops the rain (world y), y how well water stays there (0.5 on flat ground,
// 1 in a pit, 0 beside a drop; only in rain_map), z the height of its surface in that cell (0..1), w what it is:
const float RAIN_UNKNOWN = 0.0, RAIN_FLAT = 1.0, RAIN_UNEVEN = 2.0, RAIN_LEAVES = 3.0, RAIN_WATER = 4.0, RAIN_SNOW = 5.0;
#endif
