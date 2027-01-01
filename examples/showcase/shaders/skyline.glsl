#ifndef AMBER_SKYLINE_GLSL
#define AMBER_SKYLINE_GLSL
// The edge of the far land against the sky, all around the camera (skyline.comp). A mountain beyond the chunks is not in the shadow map, and in
// the picture only while one looks at it; the skyline remembers it, so it hides a low sun from the land around the camera either way.
// The including shader has READS_NOW.

const float EDGE_SOFT = 0.02;  // how soft its shadow is: of the distance to the edge, up and down

// x: how high over this edge a ray passes that starts at `from` and the height y and goes along `way`, `rises` up for each block; in blocks for
// each block to the edge. y: how sure that is, 0 where no edge is known.
vec2 overEdge(vec4 edge, vec2 from, float y, vec2 way, float rises) {
    if (edge.z <= 0.0 || edge.x < length(from) + 24.0) return vec2(1.0, 0.0);
    float along = dot(from, way), far = sqrt(max(along * along - dot(from, from) + edge.x * edge.x, 0.0)) - along;  // where the ray is as far from the camera as the edge
    return vec2((y + rises * far - edge.y) / far, edge.z);
}

// How much of the sun or the moon the far land lets through to a point, 0..1.
float landSun(vec3 relative) {
#ifdef LUMARIS_FEATURE_FAR_TERRAIN
    if (!far_shadows) return 1.0;
    vec3 light = frame.shadowLightDirection.xyz;
    float flat_ = max(length(light.xz), 1e-3), rises = light.y / flat_;
    if (rises > airNow.edges.x) return 1.0;
    vec2 way = light.xz / flat_;
    vec2 at = relative.xz + way * max(airNow.edges.y, 1.0);  // about where the ray passes the edge
    float turn = (atan(at.y, at.x) / 6.2831853 + 0.5) * float(SKYLINE) - 0.5;
    int i = int(floor(turn));
    vec2 a = overEdge(skyline[(i + SKYLINE) % SKYLINE], relative.xz, relative.y, way, rises);
    vec2 b = overEdge(skyline[(i + 1) % SKYLINE], relative.xz, relative.y, way, rises);
    vec2 dark = (1.0 - smoothstep(-EDGE_SOFT, EDGE_SOFT, vec2(a.x, b.x))) * vec2(a.y, b.y);
    return 1.0 - mix(dark.x, dark.y, fract(turn));
#else
    return 1.0;
#endif
}
#endif
