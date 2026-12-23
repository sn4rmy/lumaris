#version 460
// Added to the translucent layer (its alpha stays), so the taa pass puts the embers over everything that is not in front of them.
uniform sampler2D translucent_depth;
uniform sampler2D hand_depth;
in vec2 disk;
flat in vec4 tint;
out vec4 light;
void main() {
    ivec2 p = ivec2(gl_FragCoord.xy);
    if (texelFetch(hand_depth, p, 0).r > 0.0 || gl_FragCoord.z < texelFetch(translucent_depth, p, 0).r) discard;
    float r2 = dot(disk, disk);
    light = vec4(tint.rgb * tint.a * (exp(-22.0 * r2) + 0.115 * exp(-5.0 * r2)), 0.0);
}
