#version 460
// Added to the translucent layer (its alpha stays), so the taa pass puts the embers over everything that is not in front of them.
uniform sampler2D translucent_depth;
uniform sampler2D hand_depth;
in vec2 disk;
flat in float halfLength;
flat in vec4 tint;
flat in float flying;
out vec4 light;
out vec4 mask;
void main() {
    ivec2 p = ivec2(gl_FragCoord.xy);
    if (texelFetch(hand_depth, p, 0).r > 0.0 || gl_FragCoord.z < texelFetch(translucent_depth, p, 0).r) discard;
    vec2 d = vec2(disk.x, max(abs(disk.y) - halfLength, 0.0));
    float r2 = dot(d, d);
    float glow = tint.a * (exp(-22.0 * r2) + 0.115 * exp(-5.0 * r2));
    light = vec4(tint.rgb * glow, 0.0);
    // a flying spark is somewhere else in the next frame: averaged with the earlier ones it would hardly show
    mask = vec4(flying > 0.5 && glow > 0.03 ? 1.0 : 0.0, 0.0, 0.0, 0.0);
}
