#version 460
#include <lumaris.glsl>
#include "shaders/atmosphere.glsl"
#include "shaders/smoke.glsl"
// A puff as a ball of smoke: billows of noise eat into it, it is lighter where the sun and the lamps reach it, and it ends softly at blocks
// and at the walls around it.
uniform sampler2D depth;      // translucent_depth: the world with water and glass
uniform sampler2D handDepth;
uniform sampler3D field;      // cloud_noise
in vec2 disk;
flat in PuffLook puff;  // from smoke.vert: sunSides.w its distance along the view axis, air.a its slot and, after the point, air.a
out vec4 outColor;
out vec4 outMask;

float billows(vec3 p) {
    return dot(textureLod(field, p, 0.0).rgb, vec3(0.55, 0.3, 0.15));
}

void main() {
    float r2 = dot(disk, disk);
    if (r2 >= 1.0) discard;
    ivec2 pixel = ivec2(gl_FragCoord.xy);
    float behind = texelFetch(depth, pixel, 0).r;
    if (behind >= gl_FragCoord.z) discard;
    mat4 back = frame.projectionMatrixInverse;
    float room = -(back[2][2] * behind + back[3][2]) / max(back[2][3] * behind + back[3][3], 1e-7) - puff.sunSides.w;

    float radius = puff.at.w;
    float bulge = sqrt(1.0 - r2);
    // where on the ball, along the axes of the world
    vec3 across = mat3(frame.viewMatrixInverse) * vec3(disk, 0.0);
    vec3 n = across + frame.viewMatrixInverse[2].xyz * bulge;
    across *= radius;
    vec3 walls = smoothstep(vec3(0.0), vec3(0.15), across + puff.low.xyz) * smoothstep(vec3(0.0), vec3(0.15), puff.high.xyz - across);
    float fade = walls.x * walls.y * walls.z * smoothstep(0.0, 0.55 * radius, room);
    if (fade <= 0.0 || texelFetch(handDepth, pixel, 0).r > 0.0) discard;

    float slot = floor(puff.air.a);
    vec3 seed = fract(vec3(slot) * vec3(0.6180, 0.7549, 0.5698));
    vec3 p = seed + n * (0.10 + 0.045 * radius) + vec3(0.0, -0.018, 0.0) * puff.colour.w;
    float lump = billows(p);
    // it falls apart as it gets old
    float old = puff.lamp.w;
    float body = clamp(1.55 * mix(1.0 - r2, bulge, 0.25) - mix(2.0, 3.2, old) * (0.72 - lump) - mix(0.15, 0.3, old), 0.0, 1.0);
    float alpha = 1.0 - exp(-puff.low.w * body * body * (3.0 - 2.0 * body) * fade);
    if (alpha < 0.006) discard;

    vec3 sunWay = frame.shadowLightDirection.xyz;
    // smoke between here and the sun: more of it on the far side of the ball, and behind its billows
    float relief = clamp(0.5 + 3.0 * (lump - billows(p + 0.035 * sunWay)), 0.0, 1.0);
    vec3 light = max(puff.lamp.rgb + puff.lampSides[0].rgb * n.x + puff.lampSides[1].rgb * n.y + puff.lampSides[2].rgb * n.z, 0.0) * mix(0.75, 1.15, relief);
    float seen = clamp(puff.sun.w + dot(puff.sunSides.xyz, n), 0.0, 1.0);
    if (seen > 0.0) {
        float facing = 0.5 + 0.5 * dot(n, sunWay);
        float shade = exp(-0.9 * puff.low.w * (1.0 - facing)) * mix(0.55, 1.25, relief);
        float phase = 0.55 + 0.45 * hgPhase(dot(normalize(puff.at.xyz + across), sunWay), 0.55) * (1.0 - 0.7 * alpha);
        light += 0.5 * puff.sun.rgb * seen * shade * phase;
    }
    vec3 c = puff.colour.rgb * light;
    if (puff.high.w > 0.004) {
        // fire inside: yellow in the thick of it, a dark orange where it is thin and when it cools, and then soon gone
        float glowing = puff.high.w * smoothstep(0.1, 0.9, body * (0.35 + lump));
        c += vec3(1.0, 0.16 + 0.42 * glowing, 0.02 + 0.16 * glowing * glowing) * 12.0 * glowing * glowing * sqrt(glowing);
    }
    outColor = vec4((c * (puff.air.a - slot) / 0.999 + puff.air.rgb) * alpha, alpha);
    outMask = vec4(0.0, 0.5 * alpha, 0.0, 0.0);
}
