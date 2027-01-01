# Lumaris client API (v1 draft)

With this API your mod can tell shader packs what its blocks and mobs are made of, and ask whether a pack is on.

- Compile against the Lumaris jar.
- Register while the client initialises, before the first pack loads.
- If your mod should also run without Lumaris, keep everything that refers to the API in one class. Before you load that class, ask Fabric Loader whether the mod id `lumaris` is there.
- A server needs none of these classes.

```java
import io.github.sn4rmy.lumaris.api.LumarisMaterials;
import io.github.sn4rmy.lumaris.api.LumarisMaterials.Group;
import io.github.sn4rmy.lumaris.api.LumarisMaterials.Material;
import net.minecraft.resources.Identifier;

// In the integration's client initialiser
LumarisMaterials.block(Identifier.parse("example:copper_lamp"), new Material(Group.METAL, 0.8f, 0.65f));
LumarisMaterials.entity(Identifier.parse("example:firefly"), new Material(Group.DEFAULT, 1f, 0f));
```

- Use the id under which the block or entity type is registered. An entity registration also covers block entity types with that id.
- The two numbers are emission and reflectivity, each from 0 to 1. They are hints: the pack chooses how to shade them. The game's own light does not change.
- You can repeat the same registration safely. A different material for the same id throws an exception.

## Asking whether a pack is on

`LumarisApi.packActive()` (`io.github.sn4rmy.lumaris.api.LumarisApi`) is true while a shader pack is on, which means chosen and loaded without an error. A pack that only changes the colours of the finished picture counts too.

If your mod draws a sky, clouds or fog of its own, it can step aside then. The player can turn packs on and off at any time, so ask in every frame. On OpenGL the answer is always false.

## Reading materials

This part is for pack authors. Set `"mod_materials": true` at the top level of `pack.json`, and Lumaris adds the material groups of mods after the pack's own groups.

- The first match wins. So a pack can override a registration with a block state, an id or a tag.
- Materials with equal properties share a group.
- The number of a group can differ from one load to the next, so never save it.

```glsl
LumarisMaterial m = blockMaterial(vertex.blockId);
if (m.group == MATERIAL_METAL) roughness = 1.0 - m.reflectivity;
```

For models, use `entityMaterial(vertex.entityId)`. For world voxels, use `blockMaterial(int(voxel.groupId))`.

The result has `int group`, `float emission` and `float reflectivity`. The names of the groups start with `MATERIAL_`, followed by `DEFAULT`, `METAL`, `GLASS`, `WATER`, `FOLIAGE`, `STONE` or `WOOD`. For unknown ids, for zero and for the pack's own groups you get `DEFAULT`, with both numbers zero.

## Registering a model pipeline

If your mod draws models with a `RenderPipeline` of its own, register it, and packs can draw those models too. Call `LumarisMaterials.pipeline(pipeline, LumarisMaterials.Category.CUTOUT)` once for each pipeline. Pass the concrete pipeline, not the one for order-independent transparency (OIT).

The pipeline has to fit these rules:

- Your mod submits it through the game's model feature dispatcher.
- It has the standard dynamic transforms, the model texture in `Sampler0`, normal entity UVs, overlay and lightmap.
- Its vertex format at binding 0 is `DefaultVertexFormat.ENTITY`, and it draws `QUADS`. Nothing else is accepted.
- It matches the category you choose, including phase and culling:

| Category | Phase | Cull | Alpha cutoff |
|---|---|---|---|
| SOLID | opaque | yes | 0 |
| CUTOUT | opaque | no | 0.1 |
| CUTOUT_CULL | opaque | yes | 0.1 |
| TRANSLUCENT | translucent | no | 0.1 |
| TRANSLUCENT_CULL | translucent | yes | 0.1 |

From then on, the pack's entity program for that phase draws the model. If a pack has no such program, the game draws it as before.

Some things cannot be carried over: shader logic of your own, glint, other vertex layouts, extra textures and direct command buffers.
