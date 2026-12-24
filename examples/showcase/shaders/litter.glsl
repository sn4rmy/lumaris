// Vertices of what lies and flies around as part of the world: chips of blocks and falling leaves. The terrain pass draws them (litter.vert)
// and the shadow pass (litter_shadow.vert). The draw's instances are first the chips, three each, then the leaves, one each.
//
// Of a chip's six faces at most three can be seen from any one side, so an instance is a pair of faces, and the vertex shader takes
// the one that looks at the camera, or at the light in the shadow pass.
#include "shaders/leaves.glsl"
#include "shaders/chips.glsl"
layout(std430) readonly buffer leaf_list { LeafInstance leafInstances[]; };
layout(std430) readonly buffer chips { uvec4 chipHead; Chip chipSlots[]; };
layout(std430) readonly buffer chip_list { uint chipCount; uint chipIndex[]; };
out vec3 normal;
out vec2 light;
out vec2 local;         // leaf: place on it; chip: place in the block atlas
flat out vec3 colour;
flat out int blockId;   // -1: a leaf
flat out float flying;  // 1: a chip that does not lie still yet

vec3 leafVertex(LeafInstance leaf) {
    // a small rhombus turned by the leaf's yaw and tilt
    const vec2 corners[6] = vec2[](vec2(0.0, 1.0), vec2(-0.42, 0.1), vec2(0.42, 0.1), vec2(0.42, 0.1), vec2(-0.42, 0.1), vec2(0.0, -0.75));
    vec2 c = corners[gl_VertexIndex];
    float yaw = leaf.shape.x;
    float tilt = leaf.shape.y;
    vec3 across = vec3(cos(yaw), 0.0, sin(yaw));
    vec3 along = vec3(-sin(yaw) * cos(tilt), sin(tilt), cos(yaw) * cos(tilt));
    normal = normalize(cross(across, along));
    light = vec2(0.0, leaf.position.w);
    local = c;
    colour = leafColour(leaf.colour);
    blockId = -1;
    flying = 0.0;
    return leaf.position.xyz + (across * c.x + along * c.y) * leaf.shape.z;
}

vec3 chipVertex(Chip chip, int face) {
    const vec2 corners[6] = vec2[](vec2(-1, -1), vec2(1, -1), vec2(-1, 1), vec2(-1, 1), vec2(1, -1), vec2(1, 1));
    vec2 c = corners[gl_VertexIndex];
    vec3 extent = chip.extent * smoothstep(0.0, 0.6, chip.offset.w);
    vec3 axes[3] = vec3[](turned(chip.turn, vec3(1, 0, 0)), turned(chip.turn, vec3(0, 1, 0)), turned(chip.turn, vec3(0, 0, 1)));
    // chip.offset is its lowest point, whichever way it is turned
    float height = dot(abs(vec3(axes[0].y, axes[1].y, axes[2].y)), extent);
    vec3 centre = vec3(chip.block.xyz - frame.cameraBlock.xyz) + chip.offset.xyz - frame.cameraFract.xyz + vec3(0.0, height, 0.0);
    int u = (face + 1) % 3;
    int v = (face + 2) % 3;
#ifdef AMBER_SHADOW_CASTER
    vec3 towards = frame.shadowLightDirection.xyz;
#else
    vec3 towards = -centre;
#endif
    normal = axes[face] * (dot(axes[face], towards) < 0.0 ? -1.0 : 1.0);
    light = vec2(uvec2(chip.look >> 16, chip.look >> 24) & 255u) / 255.0;
    // texels as large as on the block it comes from: its piece of the atlas is a quarter of a block wide
    vec2 size = min(8.0 * vec2(chip.extent[u], chip.extent[v]), 1.0);
    local = mix(chip.uv.xy, chip.uv.zw, (0.5 + 0.5 * c) * size);
    colour = unpackUnorm4x8(uint(chip.block.w)).rgb;
    blockId = int(chip.look & 0xffffu);
    flying = 1.0 - chip.velocity.w;
    return centre + normal * extent[face] + axes[u] * (c.x * extent[u]) + axes[v] * (c.y * extent[v]);
}

void main() {
    int leafAt = gl_InstanceIndex - (block_chips ? 3 * int(chipCount) : 0);
    vec3 position = leafAt < 0 ? chipVertex(chipSlots[chipIndex[gl_InstanceIndex / 3]], gl_InstanceIndex % 3) : leafVertex(leafInstances[leafAt]);
    gl_Position = terrainClipPosition(position);
}
