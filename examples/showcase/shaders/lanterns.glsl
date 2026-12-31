#ifndef AMBER_LANTERNS_GLSL
#define AMBER_LANTERNS_GLSL
#include <lumaris.glsl>
#include <lumaris_voxels.glsl>
#include "shaders/entity_light.glsl"
#include "shaders/lamps.glsl"
#include "shaders/common.glsl"
// Light from torches, lanterns and soul fire, and from entities carrying light, spreading through open blocks: each cell of the
// 64-block volume around the camera takes its own emission or the light of its brightest neighbours last frame, a little weaker.
// It passes fences and carpets, but not a full block or the closed side of a slab or of stairs. One workgroup per brick glow_bricks
// listed. The whole of the passes lanterns and, with glass_light, lanterns_glass (AMBER_GLASS): there the light takes on the colour of
// stained glass it passes and gets weaker in dark glass, and glow_glass notes the same for the game's block light, which knows no glass.
layout(local_size_x = 8, local_size_y = 4, local_size_z = 4) in;
uniform sampler3D lastLight;
uniform writeonly image3D glow;
#ifdef AMBER_GLASS
uniform sampler3D lastGlass;
uniform writeonly image3D glow_glass;  // a: how bright the light would be here without glass, rgb: that times the colour of the block light
#endif
layout(std430) readonly buffer glow_list { uint brickCount; uint bricks[]; };
shared ivec4 carriers[16];  // entity lights inside this brick: cell, level + 16 * kind
shared int carried;

// The shape of the block the light comes from. A full block holds light only when it is a lamp, and then lets it out.
uint besideShape(ivec3 block) {
    uint shape = worldVoxelShape(block);
    return shape == SHAPE_WHOLE ? SHAPE_EMPTY : shape;
}

#ifdef AMBER_GLASS
// Light that came through stained glass of this colour (as in the atlas). Never brighter than it was, neither on average nor in its
// brightest channel: light that goes back and forth between panes of different colours would grow without end otherwise.
vec3 throughGlass(vec3 glass, vec3 light, bool fromGlass) {
    vec3 c = srgbToLinear(glass);
    if (glass_light == glass_light_glass_lamp) c *= light;
    float most = max(c.r, max(c.g, c.b));
    if (most <= 1e-7) return light;
    c *= min(max(light.r, max(light.g, light.b)) / most, mean3(light) / mean3(c));
    // behind another pane: something between the two colours
    return (fromGlass ? mix(light, c, 0.5) : c) * glassPasses(glass);
}
#endif

void main() {
    uint entry = bricks[gl_WorkGroupID.x];
    int b = int(entry & 0xffffu);
    ivec3 lo = ivec3(b & 7, (b >> 3) & 15, b >> 7) * ivec3(8, 4, 4);
    ivec3 p = lo + ivec3(gl_LocalInvocationID);
    if (gl_LocalInvocationIndex == 0u) carried = 0;
    barrier();
    for (int i = int(gl_LocalInvocationIndex); i < min(worldEntityCount, 64); i += 128) {
        ivec4 cell = entityLightCell(worldEntities[i]);
        if (cell.w > 0 && all(greaterThanEqual(cell.xyz, lo)) && all(lessThan(cell.xyz, lo + ivec3(8, 4, 4)))) {
            int slot = atomicAdd(carried, 1);
            if (slot < 16) carriers[slot] = cell;
        }
    }
    barrier();
    if ((entry & 0x10000u) != 0u) {
        imageStore(glow, p, vec4(0.0));
#ifdef AMBER_GLASS
        imageStore(glow_glass, p, vec4(0.0));
#endif
        return;
    }
    ivec3 block = frame.cameraBlock.xyz + p - 32;
    WorldVoxel voxel = worldVoxel(block);
    uint shape = worldVoxelShape(block);
    float power = float(voxel.emission) / 15.0;
    int id = int(voxel.groupId);
    power = max(power, blockMaterial(id).emission);
    int kind = lightKind(id);
    for (int i = 0; i < min(carried, 16); i++) {
        if (all(equal(carriers[i].xyz, p)) && float(carriers[i].w & 15) / 15.0 > power) {
            power = float(carriers[i].w & 15) / 15.0;
            kind = carriers[i].w >> 4;
        }
    }
    const vec3 TINT[4] = vec3[](vec3(1.0, 0.40, 0.095), vec3(0.12, 0.8, 1.0), vec3(0.5, 0.13, 1.0), vec3(1.0, 0.08, 0.03));
    vec3 tint = TINT[kind];
    vec3 light = tint * power * power * 2.5;
#ifdef AMBER_GLASS
    vec3 gameTint = kind == LIGHT_WARM ? TORCH_COLOUR : tint;
    vec4 gameLight = mean3(light) * vec4(gameTint / mean3(gameTint), 1.0);
#endif
    if (frame.historyValid != 0 && (voxel.flags & VOXEL_LOADED) != 0u && shape != SHAPE_WHOLE) {
        // The grid moves in whole blocks, even when a slow camera crosses a boundary.
        ivec3 q = p - ivec3(floor(frame.cameraFract.xyz - frame.cameraMotion.xyz));
        vec3 peak = vec3(0.0);
        vec3 sum = vec3(0.0);
#ifdef AMBER_GLASS
        float strongest = 0.0, together = 0.0;
        int from = 0;  // the side most of the light comes from
        vec4 colours = vec4(0.0);  // the brighter a neighbour is, the more its colour counts
#endif
        for (int i = 0; i < 6; i++) {
            ivec3 s = q + SIDE[i];
            if (all(greaterThanEqual(s, ivec3(0))) && all(lessThan(s, ivec3(64))) && !sideClosed(shape, i) && !sideClosed(besideShape(block + SIDE[i]), i ^ 1)) {
                vec3 incoming = texelFetch(lastLight, s, 0).rgb;
                peak = max(peak, incoming);
                sum += incoming;
#ifdef AMBER_GLASS
                vec4 beside = texelFetch(lastGlass, s, 0);
                colours += beside * beside.a;
                together += beside.a;
                if (beside.a > strongest) {
                    strongest = beside.a;
                    from = i;
                }
#endif
            }
        }
        vec3 passed = 0.79 * mix(peak, sum / 6.0, 0.40);
#ifdef AMBER_GLASS
        if (colours.a > 0.0) {
            vec3 colour = colours.rgb / colours.a;
            if (id == block_stained_glass) {
                vec3 glass = worldVoxelColor(block).rgb;
                bool fromGlass = int(worldVoxel(block + SIDE[from]).groupId) == block_stained_glass;
                passed = throughGlass(glass, passed, fromGlass);
                colour = throughGlass(glass, colour, fromGlass);
            }
            float bright = 0.79 * mix(strongest, together / 6.0, 0.40);
            // with what shines here itself, which passed no glass
            colour = (colour * bright + gameLight.rgb) / (bright + gameLight.a);
            bright = max(bright, gameLight.a);
            gameLight = vec4(colour * bright, bright);
        }
#endif
        light = max(light, passed);
    }
    imageStore(glow, p, vec4(light, 1.0));
#ifdef AMBER_GLASS
    imageStore(glow_glass, p, gameLight);
#endif
}
#endif
