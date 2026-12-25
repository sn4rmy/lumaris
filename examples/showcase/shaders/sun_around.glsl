// The sixteen pixels around one, as four 2x2 blocks for textureGather: where the texels of each meet, from the corner of the pixel.
const vec2 AROUND[4] = vec2[](vec2(-1.0, 1.0), vec2(1.0, 2.0), vec2(2.0, 0.0), vec2(0.0, -1.0));
