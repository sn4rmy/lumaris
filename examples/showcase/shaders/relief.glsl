#ifndef AMBER_RELIEF_GLSL
#define AMBER_RELIEF_GLSL
// Relief: the texels of a block are little columns, as deep as the alpha of the normal map says, and the way of the view goes from column to column
// (after Amanatides and Woo, "A Fast Voxel Traversal Algorithm", 1987). So it meets their sides too, and nothing is smeared at a flat angle.

const int RELIEF_STEPS = 40, RELIEF_SHADOW_STEPS = 16;

// One face of a block and its piece of the atlas, in texels.
struct Face {
    ivec2 first;  // the texel in its corner
    ivec2 size;
    float deep;   // how much of the depth in the map counts
};

float columnDepth(sampler2D heights, Face face, ivec2 texel) {
    // over the edge it goes on with the same texture, as the next block most likely does
    return face.deep * labDepth(texelFetch(heights, face.first + texel - face.size * ivec2(floor(vec2(texel) / vec2(face.size))), 0));
}

// at: in texels of the face. way: the view in the space of the texture, z out of the surface. Returns the texel it ends in; at becomes the point there,
// depth how deep that is, wall which side of a column was hit, or 0, 0 for its top.
ivec2 reliefHit(sampler2D heights, Face face, inout vec2 at, vec3 way, out float depth, out ivec2 wall) {
    vec2 go = way.xy / max(-way.z, 0.05) * vec2(face.size);  // texels for a block of depth
    ivec2 step_ = ivec2(mix(vec2(-1.0), vec2(1.0), greaterThan(go, vec2(0.0))));
    vec2 each = 1.0 / max(abs(go), vec2(1e-3));
    ivec2 texel = ivec2(floor(at));
    vec2 f = at - vec2(texel), next = mix(f, 1.0 - f, greaterThan(go, vec2(0.0))) * each;
    depth = 0.0;
    wall = ivec2(0);
    for (int i = 0; i < RELIEF_STEPS; i++) {
        float top = columnDepth(heights, face, texel), leaves = min(next.x, next.y);
        if (depth >= top) break;
        wall = ivec2(0);
        if (leaves >= top) {
            depth = top;
            break;
        }
        depth = leaves;
        if (next.x < next.y) {
            texel.x += step_.x;
            next.x += each.x;
            wall = ivec2(-step_.x, 0);
        } else {
            texel.y += step_.y;
            next.y += each.y;
            wall = ivec2(0, -step_.y);
        }
    }
    at += go * depth;
    return texel;
}

// Does the sun get to that point past the columns around? sun: towards it, in the space of the texture.
float reliefSun(sampler2D heights, Face face, ivec2 texel, vec2 at, float depth, vec3 sun) {
    if (depth <= 0.0 || sun.z <= 0.02) return 1.0;
    vec2 go = sun.xy / sun.z * vec2(face.size);
    ivec2 step_ = ivec2(mix(vec2(-1.0), vec2(1.0), greaterThan(go, vec2(0.0))));
    vec2 each = 1.0 / max(abs(go), vec2(1e-3));
    vec2 f = clamp(at - vec2(texel), 0.0, 1.0), next = mix(f, 1.0 - f, greaterThan(go, vec2(0.0))) * each;
    for (int i = 0; i < RELIEF_SHADOW_STEPS; i++) {
        float up = min(next.x, next.y);
        if (up >= depth) return 1.0;  // out of the relief
        if (next.x < next.y) {
            texel.x += step_.x;
            next.x += each.x;
        } else {
            texel.y += step_.y;
            next.y += each.y;
        }
        // a little deeper, or every slope of a smooth map lies in its own shadow
        if (depth - up > columnDepth(heights, face, texel) + 0.012 * face.deep) return 0.0;
    }
    return 1.0;
}
#endif
