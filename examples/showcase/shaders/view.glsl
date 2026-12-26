#ifndef AMBER_VIEW_GLSL
#define AMBER_VIEW_GLSL
// From the screen into the world. Points of the screen are 0..1 and without this frame's jitter: who has a pixel takes frame.jitter off
// first. Places in the world are relative to the camera.

// What lies at a point of the screen with this depth, along the axes of the view (z towards the viewer).
vec3 viewSpaceAt(vec2 st, float depth) {
    vec4 view = frame.projectionMatrixInverse * vec4(st * 2.0 - 1.0, depth, 1.0);
    return view.xyz / max(view.w, 1e-7);
}

// The same along the axes of the world.
vec3 pointAt(vec2 st, float depth) {
    return mat3(frame.viewMatrixInverse) * viewSpaceAt(st, depth);
}

// The way through a point of the screen, not of length 1: like this it changes evenly over the screen.
vec3 wayThrough(vec2 st) {
    return mat3(frame.viewMatrixInverse) * (frame.projectionMatrixInverse * vec4(st * 2.0 - 1.0, 0.0, 1.0)).xyz;
}

vec3 viewRay(vec2 st) {
    return normalize(wayThrough(st));
}

// x and z of a place as world coordinates that repeat every 1024 blocks, precise also far from the origin.
vec2 wrappedPoint(vec3 relative) {
    return vec2(frame.cameraBlock.xz & 1023) + frame.cameraFract.xz + relative.xz;
}
#endif
