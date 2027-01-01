# Moving an OptiFine shader pack to Lumaris

Lumaris runs old packs [as they are](LEGACY_COMPAT.md), so you do not have to port one to see it. This guide is for moving a pack to the format of Lumaris itself: a [manifest](FORMAT.md#2-packjson), which is the file `pack.json`, and shaders in Vulkan GLSL 460. That format knows nothing of `shaders.properties` and the old directives, and nothing is converted for you.

Port one effect at a time. You need:

- the source of a pack that you are allowed to modify
- a scene in which the old pack works, to compare with
- an empty Lumaris pack

Keep the licence of the old pack with your working copy, and check what it says about redistribution before you share anything.

The guide draws on a manual port of Photon v1.4. The examples are small and do not depend on that pack, so you can follow along with your own shaders. You can use them without credit ([CC0 1.0](https://creativecommons.org/publicdomain/zero/1.0/)). The pack you port keeps its own licence.

## 1. Label each image by what it contains

Start with the final image and work backwards:

1. Look at every texture it is made from, and find the program that wrote that texture last.
2. Do the same for that program, and go on until you reach a game texture, a file, a constant or a previous frame.
3. For every read, write down the writer, the format, the resolution, the filtering, the lifetime and the colour space.
4. Give each distinct result a name of its own.

The names matter, because a numbered image can change its meaning during a frame, and in Photon it does. A lookup table for the sky, an estimate of ambient occlusion and the colours of past frames each need their own lifetime. When each has its own name, you can look at every stage with **F8**.

| In the old pack | In Lumaris | What to check |
|---|---|---|
| `colortexN`, `gcolor`, `gauxN` | Named `resources`, and the `inputs` of passes | When a slot changes its meaning, use a different name from there on. |
| `DRAWBUFFERS`, `RENDERTARGETS` | `outputs`, in order | GLSL location 0 writes the first output, even when the old target had the number 7. |
| Buffer flip or ping-pong | Separate resources for input and output | Use `prev:name` and `"history": true` only when the shader reads what the previous frame wrote. |
| Numbered reductions, or bloom in scaled rectangles | [A pass that repeats over mip levels](FORMAT.md#414-repeating-a-pass-and-selecting-mip-levels-v1-draft) | Bind `"src": "bloom[i]"` and `"dst": "bloom[i+1]"`. The sampler sees the level you selected as LOD 0, so remove the offsets into the old rectangle. |
| `colortexNClearColor`, mipmap flags | `clear` and `mipmaps` of the resource | For an effect that is off, pick a value that changes nothing, such as white for transmittance. |
| `depthtex0/1/2` | `scene_depth`, `translucent_depth`, `hand_depth` | The numbers have no fixed counterparts. Check at which moment the old pack took the depth. |
| `shadowtex*`, `shadowcolor*` | `shadow_depth`, `shadow_depth_translucent`, and colour outputs with names and `"size": "shadow"` | Check the compare mode, the number of cascades and which way the depth runs. |
| Noise, lookup tables (LUTs), 3D textures | `file`, `size`, `file_layout`, and `wrap` of the input | A raw RGB volume can be expanded to RGBA. The X axis varies fastest. |
| `texture`, `gtexture` for terrain | `terrainAtlas`, read with `terrainSampleAtlas(uv)` | The sampler filters linearly. A plain `texture()` or `textureGrad()` blurs every block near the camera. |
| `normals`, `specular` for terrain | `"atlas": "normal"` and `"atlas": "specular"` | Sample with the UVs of the block atlas, and decode the channels in the shader. Inputs filter linearly by default. For sharp texels, set `"filter": "nearest"` or snap the coordinates as `terrainSampleAtlas` does. Maps with an animation move along with the texture. |
| Custom images and SSBOs | `outputs` of a compute pass, or `storage` with an access mode | Say which passes write. Lumaris needs to know that to place its barriers. |

Begin with a fullscreen filter over `scene_color`. The [guide to a first pack](GUIDE.md) has all three files for it, and [`starter/`](../starter) is a small pack that already draws the world. Leave the interface out of your colour grading: the game draws it after the pack.

## 2. Assign programs to passes

| Old program | Where it goes |
|---|---|
| `shadow` and its variants | A `shadow` pass. Entities and translucent casters can have programs of their own. |
| `gbuffers_terrain`, cutouts | A `terrain` pass with `<lumaris_terrain.glsl>`. Keep the alpha cutout of the layer. |
| `gbuffers_entities`, block entities, hand | The programs `entities` and `hand` of the terrain pass, with `<lumaris_entity.glsl>`. |
| `gbuffers_water`, glass, transparent entities | A `translucent` pass and its programs. Give each its own write mask and blend settings. |
| `dh_terrain`, `dh_water` | `"far": true` in the `terrain` and `translucent` passes ([§4.19](FORMAT.md#419-far-terrain-v1-draft)). Near and far land share one depth and one projection, so there is nothing to join. |
| `gbuffers_spidereyes`, `gbuffers_beaconbeam` | [`eyes` in the translucent pass, `beams` in the terrain and the translucent pass](FORMAT.md#glowing-eyes-and-beams-v1-draft). |
| `gbuffers_damagedblock` | [`cracks` in the terrain and the translucent pass](FORMAT.md#cracks-v1-draft). |
| `gbuffers_line`, for the outline of a block | [`outline` in the translucent pass](FORMAT.md#the-block-outline-v1-draft). |
| Sky, sun, moon and stars | A `sky` pass with `<lumaris_game.glsl>`, or read `sky_color`. If the pack draws its own, `hide` those of the game. |
| Particles, weather and clouds | Programs of the translucent pass. Check which of them the pack takes. Kinds from `particle.properties` become [`particle_groups`](FORMAT.md#kinds-of-particles-v1-draft). |
| `prepare*`, `deferred*`, `composite*` | `fullscreen` or `compute` passes with names. What they read and write decides the order. |
| `final` | A pass that writes the image for the screen. Put the name of that image into the top-level field `final`. |

With a `terrain` pass, `scene_color` means something else. Your pack shades the world now, and `scene_color` holds only what the game still draws over it. Its colours are premultiplied, which means already multiplied by their alpha. Combine it once, after the surfaces it covers. If its RGB is already in the same colour space as your background, the formula is `overlay.rgb + background * (1.0 - overlay.a)`. Read the [rules of world mode](FORMAT.md#43-world-mode-and-the-games-image) before you move the hand or translucent objects.

The Photon port resolves the depth twice:

- after the opaque geometry, for ambient occlusion and deferred lighting
- after the translucent drawing, for fog and for effects that should follow the water

The opaque and the translucent colours stay apart until the pass that combines the layers. Otherwise refraction would take the river bed for the surface.

## 3. Rewrite one shader interface at a time

Replace the built-in attributes and matrices of old GLSL with the vertex helpers of Lumaris and with `frame`.

Your declarations can stay. Samplers, images, `in` and `out` go [by name](FORMAT.md#names), without numbers. A header with the samplers of the whole pack can stay too, because a name that the pass does not have only matters where the shader uses it.

In some packs the same buffer name means different things in different programs. Keep the name in the shader, and say in each pass what it is:

```json
"light": { "inputs": { "colortex1": "albedo", "depthtex1": "scene_depth" }, "outputs": ["lit"] }
```

| GLSL declaration | What it gets |
|---|---|
| `#include <lumaris.glsl>` | The data of the frame. For the data of a draw, include the header for that geometry. |
| `uniform sampler2D colortex1;` | The input called `colortex1` in this pass. |
| `layout(location = 0) out vec4 colour;` | The first output. Without the number, the output of that name. |
| `uniform writeonly image2D result;` | The compute output or storage image of that name, with its format. |
| `layout(std430) readonly buffer Data { uint words[]; } data;` | The storage buffer called `data`. |

A compute shader declares the size of its workgroup. `invocations` in the manifest is the number of **individual invocations**, not of workgroups. The last workgroup can reach past the edge of the image, so compare the global ID with the size of the image in the shader.

Keep the sizes of viewport, texture and dispatch apart. In the port, for example, the lookup tables for the atmosphere have fixed sizes, while the bloom pyramid uses scaled images.

### Position and history

World depth in Lumaris runs from 1 at the near plane to 0 at the far plane. Shadow depth runs the other way. Do not map a depth you have sampled to `2*z-1`. For an opaque pixel of the world with a valid depth, this gives the position relative to the camera:

```glsl
vec2 stable = uv - frame.jitter.xy * frame.screenSize.zw;
vec4 view = frame.projectionMatrixInverse * vec4(stable * 2.0 - 1.0, depth, 1.0);
vec3 relative = (frame.viewMatrixInverse * vec4(view.xyz / view.w, 1.0)).xyz;
```

- **The sky and the hand** need separate handling. The first-person hand has a projection of its own.
- **Patterns that are fixed to the world** should use `cameraBlock` and `cameraFract`, so that they also work far from spawn.
- **An old depth formula** can stay if you convert the depth once, between two passes. Write down where you do it and which convention each texture contains.

History is what a pass reads from the previous frame. For a history image without jitter, sample at `uv + velocity`, where `velocity` comes from `motion_vectors`. Reject samples outside the image, and skip the history when `frame.historyValid == 0`. The chapter on [motion vectors](FORMAT.md#37-motion-vectors-v1-draft) covers images with jitter, the limits for entities and the mask for the hand. Water, and surfaces that your shaders move, can need a reprojection of their own.

## 4. Replace switches and dimension folders

| In the old pack | In Lumaris |
|---|---|
| `block.properties` and `entity.properties` | `block_groups` and `entity_groups`. They can also be in a file of their own, as `"water": "water flowing_water"`. Shaders compare with generated names such as `block_foliage`. If several old material numbers end up in one group, keep a lookup table. |
| A slider used in ordinary arithmetic | `dynamic: true` and `frame.options.<id>`. |
| A constant loop bound | An integer option, which the shader reads as a specialization constant. |
| Conditional declarations and includes | `preprocessor: true` and the macro with the name of the option in capitals. `option_macros: true` does it for all options that are not `dynamic`. A boolean that is false is undefined. |
| `#define NAME 1.0 // [0.5 1.0 2.0]` | `"name": { "values": [0.5, 1.0, 2.0], "default": 1.0 }` in `options`, for only these values. If anything in between works too, `"name": [1.0, 0.5, 2.0]` is a slider: default, smallest, largest. |
| `screen`, `screen.NAME` | `main` and the other [pages](FORMAT.md#53-pages), with `[name]` for a link as before. |
| Program conditions | `enabled`. For a filter that can be off, add `bypass`: it names the image that is used instead, and that has to be an input of the same pass. |
| Profiles and language files | `profiles` and `lang/<locale>.json`. Translate `option.<id>` and `value.<id>.<value>`. |
| `world-1`, `world1` and dimension properties | Named groups in `dimensions`, with macros for shaders and conditions for passes. |

For the Nether and the End, for example, add this to the manifest:

```json
"dimensions": {
  "nether": ["minecraft:the_nether"],
  "end": ["minecraft:the_end"]
}
```

In the port, the clouds of the Overworld have the condition `dimension == default`. The shadow pass has `shadow && dimension != nether`, where `shadow` is a boolean option. For shader code that belongs to one dimension, use `LUMARIS_DIMENSION_NETHER` and `LUMARIS_DIMENSION_END`. Dimensions that are not in the list are `default` too, so check `frame.dimensionFlags` before you count on sunlight.

**Depth of field.** Keep the focus distance in a history texture of 1 × 1, and bypass the filter while the effect is off.

**A smaller world to save time.** Some old packs draw the world into a corner of the image. Leave that out. With an [`upscale` pass](FORMAT.md#418-upscaling-v1-draft), Lumaris draws the world smaller and enlarges it with FSR 3.1 or a plain stretch, and the player chooses how much. Switch the pack's own temporal anti-aliasing off while FSR runs.

## 5. Move coloured light off the shadow pass

If an effect needs to know the blocks near the camera, try [world voxels](FORMAT.md#35-world-voxels-v1-draft). In the port, a compute pass reads the material groups and the emission of the voxels. It spreads the colour through a 3D history texture and hands that to lighting and fog. So it no longer depends on the shadow camera which lamps nearby give light.

1. Request the volume at the top level of the manifest, and list `"world_voxels"` in the `storage` of the compute pass. It is read-only.
2. Include `<lumaris_voxels.glsl>` and ask for a block by its absolute integer coordinate. A cell that is not loaded is something else than loaded air, so treat the two separately.
3. The volume moves along with the camera in steps, so last frame's texture has to be read moved by the same step. `worldVoxelOriginPrevious()` says where the volume was. Reject samples outside its old bounds.
4. Turn off shadows and check that lanterns still light the scene. Walk across a chunk border, then teleport, and watch the volume fill again.

Lumaris has more data that can take work off your pack:

- **Light sources.** If the old pack collects them from the vertices of the terrain, try the [light list](FORMAT.md#light-sources). It includes invisible light blocks and has no duplicates for the faces of a block. For line of sight there is [block traversal](FORMAT.md#tracing-blocks). A solid light source blocks the ray to itself, so allow for that block.
- **Shapes of blocks.** Some packs keep a table of box sizes by material ID for fences, slabs and stairs. You do not need it: [`"shape": true`](FORMAT.md#block-shapes) gives the shape of every block, those of mods included.
- **Mobs to follow.** [`world_entities`](FORMAT.md#nearby-entities) gives you an instance ID next to the group, even for mobs out of view. Use the group for the material and the instance ID for tracking.

For example, you can put sparks above burning mobs in a compute pass and then [draw the buffer](FORMAT.md#415-drawing-geometry-from-compute-buffers-v1-draft) with six vertices per spark. In the pass that draws, bind the buffer with `"access": "read"`. Otherwise Lumaris does not see that the compute pass is needed.

## 6. Check the port

Compare the old pack and the port with the same world, camera, time, weather, render distance and profile.

1. Press **F8** and start with the first resource that differs.
2. Check normals and packed material IDs before lighting. Then come fog, history and the final colour transform.
3. Test the lowest profile, each dimension, a place under water and a moving camera.
4. Check again with and without Sodium.

**F7** shows which passes are expensive. Look at three things separately: the compilation at the first load, the first few frames while the history fills, and steady rendering.

One frame that looks the same says little about flicker or about the time spent on the GPU. Keep reference images and the sources of others in a working folder of your own.
