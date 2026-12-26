# Lumaris client API (v1 draft)

Register during client initialisation, before the first pack loads. Compile against the Lumaris jar.
For an optional integration, check Fabric Loader for mod id `lumaris` before loading your integration class.
Keep all references to the API inside that class. A server needs none of these classes.

```java
import io.github.sn4rmy.lumaris.api.LumarisMaterials;
import io.github.sn4rmy.lumaris.api.LumarisMaterials.Group;
import io.github.sn4rmy.lumaris.api.LumarisMaterials.Material;
import net.minecraft.resources.Identifier;

// In the integration's client initialiser
LumarisMaterials.block(Identifier.parse("example:copper_lamp"), new Material(Group.METAL, 0.8f, 0.65f));
LumarisMaterials.entity(Identifier.parse("example:firefly"), new Material(Group.DEFAULT, 1f, 0f));
```

Use the registered block or entity type id. Entity registrations also cover block entity types with that id.
The two numbers are normalized emission and reflectivity hints in [0,1]. The pack chooses how to shade them.
They leave the game's light engine unchanged. Repeating an identical registration is safe. A different material for the same id throws.

## Asking whether a pack is on

`LumarisApi.packActive()` (`io.github.sn4rmy.lumaris.api.LumarisApi`) is true while a shader pack is loaded and draws the world. A mod
that draws a sky, clouds or fog of its own can step aside then. The player can turn packs on and off at any time, so ask in every frame.
Always false on OpenGL.

## Reading materials

Set `"mod_materials": true` at the root of pack.json. Lumaris appends material groups after the pack's own groups.
The first match wins, so a pack can override a registration with a block state, id or tag.
Materials with equal properties share a group. Never persist the numeric id across loads.

```glsl
LumarisMaterial m = blockMaterial(vertex.blockId);
if (m.group == MATERIAL_METAL) roughness = 1.0 - m.reflectivity;
```

Use `entityMaterial(vertex.entityId)` for models and `blockMaterial(int(voxel.groupId))` for world voxels.
The result has `int group`, `float emission` and `float reflectivity`. Group constants use the prefix `MATERIAL_` with
`DEFAULT`, `METAL`, `GLASS`, `WATER`, `FOLIAGE`, `STONE` or `WOOD`.
Unknown ids, zero and pack-defined groups return DEFAULT with both numbers zero.

## Registering a model pipeline

Call `LumarisMaterials.pipeline(pipeline, LumarisMaterials.Category.CUTOUT)` once with the concrete non-OIT RenderPipeline.
Use a custom pipeline submitted through the game's model feature dispatcher. Provide the standard dynamic transforms,
Sampler0 model texture, normal entity UVs, overlay and lightmap. Only DefaultVertexFormat.ENTITY at binding 0 with QUADS is accepted.
The pipeline must match the chosen category, including phase and culling.

| Category | Phase | Cull | Alpha cutoff |
|---|---|---|---|
| SOLID | opaque | yes | 0 |
| CUTOUT | opaque | no | 0.1 |
| CUTOUT_CULL | opaque | yes | 0.1 |
| TRANSLUCENT | translucent | no | 0.1 |
| TRANSLUCENT_CULL | translucent | yes | 0.1 |

Registration opts the model into the relevant entity program. Packs without that program leave it to the game.
Custom shader logic, glint, arbitrary vertex layouts, extra textures and direct command buffers cannot be transferred.
