# Moving an OptiFine shader pack to Lumaris

Port one effect at a time. You will need the source of a pack you are allowed to modify, a working reference scene, and an empty Lumaris pack. Keep the license with your working copy and check the redistribution terms before sharing it.

Lumaris runs old packs [as they are](LEGACY_COMPAT.md), so you do not have to port one to see it. This guide is for moving to the format of Lumaris itself: a [manifest](FORMAT.md#2-packjson) and Vulkan GLSL 460. That format knows nothing of `shaders.properties` and the old directives, and nothing is converted for you. The guide draws on a manual port of Photon v1.4. The examples below use small, independent snippets so you can follow the process with your own shaders. They are free to use, without credit ([CC0 1.0](https://creativecommons.org/publicdomain/zero/1.0/)); the pack you port keeps its own license.

## 1. Label each image by what it contains

Start with the final image. Follow its texture reads back to the last writer of each one. Repeat until you reach a game texture, a file, a constant or a previous frame. For every read, write down the writer, format, resolution, filtering, lifetime and colour space. Give each distinct result a name.

In Photon the meaning of a numbered attachment changes during a frame. A sky lookup table, an ambient-occlusion estimate and a temporal colour history each need their own lifetime. Keeping these names separate makes it possible to inspect each stage with **F8**.

| Legacy role | Lumaris equivalent | Detail to check |
|---|---|---|
| `colortexN`, `gcolor`, `gauxN` | Named `resources` and pass `inputs` | Use a different name after a slot changes meaning. |
| `DRAWBUFFERS`, `RENDERTARGETS` | Ordered `outputs` | GLSL location 0 writes the first output even when the old target number was 7. |
| Buffer flip or ping-pong | Separate input and output resources | Use `prev:name` and `"history": true` only when the read crosses a frame boundary. |
| Numbered reductions or scaled bloom rectangles | [Repeat a pass over manual mip levels](FORMAT.md#414-repeating-a-pass-and-selecting-mip-levels-v1-draft) | Bind `"src": "bloom[i]"` and `"dst": "bloom[i+1]"`. The sampler sees the selected level as LOD 0. Remove offsets into the old rectangle. |
| `colortexNClearColor`, mipmap flags | `clear` and `mipmaps` on the resource | Choose an identity value for a disabled effect, such as white for transmittance. |
| `depthtex0/1/2` | `scene_depth`, `translucent_depth`, `hand_depth` | Match the moment of capture. There is no fixed mapping by number. |
| `shadowtex*`, `shadowcolor*` | `shadow_depth`, `shadow_depth_translucent`, named colour outputs with `"size": "shadow"` | Check compare mode, cascade count and the depth convention. |
| Noise, LUTs, 3D textures | `file`, `size`, `file_layout`, input `wrap` | A raw RGB volume can be expanded into RGBA. The X axis varies fastest. |
| `texture`, `gtexture` for terrain | `terrainAtlas`, read with `terrainSampleAtlas(uv)` | The sampler filters linearly. A plain `texture()` or `textureGrad()` blurs every block near the camera. |
| `normals`, `specular` for terrain | `"atlas": "normal"` and `"atlas": "specular"` | Sample with the base atlas UVs. They are filtered linearly too, so snap the coordinates the same way for sharp texels. Decode the channels in the shader. Static first frames only. |
| Custom images and SSBOs | Compute `outputs` or explicit `storage` with access modes | Declare which passes write. The graph uses that information to place barriers. |

Start by running a fullscreen filter over `scene_color`. The [first-pack guide](GUIDE.md) provides all three files for this step, and [`starter/`](../starter) a small pack that already draws the world. Keep the GUI outside the grade. Lumaris draws it after the pack.

## 2. Assign programs to passes

| Source program | Where to move it |
|---|---|
| `shadow` and its variants | A `shadow` pass with optional programs for entities and translucent casters. |
| `gbuffers_terrain`, cutouts | A `terrain` pass using `<lumaris_terrain.glsl>`. Keep the layer's alpha cutout. |
| `gbuffers_entities`, block entities, hand | `entities` and `hand` programs of the terrain pass using `<lumaris_entity.glsl>`. |
| `gbuffers_water`, glass, transparent entities | A `translucent` pass and its subprograms. Give each its own write mask and blend settings. |
| `dh_terrain`, `dh_water` | `"far": true` in the `terrain` and `translucent` passes (`FORMAT.md` §4.19). One depth and one projection for near and far, so there is nothing to join. |
| `gbuffers_spidereyes`, `gbuffers_beaconbeam` | [`eyes` in the translucent pass, `beams` in the terrain and the translucent pass](FORMAT.md#glowing-eyes-and-beams-v1-draft). |
| `gbuffers_damagedblock` | [`cracks` in the terrain and the translucent pass](FORMAT.md#cracks-v1-draft). |
| `gbuffers_line`, for the outline of a block | [`outline` in the translucent pass](FORMAT.md#the-block-outline-v1-draft). |
| Sky and celestial bodies | A `sky` pass with `<lumaris_game.glsl>`, or read `sky_color`. Hide replaced game elements where appropriate. |
| Particles, weather and clouds | Programs of the translucent pass. Check which categories the pack takes. Kinds from `particle.properties` become [`particle_groups`](FORMAT.md#kinds-of-particles-v1-draft). |
| `prepare*`, `deferred*`, `composite*` | Named `fullscreen` or `compute` passes. Express dependencies through resources. |
| `final` | Write the display image and put its resource name in the top-level `final` field. |

Adding `terrain` changes the meaning of `scene_color`. The pack now shades the world. The game's remaining draws form a premultiplied overlay. Combine it once, after the surfaces it covers. For overlay RGB already in the same colour space as your background, the operation is `overlay.rgb + background * (1.0 - overlay.a)`. Check the [world-mode rules](FORMAT.md#43-world-mode-and-the-games-image) before moving the hand or translucent objects.

In the Photon port, a depth resolve after opaque geometry supplies ambient occlusion and deferred lighting. A second resolve after translucent drawing supplies fog and effects that should follow water. The opaque and translucent colours stay separate until the layer-combination pass. This avoids using the river bed as the surface for refraction.

## 3. Rewrite one shader interface at a time

Replace fixed-function attributes and matrices with the built-in vertex helpers and `frame`. Declarations can stay: samplers, images, `in` and `out` go [by name](FORMAT.md#names), without numbers. A header with the samplers of the whole pack can stay too, because a name the pass does not have only matters where the shader uses it. Where the old name of a buffer meant different things in different programs, keep it in the shader and say in each pass what it is:

```json
"light": { "inputs": { "colortex1": "albedo", "depthtex1": "scene_depth" }, "outputs": ["lit"] }
```

| GLSL declaration | What it gets |
|---|---|
| `#include <lumaris.glsl>` | Frame data. Use the matching geometry header for draw-specific data. |
| `uniform sampler2D colortex1;` | The input called `colortex1` in this pass. |
| `layout(location = 0) out vec4 colour;` | The first output. Without the number, the output of that name. |
| `uniform writeonly image2D result;` | The compute output or storage image of that name, with its format. |
| `layout(std430) readonly buffer Data { uint words[]; } data;` | The storage buffer called `data`. |

A compute shader declares its workgroup size. The manifest's `invocations` describes the number of **individual invocations**. Check the global ID against the extent in the shader because the last workgroup can extend past the image. In the port, atmospheric lookup tables have fixed extents and the bloom pyramid uses scaled images. Keep viewport, texture and dispatch sizes separate.

### Position and history

Lumaris world depth runs from 1 at the near plane to 0 at the far plane. Shadow depth runs the other way. Do not map a sampled depth to `2*z-1`. For an opaque world pixel with a valid depth, reconstruct its camera-relative position like this.

```glsl
vec2 stable = uv - frame.jitter.xy * frame.screenSize.zw;
vec4 view = frame.projectionMatrixInverse * vec4(stable * 2.0 - 1.0, depth, 1.0);
vec3 relative = (frame.viewMatrixInverse * vec4(view.xyz / view.w, 1.0)).xyz;
```

Handle the sky and first-person hand separately. The hand has its own projection. Use `cameraBlock` and `cameraFract` for patterns anchored to the world far from spawn. If you keep an old depth formula, convert once at a documented pass boundary and identify which convention each texture contains.

For an unjittered history buffer, sample at `uv + velocity` where `velocity` is read from `motion_vectors`. Reject out-of-bounds samples and skip history when `frame.historyValid == 0`. See [motion vectors](FORMAT.md#37-motion-vectors-v1-draft) for jittered buffers, entity limits and the hand mask. Water and shader-displaced surfaces can require their own reprojection.

## 4. Replace switches and dimension folders

| Source | Native representation |
|---|---|
| `block.properties` and `entity.properties` | `block_groups` and `entity_groups`, also as `"water": "water flowing_water"` in a file of their own. Compare generated names such as `block_foliage`. Keep a lookup table if several old material numbers map to one group. |
| A slider used in ordinary arithmetic | `dynamic: true` and `frame.options.<id>`. |
| A constant loop bound | An integer option, read as a specialization constant. |
| Conditional declarations and includes | `preprocessor: true` and the uppercase option macro, or `option_macros: true` for all options. A false boolean is undefined. |
| `#define NAME 1.0 // [0.5 1.0 2.0]` | `"name": { "values": [0.5, 1.0, 2.0], "default": 1.0 }` in `options`: only these values. If anything in between works too, `"name": [1.0, 0.5, 2.0]` is a slider: default, smallest, largest. |
| `screen`, `screen.NAME` | `main` and the other [pages](FORMAT.md#53-pages), with `[name]` for a link as before. |
| Program conditions | `enabled` and, for optional filters, `bypass`. The bypass target must be an input of that pass. |
| Profiles and language files | `profiles` and `lang/<locale>.json`. Translate `option.<id>` and `value.<id>.<value>`. |
| `world-1`, `world1` and dimension properties | Named `dimensions` groups with shader macros and pass conditions. |

For example, add the following member to the manifest.

```json
"dimensions": {
  "nether": ["minecraft:the_nether"],
  "end": ["minecraft:the_end"]
}
```

The port uses `dimension == default` for Overworld clouds and `shadow && dimension != nether` for its shadow pass, where `shadow` is a boolean option. Use `LUMARIS_DIMENSION_NETHER` and `LUMARIS_DIMENSION_END` for dimension-specific shader code. Remember that unlisted dimensions also use `default`. Check `frame.dimensionFlags` before assuming sunlight is available.

For depth of field, give the focus distance a 1 × 1 history texture and bypass the filter when disabled. If the old pack draws the world into a corner of the image to save time, leave that out: with an [`upscale` pass](FORMAT.md#418-upscaling-v1-draft) Lumaris draws the world smaller, enlarges it with FSR 3.1 or a plain stretch, and the player chooses how much. The pack's own temporal anti-aliasing stays off while FSR runs.

## 5. Move coloured light off the shadow pass

When an effect needs block data near the camera, try [world voxels](FORMAT.md#35-world-voxels-v1-draft). In the port a compute pass reads voxel material groups and emission, propagates colour into a 3D history texture and supplies it to lighting and fog. The shadow camera no longer determines which nearby emitters are available.

1. Request the volume at the top level and list `"world_voxels"` in the compute pass's `storage`. It is read-only.
2. Include `<lumaris_voxels.glsl>` and query an absolute integer block coordinate. Treat unloaded cells separately from loaded air.
3. Read the previous volume moved by the step the volume made: `worldVoxelOriginPrevious()` says where it was. Reject samples outside its old bounds.
4. Turn off shadows and check that lanterns still light the scene. Move across a chunk boundary, then teleport and watch the volume refill.

If the old pack collects sources from terrain vertices, try the [light list](FORMAT.md#light-sources).
It includes invisible light blocks and skips duplicate faces. Use [block traversal](FORMAT.md#tracing-blocks)
for line of sight. Allow for the emitting block itself when tracing to a solid light source.
A table of box sizes by material id, which some packs keep for fences, slabs and stairs, is not needed:
[`"shape": true`](FORMAT.md#block-shapes) gives the shape of every block, those of mods included.

For effects that follow a mob, [world_entities](FORMAT.md#nearby-entities) supplies an instance ID alongside
the group, even outside the view. Use the group for the material and the instance ID for tracking.
For example, put sparks above burning mobs in compute, then [draw the buffer](FORMAT.md#415-drawing-geometry-from-compute-buffers-v1-draft)
as six vertices per spark. Bind it with `"access": "read"` in the drawing pass to keep the compute writer live.

## 6. Check the port

Compare the same world, camera, time, weather, render distance and profile. Start with the first differing resource in F8. Check normals and packed material IDs before lighting, then fog, history and the final colour transform. Test the lowest profile, each dimension, underwater and a moving camera. Recheck with and without Sodium.

Use F7 to find expensive passes. Separate first-load compilation, the first few history frames and steady rendering. A visual match on one frame says little about flicker or time spent on the GPU. Keep reference images and third-party sources in your own working directory.
