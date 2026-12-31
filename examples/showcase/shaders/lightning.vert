#version 460
#include <lumaris.glsl>
#include "shaders/random.glsl"
#include "shaders/lightning.glsl"
// Lightning: one quad per straight piece, turned towards the camera and wider than the piece by the reach of its glow. The fragment shader
// adds up the light along each piece, so neighbours meet without a seam.
layout(std430) readonly buffer strikes { Strike struck[STRIKES]; };
out vec3 place;            // relative to the camera
out vec2 across;           // in blocks: x from the line, y along it from its start
flat out float pieceLong;
flat out vec4 thick;       // reach of the bright core and of the glow around it, in blocks, and how bright each of them is
flat out float shine;
flat out vec2 ends;        // between which heights, relative to the camera, it fades into the cloud

const float KINK = 0.24;  // how far a bend goes to the side, of its length

vec2 randomPair(uint seed, int i) {
    uint state = hash(seed + 0x9e3779b9u * uint(i + 4096));
    float x = random(state);
    return 2.0 * vec2(x, random(state)) - 1.0;
}

// A jagged line `s` blocks from its start: straight from one random point to the next, long bends first and ever smaller kinks on top.
vec2 jagged(uint seed, float s, float longest, int rounds) {
    vec2 sum = vec2(0.0);
    float size = longest;
    for (int k = 0; k < rounds; k++) {
        float x = s / size;
        int i = int(floor(x));
        uint own = hash(seed + uint(k) * 7919u);
        sum += (mix(randomPair(own, i), randomPair(own, i + 1), x - float(i)) - randomPair(own, 0)) * (KINK * size);
        size *= 0.45;
    }
    return sum;
}

// The channel at height h over the ground.
vec3 channelAt(Strike s, float h, int rounds) {
    vec2 side = jagged(s.seed, h, 0.3 * s.top, rounds);
    return vec3(side.x, h, side.y);
}

struct Fork { vec3 from; vec2 way; float size; float drop; uint seed; };

vec3 forkAt(Fork f, float q) {
    vec2 side = f.way * (f.size * q) + jagged(f.seed, q * f.size, 0.35 * f.size, 5);
    return f.from + vec3(side.x, -f.drop * q, side.y);
}

Fork branchOf(Strike s, int b) {
    uint state = hash(s.seed ^ (0x51ed270bu * uint(b + 1)));
    float h = s.top * (0.16 + 0.74 * (float(b) + random(state)) / float(BRANCHES));
    float turn = 6.2831853 * random(state);
    Fork f;
    f.from = channelAt(s, h, 6);
    f.size = min(s.top * (0.10 + 0.22 * random(state)), 0.95 * h);
    f.way = vec2(cos(turn), sin(turn)) * (0.55 + 0.35 * random(state));
    f.drop = f.size * (0.45 + 0.35 * random(state));
    f.seed = state;
    return f;
}

void main() {
    const vec2 corners[] = vec2[](vec2(-1, 0), vec2(1, 0), vec2(-1, 1), vec2(-1, 1), vec2(1, 0), vec2(1, 1));
    Strike s = struck[gl_InstanceIndex / STRIKE_PARTS];
    int part = gl_InstanceIndex % STRIKE_PARTS;
    vec3 a, b;
    float light = s.shine;
    vec4 look;  // as `thick`
    if (part < CHANNEL) {
        float step_ = s.top / float(CHANNEL);
        a = channelAt(s, step_ * float(part), 6);
        b = channelAt(s, step_ * float(part + 1), 6);
        look = vec4(0.10, 0.42, 1.0, 0.10);
    } else if ((part -= CHANNEL) < GLOW) {
        float step_ = s.top / float(GLOW);
        a = channelAt(s, step_ * float(part), 4);
        b = channelAt(s, step_ * float(part + 1), 4);
        look = vec4(1.8, 7.0, 0.0, 1.0);
    } else if ((part -= GLOW) < BRANCHES * BRANCH) {
        Fork f = branchOf(s, part / BRANCH);
        float q = float(part % BRANCH) / float(BRANCH);
        a = forkAt(f, q);
        b = forkAt(f, q + 1.0 / float(BRANCH));
        float left = 1.0 - q;
        look = vec4(0.04 + 0.04 * left, 0.3, 0.6 * left, 0.04 * left);
        light = s.branches;
    } else {
        part -= BRANCHES * BRANCH;
        int t = part / TWIG;
        Fork parent = branchOf(s, t % BRANCHES);
        uint state = hash(parent.seed + 0x2545f491u * uint(t + 1));
        float at = 0.2 + 0.55 * random(state);
        float turn = (random(state) < 0.5 ? -1.0 : 1.0) * (0.5 + 0.7 * random(state));
        Fork f;
        f.from = forkAt(parent, at);
        f.size = parent.size * (0.2 + 0.25 * random(state));
        f.way = mat2(cos(turn), sin(turn), -sin(turn), cos(turn)) * parent.way;
        f.drop = f.size * (0.2 + 0.6 * random(state));
        f.seed = state;
        float q = float(part % TWIG) / float(TWIG);
        a = forkAt(f, q);
        b = forkAt(f, q + 1.0 / float(TWIG));
        float left = (1.0 - q) * (1.0 - at);
        look = vec4(0.03 + 0.03 * left, 0.25, 0.5 * left, 0.03 * left);
        light = s.branches;
    }
    a += s.at.xyz;
    b += s.at.xyz;

    // thinner than a pixel it would break into dots: as wide as one then, and paler, but not as much as it should be, or nobody sees it from afar
    float pixel = 2.0 * length(0.5 * (a + b)) / (frame.projectionMatrix[1][1] * frame.screenSize.y);
    if (look.z > 0.0 && look.x < 0.8 * pixel) {
        look.z *= sqrt(look.x / (0.8 * pixel));
        look.x = 0.8 * pixel;
    }
    look.y = max(look.y, 2.0 * look.x);

    vec3 way = b - a;
    pieceLong = max(length(way), 1e-3);
    way /= pieceLong;
    vec3 side = cross(way, 0.5 * (a + b));
    side = dot(side, side) > 1e-6 ? normalize(side) : vec3(1.0, 0.0, 0.0);
    float reach = 2.2 * look.y;
    vec2 corner = corners[gl_VertexIndex];
    across = vec2(corner.x * reach, mix(-reach, pieceLong + reach, corner.y));
    place = a + way * across.y + side * across.x;
    thick = look;
    shine = light;
    ends = s.at.y + s.top - vec2(56.0, 4.0);

    // nothing to see: all corners in one place
    gl_Position = light * (look.z + look.w) > 1e-3 ? frame.projectionMatrix * (frame.viewMatrix * vec4(place, 1.0)) : vec4(0.0, 0.0, 0.0, 1.0);
    gl_Position.xy += 2.0 * frame.jitter.xy * frame.screenSize.zw * gl_Position.w;
}
