#ifndef LUMARIS_WORLD_ENTITIES
#define LUMARIS_WORLD_ENTITIES
const uint ENTITY_CAMERA = 1u, ENTITY_ON_FIRE = 2u, ENTITY_GLOWING = 4u, ENTITY_PLAYER = 8u, ENTITY_ITEM = 16u, ENTITY_LIVING = 32u,
    ENTITY_IN_WATER = 64u, ENTITY_ON_GROUND = 128u, ENTITY_INVISIBLE = 256u;
struct WorldEntity {
    vec3 boundsMin;
    int id;
    vec3 boundsMax;
    uint groupId;
    vec3 velocity;
    uint flags;
    vec3 look;
    uint light;
    uint mainHand;
    uint offHand;
    float eyeHeight;
    float age;
};
// The light the entity gives (on fire, or the brightest block it holds or is), and that of each hand, 0..15.
uint entityLight(WorldEntity e) { return e.light & 15u; }
uint entityMainHandLight(WorldEntity e) { return (e.light >> 4) & 15u; }
uint entityOffHandLight(WorldEntity e) { return (e.light >> 8) & 15u; }
layout(std430) readonly buffer world_entities {
    int worldEntityCount;
    int worldEntityTotal;
    ivec2 lumarisEntityPadding;
    WorldEntity worldEntities[];
};
#endif
