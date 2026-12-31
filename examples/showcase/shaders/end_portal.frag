#version 460
#include <lumaris.glsl>
#include <lumaris_entity.glsl>
#include <lumaris_voxels.glsl>
#include "shaders/common.glsl"
#include "shaders/gbuffer.glsl"
#include "shaders/maps.glsl"
// The surface of portals to the End and of gateways: a window onto stars that hang behind it, each layer deeper than the last, in a
// slowly turning blue mist. It is brightest along the frame. The lighting pass lets nothing shine on it and makes it glow.

in vec3 position;

out vec4 outAlbedo;
out vec4 outNormal;
out vec4 outMaterial;
#ifdef AMBER_MAPS
out uvec2 outSurface;
#endif

const int LAYERS = 7;

mat2 turned(float angle) {
    float s = sin(angle), c = cos(angle);
    return mat2(c, s, -s, c);
}

// Soft waves folded into each other, 0..1. Slow, and without a seam between the blocks of a portal.
float mistAt(vec2 p, float t) {
    float sum = 0.0, strength = 0.5;
    for (int i = 0; i < 4; i++) {
        p += 0.7 * sin(1.3 * p.yx + vec2(t, -0.8 * t));
        sum += strength * (0.5 + 0.5 * sin(p.x + 0.6 * t) * cos(p.y - 0.4 * t));
        p = turned(0.9) * p * 1.7;
        strength *= 0.5;
    }
    return sum / 0.9375;
}

// How far it is to the nearest edge of the portal, in blocks; 1 when that is not in this block.
float toEdge(vec3 at, ivec3 a, ivec3 b) {
    ivec3 block = ivec3(floor(at));
    vec2 f = vec2(dot(at - vec3(block), vec3(a)), dot(at - vec3(block), vec3(b)));
    ivec3 cell = frame.cameraBlock.xyz + block;
    float edge = 1.0;
    for (int i = 0; i < 4; i++) {
        ivec3 way = i < 2 ? a : b;
        WorldVoxel beside = worldVoxel(cell + ((i & 1) == 0 ? -way : way));
        if ((beside.flags & VOXEL_LOADED) == 0u || int(beside.groupId) == block_end_portal) continue;
        float d = i < 2 ? f.x : f.y;
        edge = min(edge, (i & 1) == 0 ? d : 1.0 - d);
    }
    return edge;
}

void main() {
    vec3 n = normalize(cross(dFdx(position), dFdy(position)));
    vec3 size = abs(n);
    int axis = size.y > max(size.x, size.z) ? 1 : size.x > size.z ? 0 : 2;
    n = vec3(axis == 0, axis == 1, axis == 2) * (position[axis] > 0.0 ? -1.0 : 1.0);
    ivec3 a = ivec3(0), b = ivec3(0);
    a[axis == 0 ? 2 : 0] = 1;
    b[axis == 1 ? 2 : 1] = 1;

    vec3 at = position + frame.cameraFract.xyz;
    // numbers small enough for a float
    vec3 world = at + vec3(frame.cameraBlock.xyz & 4095);
    vec2 here = vec2(dot(world, vec3(a)), dot(world, vec3(b)));
    // where the view goes behind the surface, per block of depth; not endless at a flat angle
    vec3 view = normalize(position);
    vec2 way = vec2(dot(view, vec3(a)), dot(view, vec3(b))) / max(abs(dot(view, n)), 0.22);
    float footprint = length(position) / (frame.projectionMatrix[1][1] * 0.5 * frame.screenSize.y);

    float t = frame.time * 0.12;
    float mist = mistAt(1.1 * (here + 0.5 * way), t);
    float deep = mistAt(0.6 * (here + 1.8 * way) + 7.0, 0.7 * t);
    vec3 colour = mix(vec3(0.0015, 0.004, 0.026), vec3(0.006, 0.03, 0.16), deep * deep) + vec3(0.008, 0.06, 0.26) * pow(mist, 4.0);

    for (int i = 0; i < LAYERS; i++) {
        float depth = 0.35 + 0.55 * float(i);
        vec2 q = turned(1.7 * float(i) + 0.4) * (here + way * depth);
        q = q / (6.5 - 0.5 * float(i)) + vec2(0.37, 0.61) * float(i) + vec2(0.0, 0.004 * frame.time / (1.0 + 0.5 * float(i)));
        vec3 star = srgbToLinear(texture(entityTexture, q).rgb);
        // far away single stars would flicker
        float fine = 1.0 / (1.0 + 60.0 * footprint * (1.0 + depth));
        float cold = fract(0.618 * float(i));
        colour += star * mix(vec3(0.25, 0.75, 1.0), vec3(0.55, 0.6, 1.0), cold) * (2.4 * fine / (1.0 + 0.3 * float(i)));
    }

    float edge = toEdge(at - 0.01 * n, a, b);
    colour += vec3(0.025, 0.17, 0.62) * (0.55 * exp(-11.0 * edge) + 0.16 * exp(-3.5 * edge)) * (0.5 + mist);

    outAlbedo = vec4(linearToSrgb(min(colour, vec3(1.0))), packId(block_end_portal));
    outNormal = vec4(packNormal(n), SURFACE_TERRAIN);
    outMaterial = vec4(0.0, 0.0, 1.0, 0.0);
#ifdef AMBER_MAPS
    outSurface = bareSurface(n);
#endif
}
