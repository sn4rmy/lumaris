uniform sampler2DShadow shadow_depth;

// How much of the sun reaches a point: 16 lookups next to each other make a soft edge.
float sunlight(vec3 position, vec3 normal, float skyLight) {
    float texel = 2.0 * frame.shadowDistance * frame.shadowMapSize.z;  // blocks
    vec3 p = position + normal * texel * 1.5;  // a little off the surface, or it shades itself in stripes
    vec3 s = (frame.shadowProjectionMatrix * frame.shadowViewMatrix * vec4(p, 1.0)).xyz;
    vec2 at = s.xy * 0.5 + 0.5;
    float sum = 0.0;
    for (int y = 0; y < 4; y++) {
        for (int x = 0; x < 4; x++) {
            sum += texture(shadow_depth, vec3(at + (vec2(x, y) - 1.5) * frame.shadowMapSize.zw, s.z - 0.0005));
        }
    }
    // the map ends at shadow_distance: beyond it, a place that sees the whole sky is in the sun
    float edge = smoothstep(0.85, 0.98, max(abs(s.x), abs(s.y)));
    // just after joining a world the map is still filling: in a cave, without any light of the sky, there is no sun
    return mix(sum / 16.0 * smoothstep(0.0, 0.3, skyLight), smoothstep(0.8, 1.0, skyLight), edge);
}

// Light on a surface: sun or moon, sky, and lamps. The last line bends bright values towards 1 instead of cutting them off.
vec3 lightSurface(vec3 base, vec3 position, vec3 normal, vec3 light) {
    vec3 sunColor = mix(vec3(0.05, 0.07, 0.13), vec3(1.0, 0.93, 0.80), frame.dayFactor) * (1.0 - 0.8 * frame.rain);
    vec3 skyColor = mix(vec3(0.02, 0.03, 0.06), vec3(0.38, 0.48, 0.65), frame.dayFactor);
    vec3 lampColor = vec3(1.5, 0.95, 0.5);

    float facing = max(dot(normal, frame.shadowLightDirection.xyz), 0.0);
    vec3 sum = sunColor * frame.options.sun_strength * facing * sunlight(position, normal, light.y);
    sum += (skyColor * light.y * light.y + lampColor * pow(light.x, 3.0) + 0.01) * light.z;
    return 1.0 - exp(-base * sum);
}
