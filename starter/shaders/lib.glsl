// Colours: textures and the screen hold sRGB values, light is computed in linear ones.
vec3 toLinear(vec3 c) {
    return mix(c / 12.92, pow((c + 0.055) / 1.055, vec3(2.4)), greaterThan(c, vec3(0.04045)));
}

vec3 toSrgb(vec3 c) {
    c = clamp(c, 0.0, 1.0);
    return mix(c * 12.92, 1.055 * pow(c, vec3(1.0 / 2.4)) - 0.055, greaterThan(c, vec3(0.0031308)));
}

// Where a pixel is in the world, relative to the camera.
vec3 worldPosition(vec2 screen, float depth) {
    vec4 view = frame.projectionMatrixInverse * vec4(screen * 2.0 - 1.0, depth, 1.0);
    return (frame.viewMatrixInverse * vec4(view.xyz / view.w, 1.0)).xyz;
}

// The hand is drawn with a projection of its own.
vec3 handPosition(vec2 screen, float depth) {
    vec4 view = frame.handProjectionMatrixInverse * vec4(screen * 2.0 - 1.0, depth, 1.0);
    return (frame.viewMatrixInverse * vec4(view.xyz / view.w, 1.0)).xyz;
}

// The game's fog: the edge of the loaded world fades into the sky, and being in water or lava fades everything out.
vec3 applyFog(vec3 color, vec3 position, vec3 sky) {
    float far = max(length(position.xz), abs(position.y));
    color = mix(color, sky, clamp((far - frame.fogRange.x) / max(frame.fogRange.y - frame.fogRange.x, 0.001), 0.0, 1.0));
    float thick = clamp((length(position) - frame.fogRange.z) / max(frame.fogRange.w - frame.fogRange.z, 0.001), 0.0, 1.0);
    return mix(color, toLinear(frame.fogColor.rgb), thick * frame.fogColor.a);
}
