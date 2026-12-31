#ifndef AMBER_ENTITY_LIGHT_GLSL
#define AMBER_ENTITY_LIGHT_GLSL
#include <lumaris_world_entities.glsl>
#include "shaders/common.glsl"
// Light carried by entities (world_entities): a torch or lantern in someone's hand (the player's own too), a burning mob, a torch
// dropped on the ground. Each becomes a light source in the cell of the glow volume where it is, and spreads through open blocks
// like the light of placed torches, so it does not leak through walls.

// The cell of the glow volume (0..63, the camera in cell 32) where entity `e` gives light; w: its level 1..15, plus 16 times its
// kind (lightKind). w = 0: it gives none.
ivec4 entityLightCell(WorldEntity e) {
    uint level = entityLight(e);
    if (level == 0u) return ivec4(0);
    vec3 center = (e.boundsMin + e.boundsMax) * 0.5;
    bool held = (e.flags & ENTITY_ITEM) == 0u && (e.flags & ENTITY_ON_FIRE) == 0u;
    // a held light is about at shoulder height
    vec3 at = held ? vec3(center.x, e.boundsMin.y + e.eyeHeight - 0.35, center.z) : center;
    uint group = entityMainHandLight(e) >= entityOffHandLight(e) ? e.mainHand : e.offHand;
    int kind = (e.flags & ENTITY_ON_FIRE) != 0u ? LIGHT_WARM : lightKind(int(group));
    return ivec4(ivec3(floor(at + frame.cameraFract.xyz)) + 32, int(level) + 16 * kind);
}
#endif
