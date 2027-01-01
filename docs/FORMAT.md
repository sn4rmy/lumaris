# Lumaris pack format

**Experimental.** Set `format_version` to `0`, even if your pack uses features marked as part of the v1 draft.

A Lumaris pack is a set of GLSL shaders and a file called `pack.json`. That file, the manifest, describes the textures your pack needs and the passes that run every frame. A pass is one step of making the picture, such as drawing the terrain or blurring the bloom. Packs run on the Vulkan backend only.

This page is the reference: every field and every function you can call from a shader. You do not have to read it from top to bottom.

- **New here?** Start with [your first pack](GUIDE.md), then [a pack that draws the world](GUIDE_WORLD.md). Or copy [`starter/`](../starter), which is free to use.
- **You have a pack already?** See [porting from OptiFine](PORTING.md).
- **Your pack lights the world itself?** Read these first, in this order, and look up the rest when you need it:
  1. [short forms](#21-short-forms)
  2. [world mode and the game's image](#43-world-mode-and-the-games-image)
  3. [`terrain`](#terrain) and [`shadow`](#shadow) in §4
  4. [the hand](#47-the-hand)
  5. [names in shaders](#names)
  6. [frame uniforms](#7-frame-uniforms)

[A big pack's frame](#a-big-packs-frame) shows how the passes of such a pack fit together. [Common traps](#common-traps) lists what is easy to miss.

| Task | Reference |
|---|---|
| Install and configure a pack | [Layout](#1-location-and-layout), [manifest](#2-packjson), [short forms](#21-short-forms), [options](#5-options), [translations](#52-translations), [pages](#53-pages) |
| Allocate and inspect data | [Resources](#3-resources), [images and material maps](#33-texture-files), [buffers](#34-storage-buffers), [world voxels](#35-world-voxels-v1-draft), [F8](#36-inspecting-resources) |
| Find lights, obstacles and moving objects | [Light sources](#light-sources), [block shapes](#block-shapes), [tracing blocks](#tracing-blocks), [nearby entities](#nearby-entities), [what changed in the world](#what-changed-in-the-world) |
| Tell smoke from sparks, or replace the game's particles with my own | [Kinds of particles](#kinds-of-particles-v1-draft), [new particles](#new-particles) |
| Get exact shadows and reflections on graphics cards that trace rays | [Ray tracing in hardware](#39-ray-tracing-in-hardware-v1-draft) |
| Show the land beyond the render distance | [Far terrain](#419-far-terrain-v1-draft) |
| Draw grass or particles | [Drawing geometry from compute buffers](#415-drawing-geometry-from-compute-buffers-v1-draft), [generated geometry in the world passes](#generated-geometry-in-the-world-passes) |
| Spend less GPU time | [Drawing the world smaller than the window](#418-upscaling-v1-draft), [passes that do not run every frame](#417-passes-that-do-not-run-every-frame-v1-draft), [counts from the GPU](#416-counts-from-the-gpu-v1-draft) |
| Know what an update can change | [Changes within version 1](#22-changes-within-version-1) |
| Schedule rendering | [Passes](#4-passes), [execution order](#41-execution-order), [blending](#410-what-a-program-writes-and-blending), [conditions and dimensions](#411-passes-that-depend-on-options-and-dimensions) |
| Build a bloom pyramid or run an iterative filter | [Repeating a pass and selecting mip levels](#414-repeating-a-pass-and-selecting-mip-levels-v1-draft) |
| Write Vulkan GLSL | [Shaders](#6-shaders), [declarations by name](#names), [terrain](#61-terrain-shaders), [entities](#63-entity-shaders), [game elements](#64-game-shaders), [device features](#65-gpu-features) |
| Reuse previous frames | [History](#31-history), [jitter](#42-jitter), [motion vectors](#37-motion-vectors-v1-draft), [frame uniforms](#7-frame-uniforms) |
| Diagnose a failure | [GPU limits](#32-limits-of-the-gpu), [errors](#8-errors) |

## 1. Location and layout

Packs live in `.minecraft/shaderpacks/`. A pack is one of these:

- a folder `shaderpacks/<id>/` with `pack.json` at its root
- a zip `shaderpacks/<id>.zip` with `pack.json` at the root of the archive

The name of the folder, or of the file without `.zip`, is the pack's `<id>`. Lumaris tells packs apart by it.

An extra folder around the pack is fine. GitHub's "Download ZIP" makes archives like that. If there is no `pack.json` at the root, but exactly one folder directly inside has one, Lumaris uses that folder. The pack's `<id>` is still the name of the outer folder or zip.

Amber Hour is inside the mod's jar and has the id `amber-hour`. If the player has a pack with the same id, that one is used instead.

Packs for OptiFine and Iris go into the same folder and run too. Lumaris translates them, so they need no `pack.json`, and nothing on this page concerns them ([what works](LEGACY_COMPAT.md)). A pack with a `pack.json` is always read as a Lumaris pack, whatever else is in it.

### Paths and file names

All paths inside `pack.json` and in `#include` are relative to the root of the pack and use `/`. They may not leave the pack: `..` and links that lead out of it are rejected.

These rules are for the files your pack uses. Other files in it can be called anything.

- Write the name exactly as the file has it, capital and small letters included. Windows would not mind a difference, but a zip and Linux do.
- Spaces are fine, but not at the start or the end.
- None of `< > : " | ? *`. Windows does not allow them, and a pack should work the same on every system.
- Keep to Latin letters. Some programs, Windows Explorer among them, may write others into a zip in a way nobody else can read.

### How big a pack can be

| What | At most |
|---|---|
| A text file | 4 MB |
| Files in a zip | 10000 |
| Levels of nesting in `pack.json` | 64 |
| Entries in each of `options`, `profiles`, `pages`, `resources` and `passes` | 1000 |
| Entries in the `values` of an option, and in the `inputs`, `outputs` and `storage` of a pass | 1000 |

Lumaris never reads files the pack does not use, whatever their size.

### Picking a pack

The player picks the pack in the game: **Options → Video Settings → Shader Pack** lists what is in `shaderpacks/`. With Sodium, the list is on the **Lumaris** page of its video settings. **Pack Options…** in the same place edits the options of the pack (§5).

Lumaris saves both to `config/lumaris.json`. You can edit that file by hand too:

```json
{
  "pack": "basic",
  "options": { "basic": { "bloom_strength": 0.8 } },
  "upscaling": "quality",
  "upscaler": "fsr"
}
```

- **`pack`** is the active pack. `"pack": null`, or no config file at all, means no pack: the game renders exactly as vanilla.
- **`options`** holds, for each pack, the values that differ from the defaults (§5).
- **`profiles`** is written by the options screen when the player picks a profile: `"profiles": { "amber-hour": "low" }` (§5.1). From then on, `options` has only the values that differ from that profile.
- **`upscaling`** is `off`, `quality`, `balanced`, `performance` or `ultra_performance`, and **`upscaler`** is `fsr` or `simple`. Both are the same for every pack (§4.18).

While the list of packs is open, it follows changes in the folder. Packs dropped into the window are copied there. The search field finds packs by a part of their display name or ID, in capital or small letters.

To give your pack an icon, put a square `icon.png` next to `pack.json`, up to 256 × 256 pixels and 1 MiB. The list shows it at 16 × 16 GUI units. An invalid icon is ignored.

### Keys

All of them can be changed in the game's controls, category *Lumaris*.

- **F6** reloads the config and the active pack from disk.
- **F7** shows the timings overlay.
- **F8** shows the resources of the pack (§3.6).
- *Shader packs* opens the list of packs. It has no button until the player assigns one.

The overlay on F7 shows values averaged over half a second. The GPU times come from timestamp queries.

- FPS, and the frame time on the CPU
- the GPU time of the whole frame
- the game's part: the world and the hand, and inside that its opaque terrain
- the pack's part: its world and hand slots, the pack in total and each of its passes
- what the game draws after the pack: its post effects and the GUI

Passes are listed from the slowest to the fastest. Those that do not fit on the screen share the last line, with their number and the time they take together. The time of a pass is measured from the end of the previous one, so passes that the GPU runs side by side share their time.

## 2. `pack.json`

This is a complete manifest. It expects a fragment shader at `shaders/grade.frag`. The [guide](GUIDE.md) has an example with two passes that you can run.

```json
{
  "format_version": 0,
  "name": "Colour filter",
  "resources": { "graded": "rgba8" },
  "passes": {
    "grade": { "inputs": ["scene_color"], "outputs": ["graded"] }
  },
  "final": "graded"
}
```

`pack.json` may have comments (`//` and `/* */`) and a comma after the last entry. So may the other JSON files of a pack.

| Field | Type | Required | Meaning |
|---|---|---|---|
| `format_version` | int | yes | Must be `0`. |
| `min_lumaris` | string | no | The oldest Lumaris that has everything the pack uses, like `"0.6"` or `"1.2.0"`. [More below](#fields-that-need-more-words). |
| `name` | string | yes | Display name. |
| `description` | string | no | Free text. |
| `options` | object | no | What the player can change, §5. |
| `option_macros` | bool | no | Default `false`. `true`: every option that is not `dynamic` is a macro too, as if it had `"preprocessor": true` (§5). |
| `profiles` | object | no | Presets of option values, §5.1. |
| `pages` | object | no | Pages of the options screen, §5.3. |
| `resources` | object | no | Images and storage buffers of the pack, §3. |
| `passes` | object | yes | Passes, §4. Their inputs and outputs decide the order in which they run (§4.1). |
| `final` | string | no | A resource that is copied into `scene_color` after all passes. Use it when the last pass cannot write `scene_color` directly, for example because it also reads it. |
| `jitter` | bool or string | no | Sub-pixel jitter of the world for temporal anti-aliasing, §4.2. `true`, `false` (default) or the id of a `bool` option that turns it on. |
| `world_voxels` | object | no | Half extents of the streamed world volume, §3.5. |
| `world_entities` | number or string | no | How many nearby entities to list at most: a number, an option or a calculation (§5.4). See §3.5. |
| `world_particles` | number or string | no | How many new particles to list at most each frame: a number, an option or a calculation (§5.4). See §3.5. |
| `world_changes` | int | no | How many block changes inside `world_voxels` to remember: a plain number, a power of two from 64 to 65536. See §3.5. |
| `world_rays` | object, number or string | no | How far from the camera blocks are kept for ray tracing in hardware, §3.9. |
| `mod_materials` | bool | no | Append materials registered by client mods, §3.8. |
| `block_groups` | object | no | Named groups of blocks. Terrain shaders can read the id of the group, §4.4. |
| `entity_groups` | object | no | Named groups of entity and block entity types. Entity shaders can read the id of the group, §4.6. |
| `particle_groups` | object | no | Named groups of kinds of particles. Shaders can tell them apart, and `hide` can turn them off, §4.9. |
| `item_groups` | object | no | Named groups of items. Shaders recognise by them what the player holds, §4.6. |
| `biome_groups` | object | no | Named groups of biomes. Shaders can read the share of each at the camera, §4.12. |
| `hide` | array of strings or object | no | Things the game should not draw because the pack replaces them. [The list is below](#fields-that-need-more-words). |
| `requires` | array of strings | no | Optional GPU features (§6.5) the pack cannot do without. On a GPU that lacks one, the pack is refused with a message naming it. |
| `sun_tilt` | number or string | no | Tilts the path of the sun, the moon and the stars. Degrees from -90 to 90, or an `int`/`float` option. Default 0. [More below](#fields-that-need-more-words). |
| `fog_culling` | bool | no | Default `false`. `true` lets Sodium leave out chunks that the game's fog would hide. [More below](#fields-that-need-more-words). |
| `directional_shade` | bool | no | Default `true`. `false` takes the game's fixed darkening of block sides out of `TerrainVertex.shade` (§6.1). [More below](#fields-that-need-more-words). |
| `wetness_time` | array of 2 numbers | no | Default `[60, 30]`. How many seconds the world takes to get wet and to dry. [More below](#fields-that-need-more-words). |
| `hand_light` | bool or string | no | Default `false`. `true`, or a condition (§4.11): a light in the player's hand lights the hands and what they hold, §4.7 (v1 draft). |
| `dimensions` | object | no | Named groups of dimensions that need their own passes or shaders, §4.11. |

Unknown fields are an error, so typos are caught.

### Fields that need more words

**`min_lumaris`.** An older Lumaris refuses the pack with "this pack needs Lumaris 0.6 or newer, this is 0.5: update Lumaris". Without the field, the player would get an error about something that Lumaris does not know. Set it when your pack uses something added after the version it was first written for. [The list of changes](FORMAT_CHANGES.md) says when each thing came. The field also turns on names that newer versions add to the headers, §2.2.

Lumaris checks `format_version` and `min_lumaris` before anything else. So a pack that is too new always says "update Lumaris", whatever else is new in it.

**`hide`.** Write a list, or an object with a condition (§4.11) for each thing: `"hide": { "clouds": "clouds != game", "entity_shadows": true }`. You can hide:

- `"entity_shadows"`: the round shadow under mobs
- `"clouds"`
- `"weather"`: rain and snow
- `"vignette"`: the dark corners the game puts over the picture in dark places. Its red warning at the world border stays.
- `"water_overlay"`: the water texture over the screen while the camera is under water
- `"lightning"`: lightning bolts. The flash in the sky, `frame.lightningFlash`, and the thunder stay.
- `"particle_<name>"`: the particles of a group in `particle_groups` (§4.9)

**`sun_tilt`.** With a tilt, the noon sun is not straight above, and shadows get a direction. It moves `sunDirection`, `moonDirection`, the shadow light and the sun and moon the game draws. It is like `sunPathRotation` in OptiFine, with the same sign.

**`fog_culling`.** With a terrain pass, your pack gets all chunks in view, also those the game's fog would hide (in the Nether, under water). With `true`, Sodium leaves those out, which is faster. Use it if the fog of your pack is at least as dense as the game's (`fogRange`, §7). Without Sodium nothing is left out either way.

**`directional_shade`.** By default, `TerrainVertex.shade` is the game's ambient occlusion times its fixed darkening of block sides: 0.8 north and south, 0.6 west and east, 0.5 below. With `false` it is ambient occlusion alone, for packs that light the faces themselves. Like `separateAo` of OptiFine.

The shade is baked into the chunk meshes. So the field also changes what the game still draws of the terrain, and the chunks are rebuilt when the player switches between packs that differ in it. It works only with a terrain pass.

**`wetness_time`.** Two times in seconds: how long `frame.wetness` (§7) needs to get close to `frame.rain` when it starts to rain, and when it stops. In that time it goes two thirds of the way. OptiFine and Iris have `wetnessHalflife` and `drynessHalflife` for this, but those count half of the way, in tenths of a second. Multiply them by 0.144.

### 2.1 Short forms

Sections of named things are objects. The key in front of an entry is its name, or the `id` of an option or profile. This reference often shows single entries without the section around them.

The order of the entries counts: options and profiles are shown in it, and groups are numbered in it.

Many entries have a short form:

| Entry | Short | Long |
|---|---|---|
| Option, on or off | `"bloom": true` | `"bloom": { "default": true }` |
| Option, a number with a range | `"steps": [16, 4, 64]` | `"steps": { "default": 16, "min": 4, "max": 64 }` |
| Option, a choice | `"tonemap": ["aces", "reinhard"]` | `"tonemap": { "values": ["aces", "reinhard"], "default": "aces" }` |
| Option, one of a few numbers | — | `"pixel_size": { "values": [1, 2, 3, 4, 6, 8] }` |
| Resource | `"lit": "rgba16f"` | `"lit": { "format": "rgba16f" }` |
| Resource with a scale | `"half": ["rgba16f", 0.5]` | `"half": { "format": "rgba16f", "scale": 0.5 }` |
| One mip level (§4.14) | `"src": "bloom[2]"` | `"src": { "resource": "bloom", "mip": 2 }` |
| Group of blocks, entities, particles, items or biomes | `"foliage": "#leaves short_grass vine"` | `"foliage": { "blocks": ["#minecraft:leaves", "minecraft:short_grass", "minecraft:vine"] }`; the field is `types` for entities, `particles` for particles, `items` for items and `biomes` for biomes |
| Profile | `"low": { "bloom": false }` | `"low": { "options": { "bloom": false } }` |
| Program inside a pass | `"hand": "shaders/hand.frag"` | `"hand": { "fragment": "shaders/hand.frag" }` |

- **Type of an option.** It follows from the values. A number is an `int` when none of its three values has a decimal point, else a `float`. For a float, write `[1.0, 0.0, 4.0]`.
- **Ids.** Separate them with spaces, in one string or a list of strings. An id without a namespace is the game's.
- **Type of a pass.** A pass without `type` is `compute` if it has a `compute` shader, or if there is a file `shaders/<name>.comp`. Otherwise it is `fullscreen`.
- **Shaders of a pass.** A pass without any shader path uses `shaders/<name>.frag`, and `shaders/<name>.vert` if there is one, or `shaders/<name>.comp`.
- **Sections in files of their own.** `options`, `profiles`, `pages`, `block_groups`, `entity_groups`, `particle_groups`, `item_groups` and `biome_groups` may be the path of a JSON file in the pack that holds the section: `"options": "options.json"`. Errors name that file and its line.

### 2.2 Changes within version 1

`format_version` counts changes that break packs. The rules below start when version 1 is frozen. Until then the format may still change, and [the list of changes](FORMAT_CHANGES.md) says how.

A pack that follows this reference keeps working with every later Lumaris that reads version 1:

- Fields, names, defaults, units, value ranges, image formats and the conventions for coordinates and depth keep their meaning.
- New things are optional. A pack that does not use a new field gets what it got before.
- A change that cannot keep to this gets a new `format_version`. Lumaris then still reads version 1, or says that the pack needs an update.

New versions add names, and your pack may already use one of them for something of its own. This is what happens then:

| What is new | If your pack has the name already |
|---|---|
| A built-in resource, a word in conditions or calculations | Your pack keeps its own resource or option and does not see the new thing. Only the names built in today are refused (§3). |
| A member of `frame`, `feature`, `terrain` or a struct | They cannot clash. The new member is only reached through its owner, as in `frame.time`. |
| A function, variable, constant, type or macro in a header of today | They cannot clash either. The new name starts with `lumaris`, or only packs see it whose `min_lumaris` is at least the version that added it. |
| A header | Your pack sees it only after including it. Its file name starts with `lumaris`. |

Your pack has to do two things in return:

- Keep off names that start with `lumaris`, in capitals or not: they belong to Lumaris. `pack.json` refuses them for options, resources and names in shaders, and `#include` refuses them for paths. Keep them out of your functions and macros too.
- Include the headers instead of copying them. Members can move inside the frame block and the world buffers, and the headers move along.

These things may change at any time:

- the game's own picture and models, which follow Minecraft
- speed
- messages, logs and the F7 and F8 screens
- what this reference forbids or does not mention: a mistake that happens to work today can become an error

## 3. Resources

A resource is an image or a buffer that belongs to your pack. Passes write it, and other passes read it.

```json
"bloom_0": { "format": "rgba16f", "scale": 0.5, "clear": true, "history": false }
```

The name matches `[a-z][a-z0-9_]*` and must not be that of a built-in resource.

| Field | Type | Default | Meaning |
|---|---|---|---|
| `format` | string | — | One of the [formats](#formats) below. |
| `scale` | number or string | `1.0` | Size relative to the screen, `0 < scale ≤ 4`. [More below](#size-of-an-image). |
| `size` | array or string | — | A size that does not follow the screen, instead of `scale`. [More below](#size-of-an-image). |
| `clear` | bool or array | `false` | Clear the image at the start of every frame. [More below](#clearing). |
| `history` | bool | `false` | Keep the contents of the previous frame. Passes read them as `prev:<name>` (§3.1). |
| `file` | string | — | Load the resource from a texture file of the pack (§3.3). Such a resource is read-only. |
| `atlas` | string | — | The material maps of all blocks, `"normal"` or `"specular"` (§3.3). Read-only. The only other field it can have is `mipmaps`. |
| `file_layout` | string | — | For a raw `file` without alpha: `rgb8`, `rgb16f` or `rgb32f` (§3.3). |
| `buffer` | number or string | — | Makes the entry a storage buffer of this many bytes instead of an image (§3.4). |
| `mipmaps` | bool or string | `false` | `true`, or `"manual"` if your pack fills the levels itself. [More below](#mipmaps). |

#### Size of an image

**`scale`.** Width and height are `max(1, floor(screen * scale))`. With upscaling, "screen" is the size the world is drawn at, or the size of the window after the upscale pass (§4.18). When the window changes its size, the resources are created anew.

Instead of a number you can give the id of an `int` or `float` option, or a calculation with options (§5.4): `"cloud_scale"`, `"1 / pixel_size"`. The result is clamped to 0.01–4.

**`size`.** There are three forms:

- `[width, height]` is a fixed 2D size, for lookup tables or a small image for auto exposure.
- `[width, height, depth]` is a **3D** resource, for volumes such as voxels, light propagation or fog. Shaders read it as `sampler3D`. Only compute passes write it, as `image3D`.
- `"shadow"` is the size of the shadow map (§4, `shadow`, "Shadow colour"): `resolution`², and a 2D **array** with one layer per cascade when the shadow pass has `cascades`.

Each number in the first two is from 1 to 16384. The id of an `int` option (§5) or a calculation (§5.4) works too.

An image with the size `"shadow"` has some limits:

- Only the shadow pass and compute passes write it. Fullscreen passes can too, but only when the shadow pass has no `cascades`, because a fullscreen pass draws one layer.
- It cannot have `clear`, `history` or `mipmaps`.
- The pack needs a shadow pass. The `enabled` of that pass may turn it off.

#### Clearing

`"clear": true` sets everything to zero. To clear to another value, give one per channel: `[r, g, b, a]`. Channels you leave out are 0, and alpha is 1 for float formats.

Integer formats take whole numbers that fit into their channels: 0 to 255 for `rgba8ui`, 0 to 4294967295 for `r32ui`, -2147483648 to 2147483647 for `r32i`. Anything else is an error.

#### Mipmaps

With `true`, the image gets the full chain of levels. Lumaris makes the smaller ones from level 0 by linear filtering when they are needed. This does not work for integer formats.

With `"manual"`, your pack fills the levels itself (§4.14).

Either way, shaders can sample the chain with `textureLod`, or with `texture` and derivatives.

#### Formats

| `format` | Vulkan format | Values in shaders | GLSL image qualifier |
|---|---|---|---|
| `rgba8` | `R8G8B8A8_UNORM` | float, 0 to 1 | `rgba8` |
| `rgba16f` | `R16G16B16A16_SFLOAT` | float | `rgba16f` |
| `rgba32f` | `R32G32B32A32_SFLOAT` | float | `rgba32f` |
| `r32f` | `R32_SFLOAT` | float | `r32f` |
| `rg32f` | `R32G32_SFLOAT` | float | `rg32f` |
| `r16f` | `R16_SFLOAT` | float | `r16f` |
| `rg16f` | `R16G16_SFLOAT` | float | `rg16f` |
| `r11g11b10f` | `B10G11R11_UFLOAT_PACK32` | float, no sign, no alpha | `r11f_g11f_b10f` |
| `r8` | `R8_UNORM` | float, 0 to 1 | `r8` |
| `rg8` | `R8G8_UNORM` | float, 0 to 1 | `rg8` |
| `rgb10a2` | `A2B10G10R10_UNORM_PACK32` | float, 0 to 1 | `rgb10_a2` |
| `r16` | `R16_UNORM` | float, 0 to 1 | `r16` |
| `rg16` | `R16G16_UNORM` | float, 0 to 1 | `rg16` |
| `rgba16` | `R16G16B16A16_UNORM` | float, 0 to 1 | `rgba16` |
| `r8ui` | `R8_UINT` | uint | `r8ui` |
| `r16ui` | `R16_UINT` | uint | `r16ui` |
| `r32ui` | `R32_UINT` | uint | `r32ui` |
| `rg32ui` | `R32G32_UINT` | uint | `rg32ui` |
| `rgba8ui` | `R8G8B8A8_UINT` | uint | `rgba8ui` |
| `rgba16ui` | `R16G16B16A16_UINT` | uint | `rgba16ui` |
| `rgba32ui` | `R32G32B32A32_UINT` | uint | `rgba32ui` |
| `r32i` | `R32_SINT` | int | `r32i` |
| `rgba32i` | `R32G32B32A32_SINT` | int | `rgba32i` |

Any pass can read any of these formats, and fullscreen, terrain and compute passes can write them.

Compute passes write through storage images. Declare them by name, for example `uniform writeonly image2D lit;` (§6), and Lumaris takes the qualifier from the resource. Only a shader that gives `set` and `binding` itself has to write the qualifier from the table: `layout(set = 2, binding = 0, r11f_g11f_b10f)`. Any pass can also read and write images that it binds as `storage` (§4).

Image atomics (`imageAtomicAdd` and the like) work on `r32ui` and `r32i`.

Integer formats (`...ui`, `...i`) have rules of their own:

- **Reading.** Use `usampler2D` or `isampler2D`, with `texelFetch` or `texture`. The filtering is always nearest, because GPUs do not filter integers.
- **Writing.** Use `uimage2D` or `iimage2D`, or fragment outputs of type `uint`/`uvec*` or `int`/`ivec*`.
- **Blending.** They are never blended. A program of a translucent or sky pass that writes one needs `"blend": { "<output>": "off" }` (§4.10).
- **Clearing.** `"clear": true` sets them to 0. Other values have to be whole numbers in the range of the format, see [clearing](#clearing).
- They cannot be `final`.

#### Formats the GPU cannot use

Not every GPU supports every format for everything. Vulkan guarantees this much:

- **Sampling, rendering and compute writes:** `rgba8`, `rgba16f`, `rgba32f`, `r32f`, `rg32f`, `r32ui`, `rg32ui`, `rgba8ui`, `rgba16ui`, `rgba32ui`, `r32i` and `rgba32i`
- **Blending and linear filtering as well:** `rgba8` and `rgba16f`

Lumaris looks at what your pack does with a resource: sampling, rendering, blending in the translucent pass, compute writes, or the copy of `final` to the screen. If the GPU cannot use the format for that, Lumaris takes another one with at least the same channels and precision, and says so in the log:

| Format | Substitutes, in order |
|---|---|
| `r8`, `rg8` | `rgba8` |
| `r16`, `rg16` | `rgba16`, `rgba32f` |
| `rgba16` | `rgba32f` |
| `r16f` | `r32f`, `rgba16f` |
| `rg16f`, `r11g11b10f`, `rgb10a2` | `rgba16f` |
| `r32f`, `rg32f` | `rgba32f`, `rgba16f` (32-bit floats may lack blending) |
| `rgba32f` | `rgba16f` |
| `r8ui`, `r16ui` | `r32ui` |
| `rgba8ui` | `rgba16ui`, `rgba32ui` |
| `rgba16ui`, `rg32ui` | `rgba32ui` |

Your shaders stay as they are. They keep declaring the format of the pack, and Lumaris changes the qualifiers of storage images for them. Do not read channels that the declared format does not have, such as the alpha of `r11g11b10f`: in the substitute they hold undefined values.

Some GPUs cannot filter 32-bit floats linearly. Such a resource is read with nearest filtering, and the log says that too. If no substitute works either, the pack does not load, and the message names the resource and the use.

### Built-in resources

These are always there, or appear when your pack has the pass that fills them. The notes after the table say more about each.

| Name | Contents | Format | Read | Write |
|---|---|---|---|---|
| `scene_color` | The game's image: the world and the hand | `rgba8`, sRGB-encoded | yes | fullscreen passes only, and only if the pass does not also read it |
| `scene_depth` | Depth of the world and the hand | `D32_FLOAT`, reverse-Z | yes | no |
| `sky_color` | The game's sky alone | `rgba8`, sRGB-encoded | yes | no |
| `game_lightmap` | The game's lightmap, 16×16 | `rgba8` | yes | no |
| `hand_depth` | Depth of the first-person hand and held items alone | `D32_FLOAT`, reverse-Z | yes | no |
| `motion_vectors` | Previous minus current UV at full resolution, without jitter (§3.7) | RG16F | post only | fullscreen passes, to add the motion of what the pack moves itself |
| `shadow_depth` | The shadow map | `D32_FLOAT`, **not** reverse-Z | yes | shadow pass only |
| `shadow_depth_translucent` | The translucent layer in the shadow map: glass, water | like `shadow_depth` | yes | shadow pass only |
| `translucent_depth` | Depth after the translucent pass (§4.8) | `D32_FLOAT`, reverse-Z | yes | translucent pass only |

**Reverse-Z** means 1.0 at the near plane and 0.0 at the far plane and the sky. All depths here are always sampled with nearest filtering. The two of the shadow map can also be read through a comparison sampler, with `"compare": true`.

**`scene_color`.** The values are sRGB-encoded in a UNORM texture. Sampling gives you the sRGB value, and you decode it yourself. The outlines of glowing entities, the game's post effects and the GUI come later, on top of what your pack leaves here (§4.1).

**In world mode (§4.3), `scene_color` holds only what the game drew on top of the pack's terrain, premultiplied, with its coverage in alpha.**

**`scene_depth`.** Where the hand is, it holds the depth of the hand. That depth is in the projection of the hand (see `hand_depth`) and does not give a world position.

In world mode, the opaque terrain in it is the one that the pack's terrain pass drew. When the translucent pass draws translucent models (§4.8), it also holds their mostly opaque pixels (alpha ≥ 0.5). That way, what the game draws later (the block outline, particles, name tags) is hidden behind a player, as in vanilla.

**`sky_color`.** Sky colour, sunrise glow, sun, moon, stars and the end sky, with `a` = 1. Where the game draws no sky, it is the fog colour: in lava or powder snow, with blindness, in thick fog. Lumaris draws it only when a pass reads it.

**`game_lightmap`.** The colours of light in this dimension at this moment, with night vision and the Darkness effect. Block light grows with `x`, sky light with `y`. So `texelFetch(gameLightmap, ivec2(0, 15), 0)` is the light of the open sky. World programs have it anyway, as `terrainLightmap` and so on (§6.1–§6.4).

**`hand_depth`.** It is **0 where there is no hand**, so you can use it as a mask: `texelFetch(handDepth, pixel, 0).r > 0.0`. The values are in the projection of the hand (`frame.handProjectionMatrix`), which has a field of view of its own. You cannot compare them with world depth. With a hand program (§4.7), the depth has both what your pack drew and what the game still draws of the hand.

**`shadow_depth`.** A square image that the shadow pass of your pack writes (§4, `shadow`). It has everything that blocks the light, without the translucent layer. 0.0 is nearest to the light, and it is cleared to 1.0. It exists only when the pack has a shadow pass.

**`shadow_depth_translucent`.** The nearest surface of the translucent layer alone, drawn by the `translucent` program of the shadow pass. It is 1.0 where there is none. Format, size and layers are those of `shadow_depth`. It exists when the shadow pass lists it in its `outputs`.

**`translucent_depth`.** `scene_depth` plus the nearest translucent surface your pack drew: water, glass, translucent models. It exists only when the translucent pass lists it in its `outputs`.

### 3.1 History

A resource with `history: true` has two images that swap roles every frame (ping-pong). The pass of this frame writes one. `prev:<name>` reads the other, which holds what was written last frame. Nothing is copied. This works for resources of any size, 3D ones included.

- **Write every pixel.** Pixels that the pass skips keep the contents from **two** frames ago, unless `clear` is set.
- **Sometimes there is no history.** On the first frame after the pack loads, the window is resized or the game recreates its render target, `prev:<name>` is zero and `frame.historyValid` is `0` (§7). Temporal effects should then use the current frame only.
- **Some pass has to write it.** `prev:<name>` needs a pass that writes `<name>`. Reading `prev:` has no influence on the order of passes (§4.1).

### 3.2 Limits of the GPU

When a pack loads, Lumaris compares it with the limits of the player's GPU. If the pack goes over one, it is refused with a message.

"Every GPU" is what Vulkan guarantees. If you stay within it, your pack loads everywhere.

| What | Every GPU | Usual on a desktop GPU |
|---|---|---|
| Colour outputs of a pass | 4 | 8 |
| `inputs` of a fullscreen or compute pass | 16 | far more (macOS: 16) |
| `inputs` of a terrain, shadow, translucent or sky pass | 13 | far more (macOS: 13) |
| `outputs` of a compute pass, together with its storage images | 4 | 8 or more |
| Storage images of a pass (`storage`) | 4 | far more |
| Storage buffers of a pass (`storage`) | 4 | far more |
| Bytes of a storage buffer | 128 MB | 1 GB or more (the most a pack can declare is 1 GB) |
| Width and height of a resource, in pixels (mind `scale` above 1) | 4096 | 16384 |
| Width, height and depth of a 3D resource | 256 | 2048 |
| Invocations in a compute workgroup (`local_size_x * local_size_y`) | 128 | 1024 |
| `local_size_x`, `local_size_y` | 128 | 1024 |
| `shared` variables of a compute shader | 16 KB | 32 KB |
| Locations from the vertex to the fragment shader | 16 | 31 |

If a pass needs more than 16 inputs, read some of them as storage images, which count separately. This suits images that the shader reads at whole pixels, without filtering: use `imageLoad` in place of `texelFetch`. In the pass, write `"storage": [{ "resource": "lamp_light", "access": "read" }]`. In the shader, declare it as `uniform readonly image2D lamp_light;`.

### 3.3 Texture files

A resource with `file` holds the contents of a file of the pack: noise, a lookup table, a precomputed volume. Lumaris loads it once, when the pack loads. No pass writes it, and it has no `scale`, `clear` or `history`.

```json
"noise": { "file": "textures/noise.png" },
"blue_noise": { "file": "textures/blue.png", "format": "r8" },
"worley": { "file": "textures/worley.dat", "format": "r8", "size": [64, 64, 64] },
"scattering": { "file": "textures/scattering.dat", "format": "rgba16f", "file_layout": "rgb16f", "size": [32, 64, 32] }
```

**PNG** (`.png`). The image has the size of the file. `format` is `rgba8` (default), `rg8` or `r8`; the last two keep the first channels. Values are loaded as stored, without sRGB decoding. A colour texture is sRGB-encoded, so decode it in the shader.

**Raw texels** (any other name). `format` and `size` are required. `size` is `[width, height]`, or `[width, height, depth]` for a 3D texture, as numbers. This is what the file has to look like:

- It has no header, and its size must match exactly.
- `x` runs fastest, then `y`, then `z`. The first texel is at texture coordinate 0. In a PNG it is the same: its top row is `v` = 0.
- Each texel has the layout of `format`, with little-endian numbers. `r11g11b10f` is packed in 32 bits, as Vulkan's `B10G11R11_UFLOAT_PACK32`.
- GPUs rarely support formats with three channels. For a file without alpha, set `file_layout`: `rgb8` is read into `rgba8`, `rgb16f` into `rgba16f` and `rgb32f` into `rgba32f`, with alpha 1.

For both kinds:

- `"mipmaps": true` builds the mip chain once after loading.
- Inputs read the texture like any resource. `"wrap": "repeat"` tiles noise.
- A file may be up to 256 MB.
- The GPU must support the format for sampling. There is no substitute here, because the texels in the file are in that format. [§3](#formats-the-gpu-cannot-use) lists the formats that every GPU samples.

**Material maps from resource packs (v1 draft).** Many resource packs bring normal and specular maps: the files `<name>_n.png` and `<name>_s.png` next to a texture, nearly always in the LabPBR format. Lumaris collects those of all blocks in two read-only RGBA8 textures. Use the UV coordinates of the block atlas for them, and `"filter": "nearest"`:

```json
"surface_n": { "atlas": "normal" },
"surface_s": { "atlas": "specular" }
```

```json
"gbuffer": {
  "type": "terrain", "fragment": "shaders/gbuffer.frag", "outputs": ["gbuffer_albedo"],
  "inputs": { "normals": { "resource": "surface_n", "filter": "nearest", "enabled": "feature.normal_maps" } }
}
```

- **Does the player have maps at all?** `feature.normal_maps` and `feature.specular_maps` say so in conditions (§4.11), in `needs` (§5) and as macros (`LUMARIS_FEATURE_NORMAL_MAPS`). With them, your pack does the extra work only for players who see something of it. When the player changes resource packs, the pack is loaded again.
- **What the numbers mean.** `<lumaris_labpbr.glsl>` (§6.6) decodes them. Level 0 has the channels as they are stored, so you can decode other formats too.
- **Mip levels.** The maps have as many as the block atlas. Lumaris makes them sprite by sprite, by the rules of LabPBR:
  - metals and other materials, porosity and scattering are never mixed
  - 255 in the alpha of a specular map (no glow) counts as 0
  - bumps that get lost in a smaller copy make it rougher, so distant metal does not glitter
- **Size and animation.** A map of another size than its texture is made to fit. Maps with an animation move along with the texture.
- **Blocks without a map** have (128, 128, 255, 255) for normals and zeros for specular. If no block has one, the whole image is a single texel, so sample with normalized UVs.
- **Large atlases.** An atlas above 256 MiB is stored at half its size.
- **Loading.** The files are read in the background when the pack loads. For a few frames, everything has the values without maps.

Mobs, items, armour and other models have maps of their own textures: `entityNormalMap` and `entitySpecularMap`, §6.3.

### 3.4 Storage buffers

A resource with `buffer` is a block of memory that passes read and write freely through `storage` (§4). Use it for counters, lists, histograms, or data that a compute pass prepares for later passes.

```json
"histogram": { "buffer": 1024, "clear": true },
"lights": { "buffer": "light_buffer_bytes" },
"visible_pixels": { "buffer": "4 * screen_width * screen_height" }
```

| Field | Meaning |
|---|---|
| `buffer` | Size in bytes, from 4 to 1 GB, rounded up to a multiple of 4. The id of an `int` option (§5) or a calculation (§5.4) works too. With `screen_width` and the like (§5.4), the buffer follows the size of the picture. |
| `clear` | `true`: filled with zeros at the start of every frame. Otherwise the contents stay from frame to frame. |

Like history (§3.1), buffers start as zeros when the pack loads and when the window changes its size.

Shaders declare them as `buffer` blocks with the `std430` layout, which is the default for storage blocks. The last member may be an array without a size. It takes the rest of the buffer, and `list.length()` says how long it is.

Lumaris checks that the fixed part of the block fits into the buffer. A buffer that follows the size of the picture is made large enough for it instead.

### 3.5 World voxels (v1 draft)

World voxels tell your shaders which blocks are around the camera, whether they are on the screen or not. Every block of the volume is one voxel.

Add `"world_voxels": {"radius": [64, 32, 64]}` at the top level, and list `"world_voxels"` in the `storage` of a pass. It is read-only and keeps its name. If no pass reads it, it costs neither memory nor uploads.

`radius` is how far the volume reaches from its centre along X, Y and Z: half its size, in blocks. The example gives 128 × 64 × 128 blocks, about 4 MiB. The centre follows the camera, rounded to the nearest section boundary.

Plain numbers in `radius` must be multiples of 16 from 16 to 128. `radius`, `lights` (or its `limit`) and `min_emission` also take options and calculations (§5.4), so a quality setting can change them: `"radius": ["light_range", "light_range / 2", "light_range"]`. What an option gives for `radius` is rounded to the nearest multiple of 16.

```glsl
#include <lumaris_voxels.glsl>
// Absolute integer block coordinates. The block below the camera, for example:
WorldVoxel v = worldVoxel(frame.cameraBlock.xyz - ivec3(0, 1, 0));
```

All fields of a voxel are uint:

- `groupId` is the block group, the same as for terrain (§4.4).
- `blockLight`, `skyLight` and `emission` are 0–15.
- `flags` has these bits:

| Flag | Meaning |
|---|---|
| `VOXEL_LOADED` | The voxel is loaded. |
| `VOXEL_BLOCK` | Not air. |
| `VOXEL_OCCLUDER` | Can block light. |
| `VOXEL_FLUID` | A fluid, or a waterlogged block. |
| `VOXEL_TRANSLUCENT` | Light shines through and may take the block's colour: stained glass, ice, slime, honey, nether portals. Not fluids, not plain glass, and not tinted glass, which stops light. |

Outside the volume, in columns that are not loaded and in sections that still wait for their turn, everything is zero. Lumaris never loads chunks for the pack.

`worldVoxelOrigin()` is the lowest block of the volume, and `worldVoxelSize()` is its size in blocks.

The volume fills section by section, nearest first, up to eight per frame. After a teleport it takes some time.

**History of a volume.** Some effects keep a 3D texture with `history` (§3.1) that has a texel per block, such as light that spreads from block to block. The volume moves in steps of 16 blocks, so the old texture has to be read moved by the same step. `worldVoxelOriginPrevious()` is where the volume was in the last frame:

```glsl
ivec3 cell = ivec3(gl_GlobalInvocationID);                                       // a texel is a block of the volume
ivec3 block = worldVoxelOrigin() + cell;
ivec3 old = block - worldVoxelOriginPrevious();                                  // the same block in last frame's texture
bool known = frame.historyValid != 0 && all(greaterThanEqual(old, ivec3(0))) && all(lessThan(old, worldVoxelSize()));
vec3 before = known ? texelFetch(prev_light, old, 0).rgb : vec3(0.0);            // "prev:light"
```

In the first frame of a world, both origins are the same.

#### Block colours

`"color": true` in `world_voxels` adds a colour to every voxel. Use it for reflections, bounced light or particles that should look like the block they come from.

Like `enabled` (§4.11), it also takes a condition, so the colours cost nothing while the effects that read them are off: `"color": "falling_leaves || reflections == world"`. Shaders then test `LUMARIS_VOXEL_COLOR`:

```glsl
#ifdef LUMARIS_VOXEL_COLOR
vec4 c = worldVoxelColor(hit.block);    // only with colours on
vec3 albedo = pow(c.rgb, vec3(2.2));    // decode it like a texel of the block atlas
#else
vec3 albedo = vec3(0.2);                // a colour of the pack's own, by group for example
#endif
```

`rgb` is the average colour of the block, in the encoding of the block atlas. Decode it as you decode `terrainSampleAtlas`.

- Lumaris averages the textures of the faces of the block's model by area and opacity.
- Faces that the game tints are multiplied by the tint at that place. Grass, leaves, vines and water follow the biome. Spruce and birch leaves have their fixed colours.
- Blocks the game draws without a model use the texture of their fluid (water, lava) or their particle texture (chests, signs, beds).

`a` is how opaque the faces of the block are on average: 1 for stone, about 0.6–0.8 for leaves, low for glass.

Air and voxels outside the volume give all zeros. When resource packs are reloaded, the colours follow.

**Cost.** The colour doubles the memory of the volume, so the example above takes about 8 MiB. It also adds work on the CPU whenever a section is updated: about 40 µs a section on a desktop CPU, besides about 80 µs for the rest of the voxel. That is at most eight sections a frame, and only while they change. Leave the colour off unless your pack reads it.

#### Block shapes

A voxel is a whole cell. For `traceWorld`, a fence, a slab and a snow layer are full cubes.

`"shape": true` in `world_voxels` adds the real shape of every block, in 16 × 16 × 16 cells of 1/16 block. With it, shadows, reflections and particles can tell a fence from a cube. Like `"color"`, it takes a condition, for example `"shape": "lamp_shadows"`, and costs nothing while that is false.

`traceWorldShapes` (below) follows the shapes. To look at them directly:

```glsl
// Is this point (camera-relative, like the origin of a ray) inside something solid?
bool solidAt(vec3 position) {
    ivec3 p = ivec3(floor((position + frame.cameraFract.xyz) * 16.0));   // in sixteenths
    uint shape = worldVoxelShape(frame.cameraBlock.xyz + (p >> 4));
    return voxelShapeSolid(shape, p & 15);
}
```

`worldVoxelShape(block)` gives one of these:

- `SHAPE_EMPTY`: nothing solid. Air and voxels outside the volume are empty too.
- `SHAPE_WHOLE`: the full cell.
- another number, which you pass to `voxelShapeSolid(shape, p)`. `p` is from 0 to 15 on each axis, counted from the lowest corner of the block.

Blocks of the same shape have the same number, but the numbers change from session to session.

The shape comes from the model of the block, wherever the game draws it opaque. So it follows the resource pack:

- **Cut-out texels** are empty: the gaps in leaves, the window of a door, the space between blades of grass. If the player has turned the game's see-through leaves off, leaves are whole.
- **What the game blends** (stained glass, ice, slime) and fluids are empty, so light passes. `VOXEL_TRANSLUCENT` tells you that there is something to colour it, see [tracing blocks](#tracing-blocks). Tinted glass is whole, because it stops light in the game too.
- **Blocks drawn without a model** (chests, banners, heads) have the outline that the game shows when the player looks at them. Parts that a model leaves to the game's animation, such as the body of a bell, are missing.
- **Left out** are parts of a model outside the block's own cell, and the small random offset of flowers and grass.

**Cost.** Shapes add half of the plain size of the volume and 2 MiB. For the example above that is 4 MiB more, so about 8 MiB.

Shaders can test `LUMARIS_VOXEL_SHAPE`, which is defined while shapes are on. You do not need a second version of your code: while the condition is false, the same functions still work and treat every block as a whole cell. Without `"shape"` in `pack.json` they do not exist.

#### Light sources

Add `"lights": 256` inside `world_voxels` to get a list of the blocks in the volume that give light. The limit is 0–8192, default 0 (off). Each source takes four more bytes on the GPU.

A block whose emission is not zero appears once, even when it is out of view. Light that a block only receives from its neighbours does not count.

**Buried blocks stay out.** A source needs at least one open face. A face is closed when the neighbour fills its whole cell, or is an emitter at least as bright:

- Stone closes a face. A carpet, slab, stair or fence does not.
- The inside of a glowstone cluster or of a lava lake stays out. The surface of the lake is in the list, and so is glowstone hidden under a carpet.
- A neighbour in a chunk that is not loaded counts as open until it arrives.

**Order.** Lamps come first and liquids (lava) after them, so a lake of lava takes only the room that lamps leave free. Within each, the nearest sections come first, then the order of blocks within a section. So when the list is full, what is near wins. The index of a source can change.

**Counts.** Only index up to `worldLightCount() - 1`. `worldLightTotal()` counts the sources before the list was cut off. Both functions return zero when the list is off.

To keep big emitters from filling the list, give an object instead of the number:

```json
"world_voxels": {
    "radius": [64, 32, 64],
    "lights": { "limit": 256, "min_emission": 8, "exclude": ["lava"] }
}
```

| Field | Meaning |
|---|---|
| `limit` | Required. The same as the number form, 0–8192. |
| `min_emission` | Leave out weaker blocks, 1–15 (default 1: every emitter). |
| `exclude` | Names from `block_groups` (§4.4) whose blocks never enter the list. The voxels themselves still carry their emission, so you can light lava some other way, for example from `worldVoxel` along a traced ray. |

```glsl
#include <lumaris_trace.glsl> // includes lumaris.glsl and lumaris_voxels.glsl
bool seesLight(vec3 surface, int i) {
    ivec3 block = worldLightBlock(i);
    vec3 toLight = vec3(block - frame.cameraBlock.xyz) + 0.5 - frame.cameraFract.xyz - surface;
    WorldHit hit;
    return !traceWorld(surface, toLight, length(toLight), VOXEL_OCCLUDER, hit)
        || all(equal(hit.block, block));
}
```

With block shapes on, use `traceWorldShapes` in its place, and light comes through a fence and over a slab.

`worldVoxel(block).emission` gives the strength, and `.groupId` lets you choose a colour. If there are many lights, filter the list in a compute pass before you shade pixels.

#### Tracing blocks

`traceWorld(origin, direction, reach, mask, hit)` sends a ray through the voxels. It works with or without the light list, and needs neither a shadow pass nor ray tracing in hardware.

| Argument | Meaning |
|---|---|
| `origin` | A world position relative to the camera. If it is on a surface, move it a little along the normal, or the ray hits that surface. |
| `direction` | Of any length except zero. |
| `reach` | A distance in blocks. |
| `mask` | Flags of voxels. The first cell with **any** of them wins. |
| `hit` | A `WorldHit`, filled in on success. |

As a mask, `VOXEL_BLOCK` finds all blocks that are not air, and `VOXEL_OCCLUDER | VOXEL_FLUID` finds occluders and fluids.

The ray visits whole cells, from distance zero to just before `reach`. It skips what is not loaded and ends at the edge of the volume.

When it finds something, the function returns true, and `WorldHit` has:

- `ivec3 block`: the absolute position of the block
- `WorldVoxel voxel`: its voxel
- `float distance`
- `vec3 normal`: points back across the face through which the ray came in. A ray that starts inside a cell has a zero normal there. At an exact edge or corner, the ray steps along all tied axes, and the normal has one nonzero component per crossed face.

When it finds nothing, the function returns false and `hit` is undefined.

Long rays towards the sky or over a lake cost little. The ray crosses a section of 16 × 16 × 16 blocks with nothing but air in one step, and cubes of air of up to 8 blocks in the other sections too. What a ray costs is mostly the blocks it passes close by.

`traceWorldShapes(origin, direction, reach, mask, hit)` takes the same arguments and stops where the shape of a block is solid ([`"shape"`](#block-shapes)). `distance` and `normal` are those of the 1/16 cell it hits, so it hits a slab at half height. Use it with:

- `VOXEL_OCCLUDER` for fences, stairs, slabs, walls and full blocks
- `VOXEL_BLOCK` for everything that is solid, with leaves, grass, doors, glass frames, torches and lanterns as well
- `VOXEL_FLUID` added to either, if fluids should stop the ray. They fill their whole cell. Without it, a waterlogged slab is only a slab.
- `VOXEL_TRANSLUCENT` added to find stained glass, ice and slime on the way. They fill their whole cell too, panes included.

This gives light the colour of the glass it passes. It needs `"color": true` as well:

```glsl
// how much light comes from `target` to `from` (both camera-relative), tinted by what it shines through; end just before a lamp's own block
vec3 lightThrough(vec3 from, vec3 target) {
    vec3 tint = vec3(1.0);
    vec3 way = target - from;
    float left = length(way);
    way /= left;
    WorldHit hit;
    for (int i = 0; i < 4 && traceWorldShapes(from, way, left, VOXEL_BLOCK | VOXEL_TRANSLUCENT, hit); i++) {
        if ((hit.voxel.flags & VOXEL_TRANSLUCENT) == 0u) return vec3(0.0);        // something solid
        vec4 glass = worldVoxelColor(hit.block);
        tint *= mix(vec3(1.0), pow(glass.rgb, vec3(2.2)), min(glass.a * 1.5, 1.0));
        float past = hit.distance + 0.01;                                         // go on behind this block
        vec3 inside = from + way * past + frame.cameraFract.xyz + vec3(frame.cameraBlock.xyz - hit.block);
        vec3 out3 = (step(0.0, way) - inside) / mix(way, vec3(1e-6), equal(way, vec3(0.0)));
        past += min(out3.x, min(out3.y, out3.z)) + 0.01;
        from += way * past;
        left -= past;
    }
    return tint;
}
```

A ray that starts inside a partial block does not hit the solid it starts in, only what comes after it. So a surface that lies between two sixteenths does not shadow itself. A lamp has a shape too: a ray towards it can end at the lamp's own block, as in `seesLight` above.

In the open, the two functions cost about the same. Where a ray crosses partial blocks, each of them adds some steps.

#### Nearby entities

Add `"world_entities": 128` at the top level (1–1024), and list `"world_entities"` in the `storage` of a pass. It is read-only and keeps its name. Every frame it holds the closest loaded entities, on the screen or not. It works with or without voxels, entity draws and shadows. If no pass that runs reads it, it costs nothing.

```glsl
#include <lumaris_world_entities.glsl>
// Inside main, for example in a compute pass with one invocation per slot
int i = int(gl_GlobalInvocationID.x);
if (i >= worldEntityCount) return;
WorldEntity e = worldEntities[i];
vec3 center = (e.boundsMin + e.boundsMax) * 0.5;
bool onFire = (e.flags & ENTITY_ON_FIRE) != 0u;
```

**How many.** `worldEntityCount` is how many entries are filled; the rest are undefined. `worldEntityTotal` is how many there would be without the limit. Both are `int`.

**Which ones.** Entities are sorted by the distance from the camera to their current position, and by instance ID when that is equal. Lightning bolts come first at any distance, so a crowd of mobs never pushes one out. These are not in the list:

- removed entities, spectators and block entities
- invisible entities, so that no pack gives them away. The one the camera follows is there even then, because the game still draws what an invisible player holds.

An entry is a `WorldEntity` of 80 bytes:

| Field | Meaning |
|---|---|
| `int id` | The game's number of this entity. Use it to follow one while it is loaded: its index in the list can change. |
| `uint groupId` | The group from `entity_groups`, zero if there is none. |
| `vec3 boundsMin`, `vec3 boundsMax` | The interpolated bounding box, relative to the camera, along the axes of the world. |
| `vec3 velocity` | Blocks per tick, from how far the interpolated position moved since the previous frame. Motion vectors (§3.7) see the same movement. Works for other players too. |
| `vec3 look` | The direction in which the entity looks (its head), of length one, interpolated like the position. |
| `float eyeHeight` | How high its eyes are above `boundsMin.y`: `vec3 eye = vec3(center.x, e.boundsMin.y + e.eyeHeight, center.z)`. |
| `float age` | Ticks since it appeared, with the partial tick. Good as the phase of an animated effect, because it differs between entities. |
| `uint mainHand`, `uint offHand` | The block group (§4.4) of the block in each hand. For a dropped item (`ENTITY_ITEM`), `mainHand` is the group of its block. 0 means nothing, an item that is not a block, or a block in no group. |
| `uint flags` | See below. |

`velocity` is zero:

- in the first frame an entity is in the list
- while the game is paused or the entity is frozen by `/tick`
- after a jump of 16 blocks or more, such as a teleport

The bits of `flags`. More may be added later, so test the ones you need:

| Flag | Meaning |
|---|---|
| `ENTITY_CAMERA` | The player, or whatever the camera follows. The hands of this entry are what a held torch lights. |
| `ENTITY_ON_FIRE`, `ENTITY_GLOWING`, `ENTITY_IN_WATER`, `ENTITY_ON_GROUND` | What the names say. |
| `ENTITY_PLAYER` | Any player. |
| `ENTITY_ITEM` | A dropped item. |
| `ENTITY_LIVING` | Mobs, animals and players. |
| `ENTITY_INVISIBLE` | The entity of the camera while it is invisible. It should cast no shadow then. |

**Light.** Three functions say how much light an entity gives, 0–15:

- `entityMainHandLight(e)` and `entityOffHandLight(e)`: what the blocks in its hands emit
- `entityLight(e)`: the entity as a whole. 15 while it burns, otherwise the brighter of its hands.

In vanilla, entities give no light to the world. So how far the light reaches and which colour it has, for example by `mainHand`, is up to your pack.

F8 shows one tile per entry, with the centre in RGB (grey at the camera, ±32 blocks) and the flags in alpha.

#### New particles

Your pack may want to replace the game's particles with its own, or to add to them. For that, a compute shader has to know when the game makes one: a block breaks, lava spits, a firework bursts.

Add `"world_particles": 256` at the top level (1–4096), and list `"world_particles"` in the `storage` of a pass. It is read-only and keeps its name. Every frame it holds the particles that the game has made since the last one, each of them once. If no pass that runs reads it, it costs nothing.

```glsl
#include <lumaris_particles.glsl>
int i = int(gl_GlobalInvocationID.x);
if (i >= worldParticleCount) return;
WorldParticle p = worldParticles[i];
if (p.groupId == particle_crumbs) startChip(p.position, p.velocity, p.uv, p.color.rgb);
```

| Field | Meaning |
|---|---|
| `vec3 position` | Relative to the camera. |
| `vec3 velocity` | Blocks per tick (a twentieth of a second), as the game starts it. |
| `float size` | Half the side of the game's quad, in blocks. For a particle that grows from nothing, such as smoke, it is the full size it reaches. 0 for a particle without a picture. |
| `float lifetime` | How many ticks the game keeps it. |
| `vec4 color` | What the game multiplies the picture with: the dye of a firework, the biome's green of a crumb of grass. |
| `vec4 uv` | The picture in its atlas, smallest corner in `xy`, largest in `zw`. With `PARTICLE_BLOCK_ATLAS` in `flags` that is the block atlas (`terrainAtlas`, §6.1), with `PARTICLE_ITEM_ATLAS` that of items, otherwise that of particles. |
| `uint groupId` | `particle_<name>` of the first group with its kind (§4.9), 0 for none. |
| `uint blockId` | For a piece of a block (crumbs, falling dust) `block_<name>` of the block's group (§4.4), otherwise 0. |
| `particleLight(p)` | Block and sky light where it starts, 0..1. Flames, lava and other glowing kinds have block light 1 or close to it. |

`worldParticleCount` is how many there are, and `worldParticleTotal` is how many there would be without the limit. Both are `int`. If they do not fit, the nearest to the camera are listed.

- **Copy what you need.** A list lasts one frame. Its entries are in no particular order and have no number to find them by later. A pass with `update` (§4.17) misses those of the frames it skips.
- **Let the count set the work.** The count is the first number in the buffer, so the pass may take its size from it: `"invocations": { "buffer": "world_particles", "max": [256] }` (§4.16).
- **What is in it.** Everything the game makes, on the screen or not, also kinds that your pack hides. *Emitters* are there too: particles without a picture that make others. One `explosion_emitter` is one big explosion.
- **What is not.** The player can turn particles down with the game's own setting "Particles". Those are never made, so they are not listed.
- **Particles of other mods.** If a mod adds one without the game's usual way, its `groupId` is 0.

#### What changed in the world

Some packs keep their own data about the world: a light propagation volume, a distance field, a GI cache, a cleaned-up light list. They should not rebuild it every frame. `world_changes` tells them what has changed inside the voxel volume.

Add `"world_changes": 4096` at the top level, next to `world_voxels`, and list `"world_changes"` in the `storage` of a pass. It is read-only and keeps its name. It is a ring: new records overwrite the oldest. The number is how many records it holds, a power of two from 64 to 65536, 16 bytes each. It is always a plain number.

```glsl
#include <lumaris_changes.glsl>
// my_state.tail is in a buffer of the pack: how far this pass has read
uint tail = my_state.tail;
if (worldChangesLost(tail)) {
    // first frame, resize, teleport, another world, or more changes than the ring holds: rebuild from world_voxels
    tail = worldChangeHead;
} else {
    for (uint i = tail; i != worldChangeHead; i++) {
        WorldChange c = worldChange(i);
        // c.kind is CHANGE_SECTION, CHANGE_REMOVED, CHANGE_RELIT, CHANGE_LIGHT_ADDED or CHANGE_LIGHT_REMOVED
    }
}
my_state.tail = worldChangeHead;
```

| Kind | `position` | Meaning |
|---|---|---|
| `CHANGE_SECTION` | section (block / 16) | The voxels of the section are new: it loaded, a chunk beside it did, it entered the volume, or its blocks changed. `boxMin` and `boxMax` (0–15, inclusive) bound the blocks that changed. For loads and sections that enter the volume, they cover the whole section. When the record appears, the voxels already hold the new contents. |
| `CHANGE_REMOVED` | section | The section is gone: it unloaded, or left the volume when the volume moved. Its voxels read as zeros. |
| `CHANGE_RELIT` | section | `skyLight` or `blockLight` changed somewhere in the section, its blocks did not. Light spreads a few frames after the block that changed it. So a torch gives one `CHANGE_SECTION`, and then this for every section it lights. A pack that only cares about blocks skips it. |
| `CHANGE_LIGHT_ADDED` | block | A light source of the light list (§3.5) appeared, with `emission` and `groupId`. |
| `CHANGE_LIGHT_REMOVED` | block | A light source disappeared, with the `emission` and `groupId` it had. A source whose emission or group changes (a lamp turned on, more candles) is removed and added again. |

Positions are absolute, as in `worldVoxel()`.

Records about lights need `lights` in `world_voxels`. They cover the sources that the list holds, at most `lights` per section. When a section is removed, its lights are gone with it.

| Name | Meaning |
|---|---|
| `worldChangeHead` | How many records were ever written. |
| `worldChangeFrameStart` | The count before this frame. Records from it on are new this frame. |
| `worldChangeOrigin.xyz` | The origin of the volume, like `worldVoxelOrigin()`. |

The counts are `uint` and wrap around. Compare them only by difference, as `worldChangesLost` does.

**Reading now and then.** The ring belongs to Lumaris and is not cleared with the buffers of your pack. A pass may read it once in several frames and still see every change, as long as no more happened in between than the ring holds.

**After a reset.** The buffers of your pack are zeroed after a resize, a teleport or a move to another dimension. A tail stored there then starts at 0, and the next read either sees everything from the start or reports the records as lost.

**How far a change reaches** is up to your pack. Light from a changed block may have to spread over 15 blocks into neighbouring sections, while an occluder only matters for the cells it covers. With `"update": {"world": true}` (§4.17), a pass runs only in frames where the voxels changed.

### 3.6 Inspecting resources

Press F8 in a world with a pack active. Pick a resource from the list, set what you want to see (RGB or one channel, gain, zoom, slice) and press Done. To get the picture of the pack back, open F8 again and exit the preview.

The list is in alphabetical order and has a search field. It has the live inputs and outputs of passes, history, file textures, buffers and the game's own inputs. What you pick counts for this session only. Changes reload the pack and reset history.

- **Images.** The preview samples level zero. Colours that are not finite numbers are magenta.
- **Slice** is a percentage along Z, or through the cascades of the shadow map.
- **Buffers** are a square grid, with one cell for every word of four bytes (RGBA, least significant first).
- **World voxels** are an XZ slice at the height you choose, with block light, sky light, emission and flags in RGBA.
- **`motion_vectors`** get 0.5 added after the gain, so still surfaces are grey and you see motion in either direction. This is only in the preview.

### 3.7 Motion vectors (v1 draft)

Motion vectors say where each pixel was in the previous frame. Temporal anti-aliasing and motion blur need them.

List `motion_vectors` in the `inputs` of a post pass. Lumaris then adds a pass that fills an RG16F image at full resolution. If nobody reads it, there is no such pass.

The two components are the previous UV minus the current one, without jitter, with the origin at the bottom left. They are clamped to ±2. The sky follows the rotation of the camera. In the first frame, after a reset and for points behind the previous camera they are zero.

If your history has jitter, sample it at `uv + velocity + (frame.jitter.zw - frame.jitter.xy) * frame.screenSize.zw`.

**The hand.** Where your pack draws the first-person hand (a hand program in the terrain pass, §4.7), it has its own motion, vertex by vertex: steps, swings, eating and lagging behind a turn. The hand is not jittered (except with FSR, §4.18), so its history is at `uv + velocity`. Its motion is zero:

- where the game draws the hand
- for its translucent parts
- for one frame after the item in it changed

**Entities.** When the terrain pass takes entities, Lumaris also follows how models move as a whole, up to 512 of them per frame, from the position where each was last drawn. This covers opaque and cutout models with overlay coordinates, whose depth matches `scene_depth`.

These models have only the motion of the camera:

- entities that have just come into view
- models that moved 16 blocks or more
- models above the limit
- models without overlay

Lumaris does not follow limbs, rotation, what a shader displaces, translucent surfaces, and models the game draws. For the ids of groups, keep using `entityVertex().entityId`.

**What your vertex shader moves,** such as plants in the wind (§6.1), Lumaris cannot know, and a temporal pass smears it. Add its motion in a `fullscreen` pass:

```json
"sway": { "inputs": ["scene_depth", "hand_depth", "gbuffer"], "outputs": ["motion_vectors"], "blend": "add" }
```

```glsl
#version 460
#include <lumaris.glsl>
uniform sampler2D scene_depth, hand_depth, gbuffer;   // gbuffer.a: 1 where the terrain pass drew a plant
in vec2 uv;
out vec2 motion;

vec3 wind(vec2 at, float up, float time) {            // the same function as in the vertex shader
    return vec3(0.1 * up * sin(0.8 * at.x + 2.0 * time), 0.0, 0.0);
}

vec2 lastUv(vec3 relative) {
    vec4 clip = frame.prevProjectionMatrix * (frame.prevViewMatrix * vec4(relative + frame.cameraMotion.xyz, 1.0));
    return clip.xy / clip.w * 0.5;
}

void main() {
    ivec2 pixel = ivec2(gl_FragCoord.xy);
    if (texelFetch(gbuffer, pixel, 0).a < 0.5 || texelFetch(hand_depth, pixel, 0).r > 0.0 || frame.historyValid == 0) discard;
    vec4 point = frame.projectionMatrixInverse * vec4((uv - frame.jitter.xy * frame.screenSize.zw) * 2.0 - 1.0, texelFetch(scene_depth, pixel, 0).r, 1.0);
    vec3 relative = mat3(frame.viewMatrixInverse) * (point.xyz / point.w);
    vec3 at = frame.cameraPosition.xyz + relative;
    vec3 since = wind(at.xz, fract(at.y), frame.time) - wind(at.xz, fract(at.y), frame.time - frame.deltaTime);
    motion = lastUv(relative - since) - lastUv(relative);
}
```

- **Who sees it.** Everybody who reads `motion_vectors` gets the sum, FSR (§4.18) and passes listed earlier in `pack.json` included. While nobody reads them, the pass is skipped.
- **Add or replace.** With `"blend": "add"`, the pass adds to what Lumaris has found out about the camera and the models. Without it, it replaces that. `discard` leaves a pixel alone.
- **Limits.** Only `fullscreen` passes can do it. They cannot read `motion_vectors` themselves, have no `update` (§4.17), and cannot use what the upscale pass or a later one writes.
- **Move by place and time alone,** so that both shaders come to the same result. The vertex shader moves only corners, and what is between two corners goes straight. With waves shorter than about 6 blocks, plants move differently there from what the function says.

### 3.8 Mod materials (v1 draft)

Other mods can say how their blocks and entities should look. With `"mod_materials": true`, these registered materials extend your block and entity groups. What your pack matches explicitly wins.

`blockMaterial(id)` and `entityMaterial(id)` return group, emission and reflectivity. See [Mod API](MOD_API.md).

### 3.9 Ray tracing in hardware (v1 draft)

Some GPUs can trace rays (`ray_query`, §6.5): GeForce RTX, Radeon RX 6000 and later, Arc. On those, Lumaris keeps the blocks around the camera as geometry, and any shader can send rays through it. A ray hits the same faces the game draws, with their textures, holes included. The voxels of §3.5 have only whole blocks. Use rays for exact shadows, reflections and light that bounces.

```json
"world_rays": { "distance": 128, "enabled": "ray_shadows" },
"passes": {
  "shadows": { "storage": ["world_rays"], "inputs": ["scene_depth", "normals"], "outputs": ["shadow"] }
}
```

- **`distance`**: how many blocks from the camera the scene reaches, 32 to 512, or an option or a calculation (§5.4). Just a number (`"world_rays": 128`) is the short form.
- **`entities`**: how many blocks from the camera models are in the scene, up to 128. Models are mobs, players, dropped items, chests and signs. Those out of view are in it too, and so is the player in first person. If it is 0 or left out, there are none.
  Write a number, an option or a calculation, or an object with a condition of its own: `"entities": { "distance": 64, "enabled": "ray_reflections" }`.
- **`moving`**: blocks that your vertex shader moves, like plants in the wind, see [below](#moving-blocks-in-the-scene-v1-draft). If it is left out, rays meet every block where the game put it.
- **`enabled`**: a condition (§4.11), true if it is left out. You do not have to put `ray_query` in it: on a GPU without it, rays are off anyway.

**When rays are off**, because of the GPU or the condition, `world_rays` drops out of the `storage` of every pass, and no scene is made.

When they are on, every shader has `#define LUMARIS_RAYS`, with the distance as its value. With models in the scene there is also `#define LUMARIS_RAY_ENTITIES`, with theirs. So one pass serves both cases:

```glsl
#version 460
#include <lumaris.glsl>
#include <lumaris_rays.glsl>
...
#ifdef LUMARIS_RAYS
    bool lit = !rayBlocked(position + normal * 0.02, frame.sunDirection.xyz, 256.0, RAYS_TERRAIN);
#else
    bool lit = fromShadowMap(position);
#endif
```

A shadow pass, or another resource that only the other way needs, can have the opposite condition in its own `enabled`: `"enabled": "!ray_shadows || !feature.ray_query"`.

`<lumaris_rays.glsl>` works in every stage of a pass that lists `world_rays`:

| Function | |
|---|---|
| `bool traceRay(vec3 origin, vec3 direction, float reach, uint mask, out RayHit hit)` | The nearest face on the ray. `hit` is only set when it returns true. |
| `bool rayBlocked(vec3 origin, vec3 direction, float reach, uint mask)` | Whether there is any. Faster: use it for shadows. |
| `float rayDistance()` | How far around the camera nothing is missing from the scene, in blocks. This is the distance of `world_rays`, or less while the scene is still being built (a world loads, the camera flies fast). Fade over to a shadow map there. |
| `vec4 rayTexture(RayHit hit)`, `rayTexture(hit, lod)` | The texture at the hit, sRGB-encoded like the atlas, without light. For a block it is multiplied by the biome colour, for a model by its dye and the red flash when it is hurt. A higher `lod` (mip level) is smoother, for what is far away or blurred. |

The header also declares `rayAtlas`, the block atlas as a plain `sampler2D`. With `hit.uv` it gives the texture of a block without the biome colour.

`origin` and `hit.position` are relative to the camera, like everywhere else. `direction` can have any length. `reach` and `hit.distance` are in blocks. `mask` says what the ray may hit:

| Mask | What it hits |
|---|---|
| `RAYS_TERRAIN` | Blocks, also leaves, plants and plain glass. Rays go through their holes. |
| `RAYS_TRANSLUCENT` | Water, stained glass, ice. |
| `RAYS_ENTITIES` | Models. |
| `RAYS_SELF` | The player's own model in first person, which the screen does not show. |
| `RAYS_ALL` | All of them. |

You can combine them: `RAYS_TERRAIN | RAYS_ENTITIES`. A ray that starts at the camera begins inside the player's head, so leave `RAYS_SELF` out there. Without `entities`, `RAYS_ENTITIES` and `RAYS_SELF` find nothing.

```glsl
struct RayHit {
    vec3  position;  // relative to the camera
    float distance;  // from the origin of the ray, in blocks
    vec3  normal;    // of the face, on the side the ray came from
    vec2  uv;        // block atlas coordinates, for rayAtlas; of a model, in its own texture: use rayTexture
    vec3  tint;      // biome / block colour, dye
    float shade;     // the game's directional shading times ambient occlusion; a model has no occlusion
    vec2  light;     // x: block light, y: sky light, 0..1
    int   blockId;   // 1 + index into block_groups, 0 if the block is in no group, or it is a model
    int   entityId;  // 1 + index into entity_groups, 0 if the model is in no group, or it is a block
    uint  kind;      // RAYS_TERRAIN, RAYS_TRANSLUCENT, RAYS_ENTITIES or RAYS_SELF
    uint  look;      // of a model, for rayTexture: which texture, and its flash when hurt
};
```

A ray that starts exactly on a face can hit that face. Start a little off it, along the normal: 0.01 to 0.05 blocks, more for what is far away. To trace on behind a pane of glass or a water surface, start again a little behind `hit.position`.

**What is not in the scene:**

- the hand, particles, text on signs, name tags, and the glint of enchanted things
- without `entities`, all models: mobs, but also blocks that the game draws as models (chests, signs, beds). Take those from a shadow map or from the screen.
- chunk sections entirely under the ground that the camera has not seen. They can be missing.

**Models.** A half transparent model (a slime) counts where its texture is mostly opaque. For models in view, `entityId` needs the pack to draw entities (§4.5), otherwise it is 0. Enchanted armour has the id of who wears it. Other enchanted things (items, tridents, shields) always have 0.

**Changes.** When a block changes, the scene follows as soon as the game has rebuilt the chunk section. When a world loads, the scene grows from the camera outwards, and `rayDistance()` says how far it is.

#### Moving blocks in the scene (v1 draft)

The vertex shader of your terrain pass can move blocks (§6.1), but rays still meet them where the game put them. The grass sways, and its shadow by rays stands still. Name the block groups (§4.4) that move, and rays meet them where the screen shows them:

```json
"block_groups": { "plants": "#flowers short_grass tall_grass", "leaves": "#leaves" },
"world_rays": { "distance": 128, "moving": { "blocks": ["plants", "leaves"], "distance": 48, "enabled": "waving_plants" } }
```

- **`blocks`**: the name of a group or a list of them. `"moving": ["plants", "leaves"]` and `"moving": "plants"` are the short forms.
- **`distance`**: how many blocks from the camera they move: 16 to 128, an option or a calculation. 48 if it is left out. In the last quarter of it they come to rest, so nothing jumps.
- **`enabled`**: a condition (§4.11). While it is false, they stand still and cost nothing.

You write no shader for it. Lumaris runs the vertex shader of your terrain pass once more for these blocks, and `terrainClipPosition(position)` tells it where a corner is. If the shader calls it several times, the last call counts. This is what follows from it:

- **Your vertex shader.** The terrain pass needs a `vertex` shader of its own that calls `terrainClipPosition`, and neither tessellation nor a geometry shader. Otherwise the pack does not load, and the message says what is missing.
- **The header.** Everything it has for terrain (§6.1) is there and says the same as on the screen, `terrainBlockCenter()` and `terrainTangent()` too.
- **Images.** The extra run is at the start of the frame, before all passes. `frame` is that of this frame, but images hold what the last frame left in them (and nothing, with `"clear": true`).
- **Storage.** What the shader writes to storage would be written twice for these blocks. In the extra run `LUMARIS_RAY_GEOMETRY` is defined, so put such code under `#ifndef LUMARIS_RAY_GEOMETRY`.
- **Only corners move.** `RayHit` has the texture, the light, `shade` and the normal of the block at rest, like `TerrainVertex`.
- **Translucent blocks** (water, stained glass) stay where they are.
- **The GPU** needs the feature `vertex_stores` (§6.5), and GPUs that trace rays have it. Without it, or while the terrain pass is off, the blocks stand still.

While blocks move, every shader has `#define LUMARIS_RAY_MOVING`, with the distance as its value. A section whose blocks change in every frame may stand still until it comes to rest.

#### What rays cost

Nothing is built while neither the camera nor a block moves.

**Memory.** A face takes about 160 bytes of video memory in the first frames and 80 after that. A forest seen 256 blocks far with 12 chunks loaded takes about 130 MB. The chunk sections never take more than a quarter of the video memory, or what the GPU has left. What is furthest away is then left out, and `rayDistance()` is smaller.

The models and the buffers of the scene itself come on top. Those buffers grow with what is in the scene: a few MB, some 12 MB for 512 blocks with 32 chunks loaded.

**Time.** The GPU times are from an RTX 3060:

- `entities` cost something every frame, because models move. The GPU builds them anew (about 0.3 ms), and the CPU poses those that nobody would see otherwise (about 0.01 ms each). Ask for them only where rays show them.
- Blocks in `moving` cost something every frame too. In a forest with 62 000 faces of leaves and plants it was about 0.25 ms and 0.1 ms of the CPU for 48 blocks, 0.35 ms for 128, and half as much memory again.
- The rays themselves cost the more, the more there are. They cost most in forests, where every leaf asks for its texture.

## 4. Passes

A pass reads its `inputs` and writes its `outputs`. Lumaris works out the order from them (§4.1), so you can list the passes in any order.

The name of a pass appears in error messages and in F7. These fields are common to passes:

| Field | Type | Meaning |
|---|---|---|
| `type` | string | `"fullscreen"`, `"compute"`, `"terrain"`, `"shadow"`, `"translucent"` (§4.8), `"sky"` (§4.9) or `"upscale"` (§4.18). |
| `repeat` | integer or option id | Run a `fullscreen` or `compute` pass this many times in a row (§4.14). |
| `update` | string or object | For a `fullscreen` or `compute` pass that runs only when needed: `"once"`, every few frames, or when the camera, sun, weather or world changes (§4.17). |
| `inputs` | array or object | Resources to sample. [More below](#inputs-and-outputs). |
| `outputs` | array or object | Resources the pass writes, at least one. [More below](#inputs-and-outputs). |
| `storage` | array or object | Images and buffers that the shaders read and write freely. [More below](#storage). |
| `enabled` | bool or string | When the pass runs: `true` (default), `false` or a condition on options, the dimension and GPU features, §4.11. |
| `bypass` | object | What readers of its outputs get while `enabled` turns the pass off, §4.11. |

#### Inputs and outputs

An entry of `inputs` is a name, such as `"bloom_0"`, `"prev:taa"` or `"scene_depth"`, or an object with more fields: `{ "resource": "bloom_0", "filter": "nearest" }`.

| Field of an input | Meaning |
|---|---|
| `filter` | `"linear"` (default) or `"nearest"`. |
| `wrap` | What coordinates outside [0, 1] read: `"clamp"` (default, the edge), `"repeat"` (for noise that tiles) or `"mirror"`. |
| `compare` | `true` binds a depth comparison sampler, see [`shadow`](#shadow). Only for `shadow_depth` and `shadow_depth_translucent`. |

Samplers reach every mip level of a resource with `mipmaps`.

`outputs` are names of resources. These names are not allowed: the built-in `scene_depth`, and names with `prev:`. Only the shadow pass can write `shadow_depth`, and only the translucent pass `translucent_depth`.

Both can be an object instead of a list. Then the keys are what the shaders call the resources (§6): `{ "source": "bloom_0" }` for inputs, `{ "dst": "bloom_1" }` for outputs.

**The same resource twice.** A resource normally appears once per pass, but several inputs may sample it in different ways. For example, `"shadow_depth"` gives the depths for a blocker search, and `{ "resource": "shadow_depth", "compare": true }` gives the comparison for filtering. A shader that uses both needs a name for each. In a list, `"as"` says what the shaders call an entry: `{ "resource": "shadow_depth", "compare": true, "as": "shadow_map" }`. `outputs` and `storage` take it too.

A sampler can also read one mip level while the pass writes another one of the same manual chain (§4.14).

#### Storage

`storage` binds images and buffers in set 3 (§6), in the order you list them. Any shader of the pass can read them, write them and use atomics, at any place. In vertex and fragment shaders, writes need a GPU feature (§6.5).

An entry is a name, which means read and write, or an object: `{ "resource": "voxels", "access": "read" }`.

- **Images** are resources of your pack, not built-in ones and not `"size": "shadow"`. Declare them in the shader as `image2D`/`image3D` (`uimage`, `iimage` for integer formats) with the format qualifier of §3. An image that a file fills (§3.3) can only be read.
- **Buffers** are `buffer` blocks (§3.4).
- **Access decides the order of passes** (§4.1). With `"access": "read_write"`, the default, the pass counts as a writer of the resource. With `"access": "read"` it is a reader, and the shaders must declare the resource `readonly`.
- **In a world pass**, every program sees the storage of the pass: the terrain, entity, hand, particle, weather and cloud programs.

Inside one pass, the GPU runs shader invocations in no fixed order. If several of them write to the same place, they race, unless they use atomics. A fragment shader may also run for pixels that are hidden later.

### `fullscreen`

Draws over a whole image: lighting, bloom, tone mapping.

| Field | Meaning |
|---|---|
| `vertex` | Optional. Path of the vertex shader. Without it, a built-in full-screen triangle is used. It writes `layout(location = 0) out vec2 uv` (see §7 for orientation). |
| `draw` | Optional. `[vertices]` or `[vertices, instances]` with a vertex shader of your own, for example to draw particles from a compute buffer (§4.15). Or an object that takes the counts from a buffer (§4.16). |
| `fragment` | Path of the fragment shader. |

- All outputs must have the same size: the same `scale` (`scene_color` has 1.0), the same fixed `size`, or all of them `"size": "shadow"`. 3D resources cannot be outputs.
- The viewport covers the whole output.
- `outputs[i]` is the fragment output at `layout(location = i)`.
- Outputs are loaded before drawing, not cleared. So the pass overwrites only what it draws. With the built-in vertex shader that is every pixel.

### `compute`

Runs a compute shader.

| Field | Meaning |
|---|---|
| `compute` | Path of the compute shader. |
| `invocations` | Optional. `[x]`, `[x, y]` or `[x, y, z]`: how many invocations to run, instead of the size of `outputs[0]`. Missing entries are 1. Each entry is a number, the id of an `int` option or a calculation (§5.4). Or an object that takes the counts from a buffer at run time (§4.16). |
| `workgroups` | Optional, instead of `invocations`. The same forms, but the numbers are workgroups, like `workGroups` in OptiFine: `"workgroups": [4]` runs 4 workgroups of the shader's `local_size`. Use it when each workgroup handles one item of a list, such as one screen tile. |

With `invocations`, a pass that writes only `storage` can leave out `outputs`. For example, it fills a buffer, or computes 9 coefficients with `"invocations": [9]`.

The shader declares its own `local_size_x/y`. `local_size_z` must be 1, except when `outputs[0]` is 3D or the pass has `invocations`. An `int` option can set the size: `layout(local_size_x_id = N, local_size_y_id = N) in;`, where `N` is the `constant_id` of the option (§5).

Without `invocations`, the dispatch covers the size of `outputs[0]`: `ceil(width / local_size_x) × ceil(height / local_size_y) × z`. `z` depends on the output:

- for a 3D output it is `ceil(depth / local_size_z)`
- for a `"size": "shadow"` resource with layers it is the number of cascades. The output is an `image2DArray`, and `gl_GlobalInvocationID.z` is the cascade.
- otherwise it is 1

The last workgroups can reach past the edge of the image, so shaders must check the bounds (`imageSize`).

### `terrain`

Draws the opaque terrain of the world with your shaders, into resources of your pack, instead of the game. Opaque means the solid and cutout layers: everything except water and other translucent blocks. This is how a pack builds a gbuffer for deferred lighting: images that hold colour, normals, light and so on, which a later pass turns into the lit picture.

| Field | Meaning |
|---|---|
| `vertex` | Optional. Path of the vertex shader, which decodes the game's vertex data with `<lumaris_terrain.glsl>` (§6.1). Without it, a built-in one hands every field of `TerrainVertex` to the fragment shader under its name (§6). |
| `fragment` | Path of the fragment shader. `outputs[i]` is `layout(location = i) out vec4`, or goes by name (§6). |
| `entities` | Optional. Draws entities, block entities and items in the world, after the terrain, §4.5. |
| `hand` | Optional. Draws the first-person hand and held items, later in the frame, §4.7. |
| `far` | Optional. The land beyond the chunks, for players with Distant Horizons, §4.19. It can also be `true`. |
| `end_portals` | Optional. Draws the starry surfaces of End portals and End gateways, §4.5 "End portals". |
| `beams` | Optional. Draws the solid middle of beacon beams, §4.5 "Glowing eyes and beams". |
| `cracks` | Optional. Draws the cracks of blocks being broken, §4.5 "Cracks". |

The last six are programs inside the pass. Each is `{ "vertex": ..., "fragment": ... }` or the path of the fragment shader, and writes into the same outputs as the terrain.

- A pack can have at most one terrain pass.
- Outputs are resources of your pack with `scale` 1.0, never `scene_color`. They are cleared to 0 every frame, so a pixel that no terrain covers reads as 0. Write a non-zero alpha somewhere to tell terrain from the rest.
- A pack with a terrain pass is in **world mode** (§4.3). The pass runs before the game draws the rest of the frame and writes the game's depth buffer. The game does not draw its own opaque terrain. Then it draws water, particles and whatever your entity and hand programs do not draw, against the depth of your pack.
- The pass sees the chunks the game is about to draw this frame, with the same culling and the same (jittered) projection.
- `inputs` are allowed (set 1, as usual), with the limits of §4.1: no `scene_color`, `scene_depth`, `hand_depth` or results of passes that run after the game's frame.

The pass works with the game's own terrain renderer and with Sodium (§6.2). With a Sodium version that Lumaris does not support, the pack does not load, and a message says why. With any other chunk renderer the pass draws nothing. Its outputs stay 0, the game draws its own terrain into `scene_color` as without a pack, and the log has one warning.

### `shadow`

Draws the opaque terrain (solid and cutout layers) as the light sees it, into `shadow_depth`. This is a shadow map, for the sun by day and the moon by night. The pass can also draw colours and the translucent layer (stained glass, water, ice), see [Shadow colour and translucent shadows](#shadow-colour-and-translucent-shadows).

A pack can have at most one shadow pass. If nothing reads `shadow_depth`, the pass is skipped like any unused pass.

**Programs and outputs**

| Field | Meaning |
|---|---|
| `vertex` | Optional. Path of the vertex shader. It uses `<lumaris_terrain.glsl>` like a terrain pass (§6.1). Without it, there is a built-in one with the terrain's own transform. |
| `fragment` | Optional. Path of the fragment shader. Without it, a built-in one writes depth and cuts out the gaps in leaves and plants (§6, Names). If the pass has colour outputs, your shader writes them: `layout(location = i)` is the i-th of them, in the order of `outputs`, without the depth outputs. Otherwise it writes no colour and only discards (alpha cutout). |
| `entities` | Optional. `{ "vertex": ..., "fragment": ... }`, or `true` for built-in shaders: an entity program (§4.5) for models, so they cast shadows. It writes the same colour outputs. See "Entities" below. |
| `translucent` | Optional. `{ "vertex": ..., "fragment": ..., "blend": ... }`: the program for the translucent layer, drawn after the opaque geometry. See below. |
| `outputs` | `"shadow_depth"`, optionally `"shadow_depth_translucent"` (needs `translucent`), and any number of colour outputs: resources with `"size": "shadow"`. |
| `inputs` | Allowed (set 1), like in any pass. |

**The map**

| Field | Range | Default | Meaning |
|---|---|---|---|
| `resolution` | 256–8192 | 2048 | Width and height of the map in texels. |
| `distance` | 16–1024 | 128 | How far from the camera the map reaches, in blocks. |
| `entity_distance` | 0 to `distance` | `distance` | How far from the camera entities outside its view still cast shadows, in blocks. Only with `entities`. |
| `light_step` | 0–10 | 0.5 | Step in degrees in which the direction of the light follows the sun and moon. `0` follows them every frame. |

Each is a number, the id of an option or a calculation (§5.4). The option is an `int` for `resolution`, and an `int` or `float` for the others.

The map never reaches past the farthest block the player can see, because its texels would be wasted there. At a render distance of 12 chunks that is about 270 blocks, more from high up. `frame.shadowDistance` is the distance in use, so take that in shaders, not the option.

**Cascades** (see [below](#cascades))

| Field | Meaning |
|---|---|
| `cascades` | Number of cascades, 1–4: a number, the id of an `int` option or a calculation (§5.4). With this field, `shadow_depth` is a 2D **array** with one layer per cascade. Without it, it is a plain 2D map. |
| `cascade_fit` | `"view"` (default) or `"camera"`: how cascades are placed. Or the id of an `enum` option whose values are among these two. |
| `cascade_distances` | Optional. 1–3 distances in blocks (numbers or ids of `int`/`float` options): where cascade 1, 2, 3 end. The last cascade always ends at `distance`. Missing entries come from `cascade_split`. |
| `cascade_split` | 0–1, default 0.75: how the distances are spread when they are not given. 1 is logarithmic (more detail near the camera), 0 is even. A number or the id of a `float` option. |
| `cascade_intervals` | Optional. 1–4 numbers, 1–8 each (or ids of `int` options): every how many frames cascade 0, 1, 2, 3 is drawn. Missing entries are 1, every frame. |

All but the first work only together with `cascades`.

If an option gives a value outside the range, it is clamped when the pack loads. The GPU also limits the resolution. Changing any of these options reloads the pack, like any option.

#### How the map is built

- **Projection.** It is orthographic and looks along `frame.shadowLightDirection` (§7). Without `cascades`, it covers a square of `2 × distance` blocks around the camera. It reaches from `distance` behind the camera to `distance + 256` blocks towards the light, so tall casters above the covered area are included. Cascades are described [below](#cascades).
- **Texel snapping.** The square (with cascades, the square of each) moves with the camera in steps of whole texels, so shadow edges do not shimmer while the player walks.
- **What casts shadows.** Lumaris picks the loaded chunk sections whose 16×16×16 bounds intersect that box, whatever the camera sees. So a wall behind the player and the hill above a cave cast shadows too. The game's occlusion culling is not used.
- **Hidden chunks.** Without Sodium the game builds only what is in view, so Lumaris has the rest built. It leaves out what lies entirely under the ground, where no light from above gets.
- **Rasterisation.** Depth test `LESS_OR_EQUAL`, depth written. The GPU culls no faces, so thin geometry casts shadows from both sides (§6.2 says what Lumaris leaves out with Sodium). There is no depth bias: bias belongs in the lookup, see below.
- **Translucent blocks** are drawn only with a `translucent` program. §4.8 lists them, and plain glass is one of them.
- **Particles** cast no shadow.

The pass works with the game's chunk renderer and with Sodium (§6.2). With a Sodium version that Lumaris does not support, the pack does not load, and a message says why. With any other chunk renderer the map stays clear (everything lit), and the log has one warning.

**The sun in caves.** Just after joining a world or a teleport, the map takes a moment to fill. **Until then the sun can shine into caves and closed rooms**, and beyond `distance` it always can. Multiply the shadow by the sky light of the surface, as in the code below: where no light of the sky gets, there is no sun either. For light in the air (god rays), `skyLight` of `world_voxels` (§3.5) does the same.

**Light steps.** The angles of the sun and the moon are rounded to multiples of `light_step` before the direction is computed. If the direction changed a little every frame, all shadow edges would crawl and flicker as the sun moves. With steps, the map stays the same for a while and then jumps once. The sun moves about 0.3° per second, so the default 0.5° jumps every 1.7 seconds or so.

In a pack with soft shadows and TAA it is the other way round: the crawling does not show, and the jumps do. Take `0` there. It costs nothing extra, and `cascade_intervals` works the same.

`frame.shadowLightDirection` is the rounded direction. Use it for lighting that should match the shadows. `frame.sunDirection` and `frame.moonDirection` stay exact.

**Entities.** With an `entities` program, the pass draws the models of §4.5:

- those the camera sees
- mobs outside its view, up to `entity_distance`
- block entities outside its view, up to 128 blocks and never past the game's own view distance for them, usually 64
- **the player in first person**: body, armour, held items

Models that the game draws only for the camera (name tags, the hand) are left out. With `entity_distance: 0`, only the models the camera sees and the player are left.

The game blends player skins. Here they are drawn as cutout (`entityAlphaCutout` 0.1). Skins that the camera sees carry their entity id (§4.6) only if the translucent pass has an `entities` program. Everything else always carries it.

#### Looking up the map

This is for a map without `cascades`. `frame.shadowViewMatrix` and `frame.shadowProjectionMatrix` take a position relative to the camera (the `relative` of §7) to the clip space of the shadow map. x and y map to the texture like positions on the screen (`uv = clip.xy * 0.5 + 0.5`), and z is the depth to compare.

With a comparison input, `texture()` on a `sampler2DShadow` returns 1 where the given depth is `<=` the stored one (lit), and 0 otherwise. With linear filtering, which is the default, the GPU blends the four nearest comparisons (2×2 PCF). Outside the map the sampler returns 1 (lit).

```glsl
uniform sampler2DShadow shadowMap;   // "inputs": { "shadowMap": { "resource": "shadow_depth", "compare": true }, ... }

// skyLight: 0 to 1, TerrainVertex.light.y or EntityVertex.light.y
float sunShadow(vec3 relative, vec3 normal, float skyLight) {
    float texelBlocks = 2.0 * frame.shadowDistance * frame.shadowMapSize.z;
    vec3 p = relative + normal * texelBlocks * 1.5;                 // normal offset against self-shadowing ("acne")
    vec3 s = (frame.shadowProjectionMatrix * frame.shadowViewMatrix * vec4(p, 1.0)).xyz;
    vec2 uv = s.xy * 0.5 + 0.5;
    float lit = 0.0;
    for (int y = 0; y < 4; y++)                                       // 4x4 taps of 2x2 PCF
        for (int x = 0; x < 4; x++)
            lit += texture(shadowMap, vec3(uv + (vec2(x, y) - 1.5) * frame.shadowMapSize.zw, s.z - 0.0005));
    return lit / 16.0 * smoothstep(0.0, 0.3, skyLight);               // no light of the sky, no sun: the map may still be filling
}
```

#### Shadow colour and translucent shadows

For each cascade, the shadow pass draws in this order:

1. **Clear.** The colour outputs are cleared to `(1, 1, 1, 1)` ("no tint"), `shadow_depth` and `shadow_depth_translucent` to 1.
2. **Opaque.** The main programs draw the opaque terrain, and the `entities` program the models. Depth is tested and written as described above. Colour outputs are written, not blended.
3. **Translucent.** The `translucent` program draws the translucent layer. `shadow_depth` does not change any more.

What the third step does to the colour outputs depends on `blend` (§4.10):

- **With a `blend`**, usually `"multiply"`, the colours are blended into what is there, so stacked panes multiply their colours. Surfaces behind something opaque are left out. If a pass reads `shadow_depth_translucent`, the same geometry is drawn into it once more, depth only.
- **Without `blend`** (or with `"off"`), each texel takes the translucent surface nearest to the light, also where that surface lies behind something opaque. If you want to keep the colours of opaque surfaces (a reflective shadow map), give the translucent program outputs of its own (`writes`, §4.10).

A lookup then has three cases:

| Where the point is | What it gets |
|---|---|
| behind `shadow_depth` | It is in shadow. |
| behind `shadow_depth_translucent` only | Light that passed the translucent layer. The colour outputs tell how. |
| in front of both | It is lit. |

The colour outputs can hold anything you want: a tint, flux and normals for reflective shadow maps, data for caustics. Passes read shadow resources like any resource: as `sampler2DArray` with cascades, as `sampler2D` without. Compute passes can process them first (`image2DArray`, one z slice per cascade). Such a pass runs in the world slot if a world pass reads its result (§4.1).

```glsl
// inputs: { "resource": "shadow_depth", "compare": true }, { "resource": "shadow_depth_translucent", "compare": true }, "shadow_color"
vec3 s = shadowCascadeCoord(p, cascade);                                          // <lumaris_shadow.glsl>
float lit = texture(shadowMap, vec4(s.xy, float(cascade), s.z - bias));          // 0 behind something opaque
float front = texture(shadowGlass, vec4(s.xy, float(cascade), s.z - bias));      // 0 behind the translucent layer
vec3 tint = mix(texture(shadowColor, vec3(s.xy, float(cascade))).rgb, vec3(1.0), front);
vec3 sun = lit * tint;
```

The translucent layer is drawn in the order that is sorted for the camera. This does not matter without blending, where depth decides, or with a blending like `"multiply"` that does not depend on the order.

Block ids tell your shader what is drawn. So you decide for each block what water, ice or stained glass does to the light: discard, tint, caustics. Water is often most of the layer. To leave a block out completely, drop it in the vertex shader instead of discarding its fragments: `if (v.blockId == block_water) gl_Position = vec4(2.0, 2.0, 2.0, 1.0);` is outside the clip volume and costs no rasterisation.

In the shadow pass, `terrain.projection` and `terrain.modelView` hold the shadow matrices (of the cascade being drawn). So `terrainClipPosition()` gives the position in the shadow map, and you can share code with your terrain shaders. `TerrainVertex.visibility` is always 1 there.

**Colour outputs cost fill rate.** They start white in every frame. If a program would only write white again, as the opaque one does in a pack that tints the light behind stained glass, let it leave them alone with `"writes": []` (§4.10). The pass then takes about a tenth less time at noon.

#### Cascades

One map over a long distance is blurry near the camera. With a `distance` of 256, 2048 texels cover 512 blocks, so a texel is a quarter of a block. Cascades are several maps of the same resolution over growing areas. The first covers the surroundings of the camera with fine texels, the last reaches `distance`. A lookup takes the smallest cascade that contains the point.

`shadow_depth` becomes a `sampler2DArrayShadow` (with `"compare": true`) or a `sampler2DArray`: layer *i* is cascade *i*. This holds for any value of `cascades`, 1 included. So if the number of cascades is an option, one shader works for all values. A pack without the field keeps the plain 2D map.

Each cascade picks its own sections and has its own matrices, and the terrain and entity programs run once per cascade. So the cost of the pass grows with the number of cascades (F7 shows it). `terrain.shadowCascade.x` / `entityPass.shadowCascade.x` (§6.1, §6.3) tell your program which cascade it draws, for example to skip small details in far ones.

**How cascades are placed**

- **Fit `"view"`** covers what the camera sees. Cascade *i* covers the slice of the view from where cascade *i − 1* ends to where cascade *i* ends, in blocks from the camera.
  - Lumaris puts the smallest sphere around that slice. Its size depends only on the field of view, so turning the camera does not change the size of a texel, and shadows do not shimmer when the player looks around. The square is snapped to texels like a single map.
  - Texels are finer than with `"camera"`. But the square ends where the view ends, and behind the camera only the first cascades reach.
  - Only casters that can shadow something in view are drawn: the view swept towards the light, plus a margin of 16 texels, at least 2 blocks. So look up points the camera sees, not points beside or behind it.
- **Fit `"camera"`** uses nested squares with the camera in the middle. Half a side is the distance where the cascade ends. They cover all directions and contain every caster, which you need for reflections, light bounces or anything else that looks up points out of view. Texels are coarser for the same resolution. `distance` means the same as for a single map.

Every cascade reaches as far towards the light as the last one, which goes 256 blocks past its square, like the single map. That way, a mountain far away shades the ground at the camera too. It also means that depth units differ between cascades, so take biases from `shadowCascadeDepthPerBlock()`.

**Where cascades end.** `cascade_distances` decides, where you give them. Otherwise `cascade_split` blends a logarithmic and an even split from 1 block to `distance`. With 4 cascades, `distance` 256 and the default split, they end at about 19, 44, 96 and 256 blocks. Distances are kept increasing and below `distance`.

**Drawing far cascades less often.** The last cascade covers the most ground and holds most of the triangles: about 80% with the default distances and 24 chunks. `"cascade_intervals": [1, 1, 2, 4]` draws cascade 2 every second frame and cascade 3 every fourth, in different frames. This halves the cost of the pass or better.

- **Lookups need no change.** A cascade that is not drawn keeps its map. `shadowCascadeViewProjection[i]` is the matrix it was drawn with, moved along with the camera, so whatever stands still is exactly where it belongs.
- **What moves is late** by up to the interval: mobs, waving leaves, a block that was just placed. Keep cascade 0, the one around the camera, at 1. Cascade 1 stands 2 as well. It begins some 20 blocks away, where the shadow of a sprinting mob is off by about 2 pixels of a 2560 pixel wide picture at 60 FPS. With a low sun it is often the dearest cascade. Amber Hour uses `[1, 2, 2, 4]`.
- **A cascade can be drawn before its turn:** when its map no longer covers what the camera sees (a teleport, a change of the field of view, a very fast turn), or when the light has turned by more than 2 degrees. The pass never costs more than without the field.
- **While the camera turns,** a kept map may miss a strip at the edges of the picture, up to a tenth of its half side. A point there is not in cascade *i* and belongs to the next one, a little coarser for a frame or two. So choose the cascade by whether its square contains the point, as `shadowCascadeFor()` does, not by distance. The last cascade has none behind it, so it is drawn again much sooner.
- **Sometimes the field has no effect,** because a kept map would be wrong. The log says why. This happens when the shadow pass writes `storage`, when one of its outputs has `history` or `clear`, or when another pass writes one of its outputs.

**What shaders get.** These are in `frame` (§7):

| Name | Meaning |
|---|---|
| `shadowCascadeCount` | How many cascades there are. |
| `shadowCascadeViewProjection[i]` | From a position relative to the camera to the clip space of the cascade. |
| `shadowCascadeSize[i]` | Half the side of its square, in blocks. |
| `shadowCascadeSplit[i]` | Where it ends. |
| `shadowViewMatrix`, `shadowProjectionMatrix` | Those of cascade 0. |

A texel of cascade *i* is `2 × shadowCascadeSize[i] / resolution` blocks. So normal offsets and depth biases should scale per cascade.

`#include <lumaris_shadow.glsl>` (built in) has the usual steps. The sampling stays with your pack, which declares the map as it likes:

| Function | Returns |
|---|---|
| `vec3 shadowCascadeCoord(vec3 relative, int cascade)` | xy: texture coordinates in the cascade's layer, z: depth to compare |
| `bool shadowCascadeContains(vec3 coord, float margin)` | whether the coordinate is inside the map, at least `margin` (texture units) from the edges |
| `int shadowCascadeFor(vec3 relative, float margin)` | the smallest cascade that contains the position, -1 if none |
| `float shadowCascadeFade(vec3 coord, float margin, float band)` | 0 inside, rising to 1 over the last `band` (texture units) before the edge: how much of the next cascade to mix in, so there is no seam |
| `float shadowCascadeTexel(int cascade)` | size of a texel in blocks |
| `float shadowCascadeDepthPerBlock(int cascade)` | depth units per block along the light, for a bias in blocks |

```glsl
#include <lumaris_shadow.glsl>
uniform sampler2DArrayShadow shadowMap;   // "inputs": { "shadowMap": { "resource": "shadow_depth", "compare": true }, ... }

float cascadeShadow(vec3 relative, vec3 normal, int cascade) {
    float texel = shadowCascadeTexel(cascade);
    vec3 s = shadowCascadeCoord(relative + normal * texel * 1.5, cascade);
    return texture(shadowMap, vec4(s.xy, float(cascade), s.z - texel * shadowCascadeDepthPerBlock(cascade)));
}

// times smoothstep(0.0, 0.3, skyLight) as above
float sunShadow(vec3 relative, vec3 normal) {
    float margin = 2.0 * frame.shadowMapSize.z;                      // room for the filter
    int cascade = shadowCascadeFor(relative, margin);
    if (cascade < 0) {
        return 1.0;                                                  // beyond the last cascade
    }
    float lit = cascadeShadow(relative, normal, cascade);
    float fade = shadowCascadeFade(shadowCascadeCoord(relative, cascade), margin, 0.1);
    if (fade > 0.0 && cascade + 1 < frame.shadowCascadeCount) {
        lit = mix(lit, cascadeShadow(relative, normal, cascade + 1), fade);
    }
    return lit;
}
```

### A big pack's frame

The order is up to you; this one is common. A pass reads what the lines above it made.

```
sky, shadow                     world slot: the game's sky, the shadow map
world (terrain)                 albedo, normal, light, ... of blocks, mobs and the hand
        |                       the game draws what is left into scene_color
ambient occlusion, volumes      half resolution, voxels, light that spreads
light (fullscreen)              the lit opaque world and the sky behind it: "lit", linear
water (translucent)             reads lit; water, glass, particles, rain: "layer", colour times alpha
combine (fullscreen)            lit * (1 - layer.a) + layer.rgb, fog, then scene_color over it, made linear (§4.3)
smooth (temporal)               reads combine, prev:smooth, motion_vectors, translucent_depth
glow (repeated)                 a pyramid of smaller pictures (§4.14)
finish (fullscreen)             exposure, tone curve, linearToSrgb: "final"
```

### Common traps

- **The sun in caves.** The shadow map takes a moment to fill after joining a world, and ends at `distance`. Multiply it by the sky light (§4, `shadow`).
- **The hand is not in the world.** It has a projection of its own. Rebuild its position with `handProjectionMatrixInverse` where `hand_depth > 0` (§4.7), and keep it out of temporal reprojection, motion blur and depth of field.
- **The overlay trembles** when you put it over the picture after temporal anti-aliasing (§4.3).
- **Shadows under glass.** Plain glass and panes are in the translucent layer, like stained glass. Without a `translucent` program they cast no shadow. With one, you decide what each block does to the light (§4.8).
- **Volumes that follow the camera** move in steps. Read last frame's texture moved by `worldVoxelOriginPrevious()` (§3.5).
- **The Nether and the End have no sun**, and the Nether has no light of the sky either. Check `frame.dimensionFlags` (§7) and give them light of their own. `frame.ambientLight` tells how much light the game gives a place without any, in dimensions of mods too. `frame.fogColor` has the colour of each Nether biome.

### 4.1 Execution order

Lumaris builds a graph from the inputs and outputs:

- **Writers run before readers.** A pass that reads a resource runs after the pass that writes it. Reading means an input, or storage with `"access": "read"`. Storage that a pass may write counts as writing it.
- **`prev:<name>` orders nothing.** It reads the image of the last frame. This is how a pass can use its own previous output.
- **`scene_color`** as an input is the game's image. So the pass that writes `scene_color` runs after every pass that reads it. At most one pass can write it.
- **Ties.** When several passes could run next, the one listed first in `pack.json` runs first. So a pack that is listed in a valid order keeps it.
- **Unused passes** are skipped and listed in the log. These are passes that do not contribute to what reaches the screen (`scene_color` or `final`).

**Several passes may write the same resource**, to build a result up in steps. They run in the order in which `pack.json` lists them, and each sees what the earlier ones left. A `fullscreen` pass keeps the pixels it discards and can blend over them. A `compute` pass can `imageLoad` its outputs.

With one writer per resource, the order of the list does not matter. With several it does:

- A pass listed between two writers reads what the earlier one wrote, and the later writer waits for it.
- A pass listed after the last writer, or before the first, reads the finished resource.

**Clearing.** `terrain`, `translucent`, `sky` and `shadow` passes clear their outputs before they draw. They do not clear an output that an earlier pass has already written this frame: the geometry goes over it. This is how a `translucent` pass can blend water straight into the lit scene.

**The world slot.** The frame has two parts. Some passes run in the **world slot**, inside the game's frame, before the game draws entities, water, particles and the hand:

- `terrain`, `shadow` and `sky` passes
- `fullscreen` and `compute` passes that must run before one of those, because it reads or writes over their results this frame, directly or through other passes. Examples are a compute pass that filters the shadow colour before the terrain pass reads it, or a sky lookup table.

A pass in the world slot cannot read `scene_color`, `scene_depth` or `hand_depth`, because the game has not drawn them yet. That is an error with the line of the pass. `prev:` resources are fine.

The hand program of a terrain pass (§4.7) runs later, just before the game draws the hand, with the same inputs.

**After the frame.** Every other pass, `translucent` included, runs after the frame. This page calls them post passes. By then, the world and the hand are drawn. The outlines of glowing entities, the game's post effects (the view through a creeper's eyes, `/posteffect`...) and the GUI are not. The game draws those on top of your finished image, so they always look like in vanilla, and your pack does not have to care about them.

These are errors, reported with the line of the pass:

- Two passes write `scene_color`.
- A pass reads a resource that no pass writes.
- Passes depend on each other in a cycle. The message lists the cycle. Break it with a history resource and `prev:`.
- Nothing reaches the screen: no pass writes `scene_color`, and `final` is not set.
- A pass writes `scene_color`, and `final` is set as well.

Lumaris takes the synchronisation between passes from the same information. A pass waits only for the passes whose results it reads or overwrites. Independent passes may overlap on the GPU.

### 4.2 Jitter

With `jitter` on, the world is drawn with a different offset every frame, smaller than a pixel: a Halton (2, 3) sequence of 8 offsets within ±0.5 pixel. A temporal pass that blends frames then averages several samples per pixel. This is temporal anti-aliasing.

The offset goes only into the projection of the world. The hand, the GUI and the matrices in the frame uniforms are not jittered. `frame.jitter` (§7) gives the offset. While upscaling is on (§4.18), the jitter is always on, has more offsets and includes the hand.

Without a pass that accumulates frames, jitter makes the image shake. Tie it to the option that turns the temporal pass on: `"jitter": "taa"`.

### 4.3 World mode and the game's image

A pack with a terrain pass is in world mode. Then, every frame:

1. The world slot runs: shadow and terrain passes. The terrain pass writes the gbuffer of the pack and the depth of the game.
2. The game draws everything else against that depth, but onto a **transparent** image instead of over its own terrain and sky. It skips its opaque terrain and its sky, and its "improved transparency" setting is ignored.
3. The remaining passes run. For them, `scene_color` is that image, the overlay.

"Everything else" is what your pack does not draw itself:

- entities and block entities
- water and other translucent blocks, unless the translucent pass draws them (§4.8)
- particles, weather, clouds and the block outline, unless its programs draw them (§4.9)
- the cracks of blocks being broken, unless the pack draws them (§4.5)
- the hand, unless the pack draws it (§4.7)

The overlay is premultiplied by its coverage. `a` is how much of the pixel the game covered: 0 where it drew nothing, between 0 and 1 for water, glass or smoke, 1 for an entity. `rgb` is the game's sRGB-encoded colour times `a`. To put the overlay over your own colour in linear space:

```glsl
vec4 o = texelFetch(sceneColor, pixel, 0);
vec3 overlay = o.a > 0.0 ? srgbToLinear(o.rgb / o.a) * o.a : vec3(0.0);
vec3 color = mine * (1.0 - o.a) + overlay;
```

with the usual pair of curves:

```glsl
vec3 srgbToLinear(vec3 c) { return mix(c / 12.92, pow((c + 0.055) / 1.055, vec3(2.4)), greaterThan(c, vec3(0.04045))); }
vec3 linearToSrgb(vec3 c) { return mix(c * 12.92, 1.055 * pow(c, vec3(1.0 / 2.4)) - 0.055, greaterThan(c, vec3(0.0031308))); }
```

With `jitter` (§4.2), the overlay is jittered like the world. Put it over the picture **before** temporal anti-aliasing, not after, or mobs and particles in it tremble.

**The sky.** Where the gbuffer is empty, there is no terrain. Your pack draws its own sky there: from its sky pass (§4.9), from `sky_color`, or from scratch.

**Lighting.** What the game drew is lit by the game, not by your pack. So move things out of the overlay:

- With an entity program (§4.5), the opaque models go into your gbuffer.
- With a hand program (§4.7), the hand does too.
- A translucent pass (§4.8) takes water, other translucent blocks and translucent models.

**The hand in temporal passes.** The hand moves with the camera and is not jittered (except with FSR, §4.18), so do not reproject it like the world:

- Use the current colour where `hand_depth > 0`.
- Leave pixels of the hand out of neighbourhood clamping.
- Mark them in the history, for example in alpha. Otherwise the world pulls the old colour of the hand out of the history when the hand moves.

Without world mode (no terrain pass), `scene_color` is the full image of the game, and your pack works on top of it.

### 4.4 Block groups

```json
"block_groups": {
  "foliage": "#leaves short_grass vine",
  "emissive": ["glowstone torch wall_torch", "somemod:neon_lamp redstone_lamp[lit=true]"]
}
```

Every face of the terrain carries the id of the group its block belongs to: `1 + index` in `block_groups`, or 0 if it is in no group. When a block is in several groups, the first one wins. There can be at most 65535 groups.

Entries are block ids (`namespace:path`) or block tags (`#namespace:path`). You can leave out `minecraft:`. Unknown block ids are logged and ignored, so you can list blocks from mods that may be missing.

Both can be limited to block states, written as in the game's commands: `minecraft:redstone_lamp[lit=true]`, `minecraft:tall_grass[half=upper]`, `#minecraft:candles[lit=true,candles=4]`. If a block of the tag does not have the property, it does not match.

Every shader gets one constant per group, `const int block_<name> = <id>;`. So compare with names rather than numbers: `if (v.blockId == block_foliage)`. Name your groups so that `block_<name>` is not also the id of an option.

The ids are written into the chunk meshes when they are built. So all chunks are rebuilt once when a pack with different groups is loaded, or unloaded.

### 4.5 Entities

With an `entities` program in the terrain pass, your pack also draws the opaque models of the frame:

- mobs, players, armour, armour stands, minecarts
- block entities: chests, signs, beds, banners, heads...
- items in item frames and on the ground, and what mobs hold
- blocks carried by entities

The game then skips them. They write the gbuffer and the game's depth like the terrain, so they hide whatever the game still draws behind them.

**What stays with the game.** These things are drawn into the overlay and lit by the game:

| What | Can your pack take it? |
|---|---|
| Translucent parts of models, the slime's outer layer, the dye and patterns of banners and shields | Yes, with an `entities` program in the translucent pass (§4.8). In the shadow pass, the slime's outer layer casts a solid shadow, like the inner body. |
| Armour trims and decals | no |
| Glowing parts (spider and enderman eyes) and beacon beams | Yes, with [`eyes` and `beams`](#glowing-eyes-and-beams-v1-draft). |
| Surfaces of End portals and gateways | Yes, with [`end_portals`](#end-portals). |
| Cracks of blocks being broken | Yes, with [`cracks`](#cracks-v1-draft). |
| The block outline, particles | Yes, with programs of the translucent pass (§4.9). |
| Enchantment glint, and items with glint | no |
| Animated textures (charged creeper, wither armour) and dissolving models | no |
| Text, name tags, leashes | no |

In the overlay, you can recognise things only by their colour, so keep this list in mind.

**Banners and shields.** The cloth of a banner is white in the gbuffer, whatever its colour. The dye is the first of its patterns, and like the others it is blended over the cloth. A shield with a pattern is the same.

**How it runs.** The program runs inside the render pass of the terrain pass, with the same outputs, inputs (set 1) and depth. Its shaders use `<lumaris_entity.glsl>` (§6.3).

**Ids.** Models carry the id of their entity or block entity type (§4.6). Items that a mob holds or wears get the id of the mob.

Blocks that the game draws as block models get id 0 and a zero normal (§6.3), whoever carries them: falling blocks, blocks moved by pistons, the contents of minecarts, primed TNT, the block an enderman holds, a snow golem's pumpkin, item frames, `block_display` entities. Tell them apart by the texture or by the zero normal.

**The shadow pass.** An `entities` program there draws the same models into `shadow_depth`, and more: models outside the camera's view and the player in first person (§4, `shadow`). It gets entity ids only for models that the terrain pass takes. Without an `entities` program in the terrain pass, every model has id 0 there.

All of this requires world mode (a terrain pass).

#### End portals

The surface of an End portal or an End gateway is a black window with layers of stars. The game draws it with a shader of its own. With an `end_portals` program in the terrain pass, your pack draws these surfaces itself, into its gbuffer and the game's depth. Then they can glow, cast bloom and show whatever you like behind the window:

```json
"gbuffer": {
  "type": "terrain",
  "entities": "shaders/entity.frag",
  "end_portals": "shaders/end_portal.frag",
  "outputs": ["albedo", "normal"]
}
```

It is an entity program (§6.3) and works with or without an `entities` program. The game gives these surfaces nothing but positions, so most fields of `EntityVertex` are constant:

| Field | Value |
|---|---|
| `position` | The point on the surface, relative to the camera. You can work out everything else from it. |
| `normal` | (0, 0, 0): take it from the surface, `normalize(cross(dFdx(position), dFdy(position)))`, turned towards the camera. |
| `entityId` | The group (§4.6) of the block entity type: `end_portal` or `end_gateway`. |
| `color`, `light` | 1 |
| `uv`, `overlay` | (0, 0) and the texel without a flash |

Two textures come from the player's resource pack: `entityTexture` is the game's texture of stars (bright dots on black, it repeats), and `entityOverlayTexture` is its texture of the sky behind them. `entityOverlayColor` has no use here.

For depth, move the point along the view behind the surface before you look up the texture, further for each layer:

```glsl
vec3 view = normalize(position);
vec3 world = position + frame.cameraFract.xyz + vec3(frame.cameraBlock.xyz & 4095);
vec2 behind = world.xz + view.xz / max(abs(view.y), 0.2) * depth;   // for a surface that lies flat
vec3 stars = texture(entityTexture, behind / 4.0).rgb;
```

These are not part of the surface:

- the beam of a gateway, which has a program of its own (below)
- the smoke over a portal
- the light of both, which is in the voxels (§3.5)

The surfaces cast no shadow, and rays (§3.9) do not meet them. Without the program, the game draws them into the overlay.

#### Glowing eyes and beams (v1 draft)

The game draws what glows on a mob, and the beams of beacons and End gateways, at full brightness on top of your picture. They get none of your fog, exposure and bloom. Three programs give them to your pack, each of them optional:

| Program | In the pass | Draws |
|---|---|---|
| `eyes` | `translucent` (§4.8) | The glowing parts of mobs: the eyes of spiders, endermen, phantoms, breezes and the ender dragon, what glows on wardens, creakings and copper golems. |
| `beams` | `terrain` | The solid middle of a beam, into the gbuffer and the game's depth. |
| `beams` | `translucent` | The see-through glow around it. The game shows only its far sides, so it never covers the middle. |

```json
"gbuffer": { "type": "terrain", "entities": "shaders/entity.frag", "beams": "shaders/beam.frag", "outputs": ["albedo", "normal"] },
"translucent": { "type": "translucent", "eyes": "shaders/eyes.frag", "beams": "shaders/beam_glow.frag", "outputs": ["layer"] }
```

What has no program stays with the game, so you can take one half of a beam and leave the other. They are entity programs (§6.3) and work without an `entities` program in the same pass. There is one exception. Eyes lie on the mob, so your pack draws them only if the `entities` program of the terrain pass draws the mob. If it does not, the game draws both.

They cast no shadow, and rays (§3.9) do not meet them.

**In the translucent pass** they are blended like everything there, with premultiplied "over". Write `vec4(light, 0)` to add light to what is behind. They are tested against the depth and do not write it.

**Eyes:**

- They come right after the opaque models and lie exactly on them. So they show only where both vertex shaders use `entityClipPosition` unchanged.
- `entityTexture` is the texture of the eyes; multiply it by `color`. They are cut out at `entityAlphaCutout`.
- On wardens and others, the alpha of `color` is how strongly the part glows at the moment. `light` has no use here.
- `entityId` is the group of the mob (§4.6), so eyes can differ from mob to mob.

**Beams:**

- `entityTexture` is the texture of the beam; multiply it by `color`. That is the colour the stained glass gives it, with an alpha of about an eighth for the glow.
- `uv` already moves: the game runs the texture along the beam.
- `light` is 1, `entityId` is 0, and `normal` is (0, 0, 0): take `entityFaceNormal()`.

#### Cracks (v1 draft)

The cracks of a block that is being broken lie on its faces. The game draws them into its overlay (§4.3), and that goes wrong in several ways. There is no block under them there that they could darken, so they come out black. They stay behind when your pack moves the block (leaves in the wind, §3.7). And they get neither the light of the block nor its fog.

With `cracks` programs, your pack draws them itself. There are two, because translucent blocks are drawn elsewhere, and each is optional:

| Program | In the pass | Draws the cracks on |
|---|---|---|
| `cracks` | `terrain` | Opaque blocks, chests and the like: into the gbuffer, before anything is lit. |
| `cracks` | `translucent` (§4.8) | Translucent blocks: glass, ice, slime. |

```json
"gbuffer": { "type": "terrain", "vertex": "shaders/terrain.vert", "fragment": "shaders/terrain.frag",
             "cracks": { "vertex": "shaders/cracks.vert", "fragment": "shaders/cracks.frag", "writes": ["albedo"] },
             "outputs": ["albedo", "normal"] }
```

They are entity programs (§6.3) and need no `entities` program. `entityTexture` is the picture of the cracks, cut out at `entityAlphaCutout`. They are tested against the depth, pulled a little towards the camera, and do not write it.

**In the terrain pass** they are blended as in the game: the output becomes twice its value times the colour of the cracks, and its alpha stays. Where the picture is middle grey, nothing changes. So name the output with the colour of the block in `writes`, and write the texture as it is. An output with a curve, or one that is lit already, needs a rule of its own: `blend` (§4.10) changes it.

**In the translucent pass** the usual "over" applies. Cracks only darken, so `vec4(0, 0, 0, 1 - 2 * brightness)`, not below 0, comes close to the game. They are drawn before the glass, as in the game.

**What the vertex has:**

- `EntityVertex.blockId` is the block group (§4.4) of the block.
- `light` is the light at the block, whole levels from 0 to 1 and the same for all corners.
- `normal` is (0, 0, 0): take `entityFaceNormal()`. `color` is white and `entityId` is 0.
- `entityBlockCenter()` is the middle of the block.

Without an `entities` program in the terrain pass, the game draws chests, signs and the like itself, later and over their cracks.

A block that a vertex shader moves takes its cracks along when both use the same function:

```glsl
#version 460
#include <lumaris.glsl>
#include <lumaris_entity.glsl>
#include "shaders/wind.glsl"  // vec3 wind(int block, vec3 position, float height), also used by terrain.vert
out vec2 uv;
void main() {
    EntityVertex v = entityVertex();
    uv = v.uv;
    gl_Position = entityClipPosition(wind(v.blockId, v.position, v.position.y - entityBlockCenter().y + 0.5));
}
```

If the function looks at `light`, remember that the terrain has a value of its own in every corner. Where the two may differ by a hair, bring the cracks closer to the camera (`position * 0.998`).

The outline around the block is a program of the translucent pass (§4.9).

### 4.6 Entity groups

```json
"entity_groups": {
  "glowing": "blaze magma_cube",
  "storage": "chest barrel #boat"
}
```

This works like `block_groups` (§4.4). Every vertex of a model carries `1 + index` of the first group that has its type, or 0. Shaders get `const int entity_<name> = <id>;`. There can be at most 65535 groups.

Entries are:

- entity type ids
- block entity type ids (`minecraft:chest`)
- tags (`#namespace:path`), looked up among entity types and block entity types

Unknown ids are logged and ignored.

#### Item groups (v1 draft)

```json
"item_groups": {
  "sword": "#swords",
  "torch": "torch soul_torch lantern"
}
```

Entries are item ids or tags, numbered the same way. `const int item_<name> = <id>;` is the group, and 0 stands for everything else. Unknown ids are logged and ignored. There can be at most 65535 groups.

`player.heldItem` (§7.1) says which group the player holds in each hand. An item can be in a group although it is a block too: `frame.heldLight` (§7) has the block group and the light of a block in the hand.

### 4.7 The hand

With a `hand` program in the terrain pass, your pack draws the first-person hand itself: the bare arm (the player's skin with its outer layer), held items, shields, tridents, maps, carried blocks.

It runs just before the game would draw the hand, after the world and everything the game draws into the overlay. It writes:

- **The outputs of the terrain pass.** They are loaded, not cleared, so pixels of the hand overwrite what the world wrote there.
- **`hand_depth`**, with depth test and writes, as the game does for the hand. The game clears it to 0 just before.

Then two more things happen:

1. Where your pack drew the hand, the game's overlay (`scene_color`) is cleared to transparent. The water, particles or clouds that the game drew there are behind the hand.
2. On top, the game draws what stays with it, tested against the depth of the hand:
   - the enchantment glint
   - items with glint, because in 26.4 one pipeline draws them together with their glint
   - translucent parts, unless the translucent pass has a `hand` program (§4.8)

The hand is always on top, as in the game. Water, particles, clouds and rain that the translucent pass draws (§4.8) never cover a hand drawn by the `hand` program, even if they are closer to the camera.

The program uses `<lumaris_entity.glsl>` (§6.3) exactly like the entity program, so the same shaders can serve both. The differences:

- **Projection.** `entityPass.projection` is that of the hand (`frame.handProjectionMatrix`). It has its own field of view and the near plane at 0.05, and is not jittered except with FSR (§4.18). `entityClipPosition` applies it.
- **Position.** `EntityVertex.position` and `normal` are still relative to the camera, along the axes of the world, with view bobbing. It is as if the hand were in the world right in front of the camera. So you can light it with the same lights and shadow map as the world.
- **Skins** are drawn as cutout (`entityAlphaCutout` 0.1). Semi-transparent pixels of a skin become opaque or vanish.
- **Ids.** Models carry the id of the player's entity type (§4.6), so `entity_groups` can give the hand a material.

**A light in the hand (v1 draft).** The game does not know that a held torch gives light. In a dark room, `EntityVertex.light` of the hand is dark too, however bright your pack makes the room with `frame.heldLight` (§7). With `"hand_light": true` in `pack.json`, the block light of both hands and of what they hold is at least that of the brighter block in them.

- It goes for all of the hand, also for what the game draws itself, such as enchanted items. It works without a `hand` program too.
- A condition ties it to your own held light: `"hand_light": "held_lights"`.
- That the torch itself glows is up to you: `frame.heldLight` has the block groups of both hands.

**The hand in later passes.** After the frame, pixels of the hand are those with `hand_depth > 0`. Their position relative to the camera comes from the projection of the hand, not from that of the world:

```glsl
float hand = texelFetch(handDepth, pixel, 0).r;
vec4 view = hand > 0.0
    ? frame.handProjectionMatrixInverse * vec4(uv * 2.0 - 1.0, hand, 1.0)   // no jitter to remove
    : frame.projectionMatrixInverse * vec4(unjitteredUv * 2.0 - 1.0, depth, 1.0);
vec3 relative = (frame.viewMatrixInverse * vec4(view.xyz / view.w, 1.0)).xyz;
```

The hand is not drawn into the shadow map: it would shadow the world from a position it does not really have. Without a hand program, the game draws the hand into the overlay, lit by the game.

### 4.8 The translucent pass

```json
"translucent": {
  "type": "translucent",
  "fragment": "shaders/translucent_terrain.frag",
  "entities": "shaders/translucent_entity.frag",
  "hand": "shaders/translucent_hand.frag",
  "inputs": ["lit", "scene_depth", { "resource": "shadow_depth", "compare": true }, "sky_color"],
  "outputs": ["translucent", "translucent_depth"]
}
```

In this pass, your pack draws the translucent geometry of the frame itself, with forward shading. The game then leaves it out of the overlay. Three kinds of geometry can go here:

- the translucent layer of the terrain: water, plain, stained and tinted glass and their panes, ice, slime and honey blocks, nether portals, redstone dust
- optionally, translucent models
- optionally, translucent parts of the hand

A pack can have at most one translucent pass, and it needs a terrain pass (world mode). It runs after the frame, like a fullscreen pass, and its inputs and outputs decide the order. So it can read your lit opaque world, `scene_depth`, `sky_color`, `shadow_depth` and `hand_depth`.

**Colour outputs** are resources of your pack at scale 1.0, not `scene_color`. They are cleared to transparent (0) every frame. Every fragment is blended into all of them with premultiplied "over": `result = src.rgb + dst.rgb * (1 - src.a)`, and the same for alpha. So write premultiplied colour (`color * alpha, alpha`). Together the outputs form a translucent layer, and a later pass puts it over your image (`mine * (1 - layer.a) + layer.rgb`).

**`translucent_depth`** is optional. List it if later passes should read it: it has the depth of the nearest water or glass, for example for TAA reprojection or fog over water.

Listed or not, the pass tests against its own copy of `scene_depth` and writes it, as the game does for translucent geometry. That copy has the opaque world, everything the game drew, the hand, and the mostly opaque pixels of translucent models. Lumaris writes those pixels of models at the end of the terrain pass, with the same transform as `entityClipPosition` and a tiny bias away from the camera. So the models that this pass draws still pass the test, as long as their vertex shader uses `entityClipPosition` unchanged.

**What is drawn, in the game's order:**

1. **Translucent models** (`entities` program, `<lumaris_entity.glsl>`): translucent parts of entities, the outer layers of slimes and players, translucent items (stained glass and ice as items, in item frames or on the ground), translucent blocks carried by entities. `entityAlphaCutout` is 0.1.

   Before all of them come the dye and the patterns of banners and shields (0.004, no depth written), if the terrain pass has an `entities` program, which draws their cloth. They lie exactly on the cloth, so they show only where both vertex shaders use `entityClipPosition` unchanged.
2. **The translucent terrain** (the pass's vertex and fragment shaders, `<lumaris_terrain.glsl>`), sorted back to front per section as the game sorts it, with Sodium too. `terrainAlphaCutout` is 0.1.

   Back faces are culled as in the game. The game draws the top of water twice, facing up and facing down. So a water face that faces down is seen from under water. The terrain is drawn only on frames where the terrain pass drew the opaque terrain.
3. **Translucent parts of the first-person hand** (`hand` program): held stained glass, the patterns of a shield, translucent skin pixels... They have the projection of the hand, as in §4.7. They are tested against `hand_depth` without writing it, and go into the same outputs (not `translucent_depth`). Mark them in an output of their own if a temporal pass should leave them alone.

The programs for models and the hand use the same `<lumaris_entity.glsl>` uniforms as in §4.5 and §4.7, so you can use the vertex shader of the gbuffer again.

**Water that refracts.** The lit world that the pass reads does not contain the translucent things drawn before the current fragment. So water that shows a refracted image of the world with alpha 1 hides the glass under it. Write such water as `(color - k * lit, 1 - k)` instead, where `k` is how much of what is behind the water still shows. Then the earlier layer stays visible through it.

**Surfaces behind a wall.** A shader with `discard` runs also where the opaque world hides the surface, because the GPU can only test the depth after it. For water with shadows and reflections, that is the whole price of a lake behind a wall. Give `scene_depth` as an input and leave before the expensive part, but after the surface's own textures (they need the neighbouring pixels):

  ```glsl
  if (albedo.a < terrainAlphaCutout || gl_FragCoord.z < texelFetch(sceneDepth, ivec2(gl_FragCoord.xy), 0).r) discard;
  ```

Do not do this in the `hand` program: the hand has a projection and a depth of its own. `layout(early_fragment_tests) in;` is no replacement, because with it the holes of glass write their depth too.

**What is missing.** Boats do not hide the water inside them, and translucent models cast no shadows. Particles, clouds and weather stay in the overlay over the water, unless the pass has programs for them (§4.9). Without a translucent pass, or without the `entities` / `hand` program, the game draws those things into the overlay.

### 4.9 The game's sky, particles, weather and clouds

Your pack can draw these with its own shaders from the game's own geometry: what the game would draw this frame, recorded instead of drawn. One shader header, `<lumaris_game.glsl>` (§6.4), covers all of them.

**Sky pass.**

```json
"sky": { "type": "sky", "fragment": "shaders/sky.frag", "outputs": ["sky"] }
```

A pack can have at most one, and it needs a terrain pass (world mode). It runs in the world slot, ordered with the shadow and terrain passes by inputs and outputs (§4.1), so the terrain pass may read it.

It draws the elements of the game's sky in the game's order, each with the game's own blending:

| Element | Colour | Alpha |
|---|---|---|
| The sky dome (`GAME_SKY_DISC`) | replaces | replaces |
| The sunrise and sunset glow | blended by alpha | put over: `a + dst * (1 - a)` |
| The sun and the moon, the stars | added | stays as it is |
| The end sky | blended by alpha | put over: `a + dst * (1 - a)` |
| The flash in the end sky | added | stays as it is |

So alpha is coverage, and things that only add light leave it alone. There is no depth test.

The flash comes as `GAME_CELESTIAL`, like the sun and the moon. If your pack leaves those out to draw its own, let the flash through while `frame.endFlash.w > 0.0`, or draw it too.

Outputs are resources of your pack, not `scene_color`. A scale of 1.0 works best, because the sky is drawn with the projection of the world. They are cleared to 0 every frame, so alpha stays 0 where the game draws nothing:

- below the horizon, where the game shows the fog colour. Fill it with `frame.fogColor`.
- on frames where the game draws no sky at all: under water or lava, with blindness, in thick fog

Near the horizon, the game fades the dome into the fog colour. This is not applied here. Mix towards `frame.fogColor` in the shader where you want it; `frame.fogEnd.x` is where the game's fade ends.

**Translucent pass programs.** A translucent pass (§4.8) can have four more programs, each `{ "vertex": ..., "fragment": ... }`:

| Field | Draws |
|---|---|
| `particles` | The game's particles: the textured quads of smoke, flames, splashes, dust... Opaque ones (`GAME_PARTICLE_OPAQUE`) come first, before translucent models. Translucent ones (`GAME_PARTICLE_TRANSLUCENT`) come after the translucent terrain. |
| `clouds` | The clouds, after translucent particles. The vertex shader gets each face's position, normal and the game's cloud colour. |
| `weather` | Rain and snow, last. |
| `outline` | v1 draft: the lines around the block the player aims at, before the translucent terrain, or after it if the block itself is translucent ([below](#the-block-outline-v1-draft)). |

They are drawn into the outputs of the translucent pass, with the same premultiplied "over" blending, and tested against its `translucent_depth`. Particles and clouds write that depth, as in the game. Rain, snow and the outline do not. Without one of these programs, the game draws that category into the overlay.

**Clouds** reach far beyond the render distance. The game fades their alpha to 0 at `frame.fogEnd.y` and gives them no fog colour. So if your pack applies its render-distance fog to them, it loses all distant clouds.

To draw clouds in a pass of your own instead, keep the game's out with `hide` (§2). With a condition the player can choose: `"hide": { "clouds": "clouds != game" }`.

**Not covered.** These stay with the game: particles drawn as models (item pickups, the elder guardian), the world border, and the glint of enchanted items. Beacon beams and the cracks of blocks have programs of their own (§4.5).

#### Kinds of particles (v1 draft)

```json
"particle_groups": {
  "smoke": "smoke large_smoke campfire_cosy_smoke campfire_signal_smoke",
  "fire": "flame soul_fire_flame lava",
  "water": "splash rain falling_water dripping_water"
},
"hide": { "particle_smoke": "own_smoke" }
```

Entries are particle ids as in the game's `/particle` command. You can leave out `minecraft:`. A kind belongs to the first group that has it. Unknown ids are logged and ignored, so you can list particles from mods that may be missing. There can be at most 255 groups.

Every shader gets a constant per group, `const int particle_<name> = <id>;`. In the `particles` program, a vertex has two ids (§6.4):

- `GameVertex.particleId` is the group of the particle, 0 for none.
- `GameVertex.blockId` is the block group (§4.4) of the block it is a piece of. The crumbs of a block that is mined or broken are the kind `block`.

With the built-in vertex shader they are `flat in int particleId` and `flat in int blockId`. The two share 16 bits: `(particle groups + 1) × (block groups + 1)` up to 65536 always fits. Block groups past that read as 0.

**Hiding a kind.** `"particle_<name>"` in `hide` keeps the group out of the picture, whether the game or your pack draws the particles. The game still moves them, and an emitter still makes its particles. But their quads are neither built nor drawn, which is cheaper than `discard`. Together with the list of [new particles](#new-particles), this is how a pack replaces a kind with its own.

#### The block outline (v1 draft)

```json
"translucent": { "type": "translucent", "fragment": "shaders/water.frag", "outline": "shaders/outline.frag", "outputs": ["layer"] }
```

With an `outline` program, your pack draws the outline of the block the player aims at: in its own colour, with a glow, dashed, or moved along with a block that sways in the wind. The game decides when there is one, and leaves its own out.

```glsl
#version 460
#include <lumaris.glsl>
#include <lumaris_game.glsl>
in vec4 color;
in vec2 uv;
out vec4 layer;
void main() {
    float dash = step(fract(uv.x * 8.0), 0.6);
    layer = vec4(vec3(0.1, 0.8, 1.0), 1.0) * dash * color.a;
}
```

| Name | Meaning |
|---|---|
| `color` | What the game would draw with: black with an alpha of 0.4. |
| `uv.x` | How far along the line the point is, in blocks. |
| `uv.y` | Where it is across the line, 0 to 1. |
| `normal` | Which way the line goes. |
| `blockId` | The block group (§4.4) of the block. |
| `light` | The light at the block. |
| `gameBlockCenter()` | The middle of the block, relative to the camera. |

- **High contrast.** With this accessibility setting, the program runs twice: for a wide opaque black outline, and for a narrow cyan one over it. Keep the colours then.
- **Width.** Every line is a strip as wide as the game draws it. `gameClipPosition` turns it towards the camera and gives it its width, so a vertex shader only has to move `position`. For another width, write `gl_Position = gameLinePosition(v.position, v.normal, 2.0 * gameLineWidth());`. Both work in the vertex shader only, not in a geometry shader.
- **Depth.** The outline is tested against the depth and does not write it.

### 4.10 What a program writes, and blending

Two optional fields say what a program does with the colour outputs of the pass. They go into a pass, for its own `vertex`/`fragment`, and into every program inside one (`entities`, `hand`, `cracks`, `translucent`, `particles`, `clouds`, `weather`, `outline`...):

```json
"translucent": {
  "type": "translucent",
  "vertex": "shaders/water.vert", "fragment": "shaders/water.frag",
  "blend": { "water_data": "off" },
  "particles": { "vertex": "shaders/game.vert", "fragment": "shaders/particles.frag", "writes": ["layer"], "blend": "add" },
  "outputs": ["layer", "water_data"]
}
```

- **`writes`**: the outputs that the program writes. The others keep what they have, whatever the shader does. Without this field, it writes all of them. Locations do not move: `layout(location = i)` is always `outputs[i]` of the pass.
- **`blend`**: one rule for all outputs, or an object with a rule per output. Outputs that the object leaves out follow the pass. A rule is a word or four factors.

| Rule | Result (`src` is the shader's value, `dst` what the output holds) |
|---|---|
| `"off"` | `src` |
| `"over"` | premultiplied: `src + dst * (1 - src.a)` |
| `"alpha"` | `src.rgb * src.a + dst.rgb * (1 - src.a)`, alpha like `"over"` |
| `"add"` | `src + dst` |
| `"multiply"` | `src * dst` |
| `"min"`, `"max"` | the smaller or larger value, per channel |
| `["src_alpha", "one", "zero", "one"]` | `src.rgb * F0 + dst.rgb * F1`, `src.a * F2 + dst.a * F3` |

Factors: `zero`, `one`, `src_color`, `one_minus_src_color`, `dst_color`, `one_minus_dst_color`, `src_alpha`, `one_minus_src_alpha`, `dst_alpha`, `one_minus_dst_alpha`, `src_alpha_saturate`.

If your pack says nothing, the rule depends on the pass:

| Where | Rule |
|---|---|
| `translucent` passes | `"over"` |
| `sky` passes | the game's blending of each element (§4.9) |
| `cracks` in a terrain pass | the game's blending of cracks (§4.5) |
| everything else | `"off"` |

`fullscreen` passes take `blend` too. This is the way to add light to an image that an earlier pass wrote (§4.1).

Integer outputs cannot be blended. A translucent pass can still write one with `"off"`, for example a material id of the nearest water.

If the outputs of one program have different rules, the pack needs the GPU feature `independent_blend` (§6.5). Practically every desktop GPU has it. Without it, the pack is refused with a message.

### 4.11 Passes that depend on options and dimensions

`"enabled"` says when a pass runs, or a program inside one (`entities`, `hand`, `particles`, `weather`, `clouds`, a shadow pass's `translucent`). Its value can be a condition. These take the same conditions: `hide` (§2), `color` and `shape` of `world_voxels` (§3.5), and `needs` of an option (§5).

```json
"bloom_down": { "type": "compute", "enabled": "bloom && bloom_strength > 0", ... },
"gtao":       { "type": "compute", "enabled": "ao == gtao || ao == gtao_half", ... },
"voxelize":   { "type": "compute", "enabled": "colored_light && feature.fragment_stores", ... },
"clouds":     { "type": "fullscreen", "enabled": "dimension == default && !(clouds == off)", ... }
```

| In a condition | Meaning |
|---|---|
| `bloom` | a `bool` option that is on |
| `ao == gtao`, `ao != off` | the value of an `enum` option |
| `steps >= 4` | an `int` or `float` option against a number: `==`, `!=`, `<`, `<=`, `>`, `>=` |
| `dimension == nether`, `dimension != default` | the dimension group (below) |
| `feature.geometry_shaders` | an optional GPU feature (§6.5) that is on |
| `upscaling` | the world is drawn smaller than the window and enlarged (§4.18); an option of the pack with this id wins |
| `temporal_upscaling` | the same, and the upscaler averages frames itself, so the pack's own temporal anti-aliasing should not (§4.18) |
| `!a`, `a && b`, `a \|\| b`, `( )` | not, and, or; `&&` binds tighter than `\|\|` |

Conditions are worked out when the pack loads, so changing an option that a condition uses reloads the pack. Dynamic options are not allowed in conditions.

Passes that are off are removed before Lumaris works out the order, and their shaders are skipped. The manifest is still checked as a whole. So a pack may have several `terrain`, `shadow`, `translucent` or `sky` passes, as long as at most one of each is on at a time.

**Single inputs and outputs.** An entry of `inputs`, `outputs` or `storage` that is written as an object takes `"enabled"` too. While it is false, the pass does without it, so the shader must not declare it (use a macro). A resource that nothing reads or writes then takes no memory:

```json
"gbuffer": {
  "type": "terrain", "fragment": "shaders/gbuffer.frag",
  "outputs": { "albedo": "gbuffer_albedo", "surface": { "resource": "gbuffer_surface", "enabled": "feature.specular_maps" } }
}
```

**Reading from a pass that is off.** A pass that reads the output of a disabled pass still runs. If another enabled pass writes the same resource, it reads that. Otherwise it gets the first of these that applies:

- **`bypass` on the disabled pass.** `"bypass": { "<output>": "<input>" }` names one of that pass's own inputs, and readers get that instead. This suits filters that take an image and return a changed one. With depth of field off, whoever reads `dof` reads `lit`, and nothing is copied. `final` follows it as well.

  ```json
  "dof": { "type": "fullscreen", "enabled": "dof", "bypass": { "dof": "lit" }, "inputs": ["lit", "scene_depth"], "outputs": ["dof"], "fragment": "dof.frag" }
  ```

- **The `clear` value of the resource,** or zeros if it has none. No bloom is black, no ambient occlusion is `"clear": [1]`. Resources with `"size": "shadow"` are white.

  Such an image has only one pixel and takes no video memory to speak of, as long as shaders read it with `texture` and the like. With `texelFetch`, `textureSize` or as a storage image it keeps its size.
- **`shadow_depth`** of a disabled shadow pass shadows nothing (1.0 everywhere), and `frame.shadowCascadeCount` is 0.

`translucent_depth` has no such value: reading it needs a translucent pass.

**Dimensions.** `"dimensions"` in `pack.json` names groups of dimensions by their ids. Every dimension that is not listed, also those of mods, belongs to the group `default`:

```json
"dimensions": { "nether": "the_nether", "end": "the_end" }
```

Conditions compare `dimension` with a group. Shaders get:

- the constants `dimension`, `dimension_default` and `dimension_<name>`: `if (dimension == dimension_nether)`
- the macro `LUMARIS_DIMENSION_<NAME>` of the current group: `#ifdef LUMARIS_DIMENSION_NETHER`

When the player enters a dimension of another group, the pack is loaded again for it. Only shaders that look at one of these names, themselves or in a file they include, are compiled again. Without `dimensions`, a pack is the same everywhere and is not reloaded.

### 4.12 Biome groups

```json
"biome_groups": {
  "arid": { "biomes": "desert #is_badlands #is_savanna", "fade": 30 },
  "swamp": "swamp mangrove_swamp"
}
```

You can have up to 16 groups of biome ids and tags. `biomeWeight(biome_arid)` (from `<lumaris.glsl>`) is 1 while the camera is in a biome of the group and 0 elsewhere, and fades between them. `fade` is the time in seconds (default 5) after which about two thirds of a change have arrived.

Tags are the ones the client knows. Ids that do not exist match nothing.

### 4.13 Geometry and tessellation shaders

Programs that draw geometry (terrain, entities, the hand, shadow programs, sky, particles, weather, clouds) may have more shaders between the vertex and the fragment shader:

```json
"gbuffer": {
  "type": "terrain", "enabled": "feature.tessellation",
  "vertex": "terrain.vert", "tess_control": "terrain.tesc", "tess_evaluation": "terrain.tese", "geometry": "terrain.geom", "fragment": "terrain.frag",
  "outputs": ["albedo"]
}
```

- **GPU features.** `geometry` needs `geometry_shaders`. `tess_control` and `tess_evaluation` always come together and need `tessellation` (§6.5). Where the feature is missing, the pack is refused. So give such a pass an `enabled` condition and a simpler pass for the other GPUs, or name the feature in `requires`.
- **Geometry shaders** read `layout(triangles) in`. Blocks are quads, drawn as two triangles; `gl_PrimitiveIDIn / 2` is the quad within a draw.
- **Tessellation.** Patches are triangles, so they have three vertices. In the evaluation shader, `layout(triangles, ..., ccw) in` keeps the winding of the original triangle (as in OpenGL). `cw` turns it inside out, and back faces are culled. Sky, particle, weather and cloud programs cannot be tessellated.
- **Position.** The last shader before the fragment shader sets `gl_Position`. `terrainClipPosition`, `entityClipPosition` and `gameClipPosition` are available in all stages, so the vertex shader can hand on the position relative to the camera. `terrainVertex()` and its siblings stay in the vertex shader.
- **Checks.** Each shader is checked against the one before it: locations, types and `patch`.
- **Macros:** `LUMARIS_GEOMETRY_SHADER`, `LUMARIS_TESS_CONTROL_SHADER`, `LUMARIS_TESS_EVALUATION_SHADER`.

Geometry shaders are slow on most GPUs, even when they do nothing. For writing voxels, a vertex or fragment shader with `storage` does the same job faster.

### 4.14 Repeating a pass and selecting mip levels (v1 draft)

Add `"repeat": 3` to a fullscreen or compute pass to run it three times in a row. You can also give the id of a non-dynamic `int` option or a calculation (§5.4). A number you write must be between 1 and 64, and option values are clamped to this range. To skip the whole pass, use `enabled`.

Every shader of a pass with `repeat` gets two integers, even for a count of one. `lumaris_iteration` starts at zero, and `lumaris_repeat` is the total count.

A repeated pass can build a result up with blending, or update storage in place. Lumaris puts barriers between iterations that depend on each other. Clears and history swaps still happen once per frame. Inputs stay bound to the resources you chose: there is no hidden ping-pong. F7 shows the total time of the pass.

**Example.** A compute filter builds three smaller levels, then a fullscreen shader blends them back into the larger ones. The `seed` shader writes level zero. The other two shaders keep the names `src` and `dst` throughout.

```json
"resources": {
  "bloom": { "format": "rgba16f", "mipmaps": "manual" }
},
"passes": {
  "seed": { "inputs": ["scene_color"], "outputs": ["bloom"] },
  "down": { "repeat": 3, "inputs": { "src": "bloom[i]" }, "outputs": { "dst": "bloom[i+1]" } },
  "up": { "repeat": 3, "inputs": { "src": "bloom[r+1]" }, "outputs": { "dst": "bloom[r]" }, "blend": "add" }
},
"final": "bloom"
```

| Iteration | `down` reads → writes | `up` reads → writes |
|---|---|---|
| 0 | 0 → 1 | 3 → 2 |
| 1 | 1 → 2 | 2 → 1 |
| 2 | 2 → 3 | 1 → 0 |

For example, `shaders/down.comp` can sample the centre of each destination texel with linear filtering. Replace the sample with a filter of your own.

```glsl
#version 460
layout(local_size_x = 8, local_size_y = 8) in;
uniform sampler2D src;
uniform writeonly image2D dst;

void main() {
    ivec2 p = ivec2(gl_GlobalInvocationID.xy);
    if (any(greaterThanEqual(p, imageSize(dst)))) return;
    vec2 uv = (vec2(p) + 0.5) / vec2(imageSize(dst));
    imageStore(dst, p, textureLod(src, uv, 0.0));
}
```

**Choosing a level.** In `inputs`, `outputs` and image `storage`, `"bloom[2]"` selects a fixed level, with or without `repeat`. Level 0 is the original size. Each step halves every dimension, rounding down to at least 1, and for 3D images the depth too. A 13×9 image has levels 13×9, 6×4, 3×2 and 1×1.

With `repeat`, `i` counts up from 0, and `r` counts down from `lumaris_repeat - 1`. You can add a whole number that is not negative, as in `i+2`. The long form lets you set other fields too: `{ "resource": "bloom", "mip": "r+1", "filter": "nearest" }`. In `blend` and `bypass`, use the base name.

**Reading.** A sampler sees its selected level as LOD 0, so use `textureSize(src, 0)` or `texelFetch(src, p, 0)`. A plain input sees the whole chain. You can also select a level from automatic mipmaps or history, for example `"prev:bloom[1]"`.

**Writing.** To choose the level you write, the image of your pack needs `"mipmaps": "manual"`. This works with integer formats too. File textures, atlases, shadow-sized targets, buffers and built-in resources cannot be manual chains.

- Outputs and storage images default to level 0. A write leaves the other levels alone, so fill every level you want to sample.
- A resource clear covers every level. `final` shows level 0.
- All fullscreen outputs must have the same base size and select the same level. The viewport follows that level.
- A compute dispatch follows the selected level of the first output, unless you give `invocations`.
- Geometry passes keep their colour outputs at level 0.

**Levels that do not exist.** For a resource with a fixed `size` or from a file, every selected level must exist. A resource that follows the screen has fewer levels in a small window, and there the pack keeps running:

- A repetition, or a pass without `repeat`, that would write a missing level is skipped.
- Reading a missing level gives the smallest one there is. If that is the very level the repetition writes, it is skipped too.
- `lumaris_iteration` and `lumaris_repeat` keep their values.

In the example above, `down` stops at the smallest level and `up` starts there.

**Reading and writing the same chain.** Writers of a chain run in the order of the manifest (§4.1). If a pass samples its own target, it must select a single input level that differs from the destination on **every** iteration. The whole chain as input would overlap every destination. Use different shader names for the two bindings. Each resource can have at most one output or storage binding per pass.

### 4.15 Drawing geometry from compute buffers (v1 draft)

A `fullscreen` pass with a vertex shader of its own can draw triangles of any shape. Give `draw` the number of vertices per instance (a multiple of three) and, if you like, the number of instances. The default is `[3, 1]`.

Each count is a positive integer or the id of an `int` option that is not dynamic. The product must fit in 16,777,216 vertices per draw. Counts are fixed when the pack loads, unless they come from a buffer (§4.16). To skip a slot, put all its vertices outside the clip volume.

For example, make 256 quads in a compute pass. Each has six positions in clip space, 16 bytes each. Both passes declare `layout(std430) buffer quads { vec4 positions[]; };`. The one that reads gets `readonly` by itself.

```json
"resources": { "quads": { "buffer": 24576 }, "color": { "format": "rgba16f", "clear": true } },
"passes": {
  "generate": { "invocations": [256], "storage": ["quads"] },
  "particles": {
    "draw": [6, 256], "storage": [{"resource":"quads", "access":"read"}],
    "outputs": ["color"], "blend": "add"
  }
}
```

In `generate.comp`, invocation `i` fills `positions[6*i]` through `positions[6*i+5]`. In `particles.vert`, use `gl_Position = positions[6 * gl_InstanceIndex + gl_VertexIndex];`. Both indices start at zero. For billboards you can store just the centre and the size, and expand the six corners in the vertex shader.

Lumaris puts the pass that writes the buffer before the one that draws, and makes the data visible to the vertex shader. Nothing is read back to the CPU.

The pass has no vertex attributes, no face culling and no depth attachment. To hide particles behind blocks, bind `scene_depth` and discard fragments whose `gl_FragCoord.z` is smaller than the sampled depth (reversed Z). Draw into a layer of its own with a clear value, or blend over what an earlier pass wrote.

#### Generated geometry in the world passes

A fullscreen pass draws over the finished image. Some geometry should be part of the world instead: grass blades, pebbles, leaf litter, rain splashes, debris. For this, give a `terrain`, `translucent` or `shadow` pass a `generated` program.

It draws into the same targets as the terrain of the pass, with the game's depth test and depth write. So it hides blocks and entities and is hidden by them. In the terrain pass it lands in the gbuffer like terrain. In the shadow pass it casts shadows in every cascade.

```json
"gbuffer": {
  "type": "terrain", "vertex": "terrain.vert", "fragment": "terrain.frag", "outputs": ["albedo", "normals"],
  "storage": [{ "resource": "blades", "access": "read" }],
  "generated": { "vertex": "grass.vert", "fragment": "grass.frag", "draw": { "buffer": "blade_count", "max": [393216] } }
},
"shadows": {
  "type": "shadow", "vertex": "shadow.vert", "fragment": "shadow.frag", "outputs": ["shadow_depth"],
  "storage": [{ "resource": "blades", "access": "read" }],
  "generated": { "vertex": "grass_shadow.vert", "draw": { "buffer": "blade_count", "max": [393216] } }
}
```

| Field | Meaning |
|---|---|
| `vertex` | Required. Makes the vertices from `gl_VertexIndex`, `gl_InstanceIndex` and the storage of the pass. It has no vertex inputs. |
| `fragment` | Required in terrain and translucent passes. In a shadow pass without one, only depth is written. |
| `geometry`, `writes`, `blend`, `enabled` | As for the pass's other programs (§4.10, §4.11, §4.13). |
| `draw` | `[vertices]` or `[vertices, instances]` (§4.15), or counts from a buffer (§4.16). |

Its shaders see `#define LUMARIS_GENERATED` and include `<lumaris_terrain.glsl>` as usual. The header then leaves out the vertex inputs of the terrain and `terrainVertex()`. It keeps `terrainClipPosition()`, the atlas, the lightmap and the uniforms.

Positions are relative to the camera, and `gl_Position = terrainClipPosition(position)` gives the same depth as terrain. In the shadow pass, `terrainClipPosition` uses the cascade being drawn. Triangles are drawn from both sides, without culling.

**When it draws:**

- in the terrain pass: after terrain and entities
- in the translucent pass: after translucent terrain and before translucent particles. It blends like the pass (`over`, unless `blend` says otherwise).
- in the shadow pass: after the opaque terrain and entities of each cascade

**Cull it yourself.** Your pack makes this geometry, so Sodium and the game's own culling do not see it. Cull it in the compute pass that fills the buffer, and count what is left. For the camera, test against `frame.projectionMatrix * frame.viewMatrix`. For the shadow cascades, test against `frame.shadowCascadeViewProjection`. Both take positions relative to the camera.

Iris has no equivalent. Packs there make grass out of the terrain's own vertices in geometry shaders, so it grows only where blocks are.

### 4.16 Counts from the GPU (v1 draft)

Sometimes only a shader knows how much work there is: how many screen tiles need it, how many entities are near a light, how many grass blades survived culling. A compute pass can take the size of its dispatch from numbers that a shader wrote into a buffer this frame. A pass with `draw` can take its vertex and instance counts from there. Give an object instead of the array:

```json
"resources": { "tiles": { "buffer": "4 + 4 * ceil(screen_width / 16) * ceil(screen_height / 16)", "clear": true } },
"passes": {
  "classify": { "invocations": ["ceil(screen_width / 16)", "ceil(screen_height / 16)"], "storage": ["tiles"] },
  "clouds": { "workgroups": { "buffer": "tiles", "max": ["ceil(screen_width / 16) * ceil(screen_height / 16)"] }, "storage": [{ "resource": "tiles", "access": "read" }], "outputs": ["cloud_color"] }
}
```

| Field | Meaning |
|---|---|
| `buffer` | A buffer of the pack (§3.4), or `world_entities` or `world_particles` (their first number is the count of entries). |
| `offset` | Byte offset of the first count, a multiple of 4. Default 0. |
| `max` | The largest value of each count: a number, the id of an `int` option or a calculation (§5.4). The length of this list says how many `uint`s are read. For `invocations` and `workgroups` it is 1 to 3 (x, y, z; missing ones are 1). For `draw` it is 1 or 2 (vertices, instances; one instance when missing). |

Write the counts as `uint`s, for example with `atomicAdd` while you append to a list.

**Under `invocations`** they count invocations, for a list with one item per invocation. Lumaris divides by the shader's `local_size` and rounds up, so you need no second pass that computes groups. The dispatch then has up to a whole workgroup more invocations than the count. So test the index against `min(count, max)`, or the length of your list.

**Under `workgroups`** they count workgroups, for a list with one item per workgroup. The tiles in the example above are such a list. There, the 64 invocations of an 8×8 workgroup shade one tile of 16×16 pixels at half resolution (`list[gl_WorkGroupID.x]`).

**In a `draw`**, the vertex count is rounded down to a multiple of 3.

**Safety.** Before the pass, a small compute shader of Lumaris reads the counts, clamps each to `max` and writes the command into a buffer of its own. A wrong count, a buffer that was not cleared or garbage in it can at worst start `max` worth of work. It can never hang the GPU. Nothing is read back to the CPU.

**Order.** The passes that write the buffer run before the pass that takes counts from it (§4.1). With `repeat`, every repetition reads the counts again. So a pass can work through a queue that the previous repetition filled.

Iris has a similar indirect dispatch. Its buffer holds workgroup counts and is used as written. It has no indirect draw.

### 4.17 Passes that do not run every frame (v1 draft)

Much of what a pack computes changes slowly: a weather map, a sky lookup table, a noise volume, the shadow of clouds far away. A fullscreen or compute pass with `update` runs only when it is due. In the other frames, what it wrote last time stays.

```json
"cloud_noise":   { "type": "compute", "compute": "noise.comp", "outputs": ["noise_3d"], "update": "once" },
"weather_map":   { "type": "compute", "compute": "weather.comp", "outputs": ["weather"], "update": { "every": 60, "weather": 0.05 } },
"sky_lut":       { "fragment": "sky_lut.frag", "outputs": ["sky_lut"], "update": { "sun": 0.25, "weather": 0.02, "every": 120 } },
"light_volume":  { "type": "compute", "compute": "light.comp", "invocations": [64, 64, 64], "storage": ["light_grid"], "update": { "world": true, "moved": 4 } }
```

`"once"` runs the pass only when it must (below). The object gives triggers, and the pass runs when any one of them fires:

| Trigger | Runs again when |
|---|---|
| `every` | this many frames passed since it last ran (1–1024, or an `int` option). `"every": 2` halves its cost. |
| `moved` | the camera moved this many blocks from where it was when the pass last ran. |
| `turned` | the view direction turned this many degrees. |
| `sun` | the direction of the sun (and with it the moon) changed this many degrees. |
| `weather` | rain or thunder strength (0–1) changed by this much. |
| `world` | blocks inside `world_voxels` (§3.5) changed, or the volume moved with the camera. Needs `world_voxels`. |

Each trigger is a number, the id of an option or a calculation (§5.4).

The pass also runs, whatever its triggers say:

- **When what it wrote is gone or about another place.** This is in the first frame of the pack, after the window or render scale changes, after a teleport or a move to another dimension, and whenever the images are reset.
- **After a setting changes** in the game (§5).
- **Together with a pass it depends on.** It runs in the same frame as another pass with `update` whose results it reads. If `sky_lut` above takes `weather` as an input, it runs whenever `weather_map` does. Passes that run every frame do not count. So a pass that reads `scene_depth` and has `every: 4` sees a depth up to 3 frames old.

What such a pass writes must keep its contents between runs. Lumaris checks this when the pack loads:

- It is the only pass that writes each of its outputs and storage.
- Those have no `clear` and no `history`.
- They are resources or buffers of your pack. It cannot write `scene_color`.

It can read any inputs and storage.

**How old the result is.** In shaders, `frame.age.<pass>` is an `int`:

- 0 in a frame the pass runs, otherwise the number of frames since it last ran
- -1 for a pass with `update` that is turned off or not used

With it, a shader that reads the cached result can blend in what is new, or extrapolate. For example, it takes cloud shadows computed with `every: 4` and moves them by the wind for the frames they are old. Such a pass needs a name that shaders can use (letters, digits and `_`).

In the F7 overlay, the time of the pass is near zero in the frames it is skipped.

Iris has no equivalent: a program is on or off for the whole session. So packs either compute everything each frame, or keep their own frame counters in buffers and still pay for the dispatch.

### 4.18 Upscaling (v1 draft)

With an `upscale` pass in your pack, the player can have the world drawn smaller than the window. Most of a frame then costs less. The interface, the outlines of entities and the passes after that point keep the full size of the window.

```json
"resources": { "lit": "rgba16f", "upscaled": "rgba16f", "bloom": { "format": "rgba16f", "scale": 0.5 }, "screen": "rgba8" },
"passes": {
  "lighting":  { "inputs": ["gbuffer_albedo", "scene_depth"], "outputs": ["lit"] },
  "upscale":   { "type": "upscale", "inputs": { "color": "lit" }, "outputs": ["upscaled"] },
  "bloom":     { "inputs": ["upscaled"], "outputs": ["bloom"] },
  "composite": { "inputs": ["upscaled", "bloom"], "outputs": ["screen"] }
},
"final": "screen"
```

The pass has no shaders. The player chooses what it runs:

| Upscaler | What it does | The pack's temporal anti-aliasing |
|---|---|---|
| Simple | A plain bilinear stretch. It hardly costs anything and runs on every GPU, but the picture is soft. | stays on, at the smaller size |
| FSR 3.1 | Builds the picture for the window from this frame and what it kept of earlier ones, smooths edges on the way and sharpens the result. | off, FSR averages the frames |

- **`color`** is the lit picture, before bloom and tone mapping: an image of your pack with `scale` 1.0 and a format that holds colours.
- **The output** is another such image, without `history`, `clear` and `mipmaps`.
- A pack has at most one upscale pass.

Lumaris gives FSR what else it needs: the depth and the [motion vectors](#37-motion-vectors-v1-draft) of the world and the hand. The exposure is worked out from the picture. History starts over when `frame.historyValid` is 0.

**What your pack should do while FSR runs.** Two conditions (§4.11), each with a macro in every shader, say what happens in this frame:

| Condition | Macro | True when |
|---|---|---|
| `upscaling` | `LUMARIS_UPSCALING` | the world is drawn smaller and enlarged, whatever by |
| `temporal_upscaling` | `LUMARIS_TEMPORAL_UPSCALING` | the upscaler averages frames itself: FSR does, the simple one does not |

Both are false when the player has upscaling off or the upscale pass does not run.

The simple upscaler asks nothing of your pack. It reads `color` alone, and the jitter, the mip levels and your anti-aliasing work as without upscaling. For FSR:

- **Leave out your own temporal anti-aliasing.** FSR averages the frames itself, and two such filters in a row blur. Filters that keep a history of something else, such as clouds or ambient occlusion, stay.

  The jitter is on by itself, whatever `jitter` in `pack.json` says. It has `8 * (window / world)²` offsets instead of 8, and it includes the hand. The matrices in the frame uniforms stay without it, and `frame.jitter` gives it as always.
- **Give a mask of what moves on its own** (optional): `"inputs": { "color": "lit", "reactive": "mask" }`. Motion vectors know blocks and the camera. They do not know particles, rain, waves or an animated glow, and without the mask those leave trails.

  The mask is an image of your pack with `scale` 1.0. Its first component says from 0 to 1 how little FSR should trust earlier frames there. High values flicker, so stay below 0.9, and leave everything else at 0.
- **Say how glass moves** (optional): `"motion": "way"`. Lumaris knows how the opaque world moves, so a pane of glass gets the motion of what is behind it, and its frame turns into steps when the camera goes past.

  `way` is an image of your pack with `scale` 1.0 in `rg16f` or `rgba16f`. It is read instead of `motion_vectors` and means the same: previous minus current UV, without jitter ([§3.7](#37-motion-vectors-v1-draft)). Start from `motion_vectors`. Where a translucent surface hides most of the picture, or right next to such a pixel, work the motion out from `translucent_depth` instead.

  For leaves that sway in a vertex shader there is a simpler way: add their motion to `motion_vectors` ([§3.7](#37-motion-vectors-v1-draft)).
- **Leave textures to Lumaris.** In terrain and translucent passes, it picks sharper mip levels of the block atlas by itself.

```json
"taa":      { "enabled": "taa && !temporal_upscaling", "bypass": { "taa": "lit" }, "inputs": ["lit", "prev:taa", "scene_depth"], "outputs": ["taa"] },
"reactive": { "enabled": "temporal_upscaling", "inputs": ["translucent"], "outputs": ["mask"] },
"upscale":  { "type": "upscale", "inputs": { "color": "taa", "reactive": "mask" }, "outputs": ["upscaled"] }
```

The motion of a surface from its depth:

```glsl
vec2 surfaceMotion(float depth) {
    vec2 uv = (gl_FragCoord.xy - frame.jitter.xy) * frame.screenSize.zw;
    vec4 at = frame.viewMatrixInverse * frame.projectionMatrixInverse * vec4(uv * 2.0 - 1.0, depth, 1.0);
    at.xyz += frame.cameraMotion.xyz * at.w;
    vec4 old = frame.prevProjectionMatrix * frame.prevViewMatrix * at;
    return old.w > 1e-6 ? old.xy / old.w * 0.5 + 0.5 - uv : vec2(0.0);
}
```

**The player decides.** The upscaler (off, simple, FSR 3.1) and the mode (1.5, 1.7, 2 or 3 times smaller per side) are on the options screen of the pack, and they are the same for every pack. Upscaling is off until the player turns it on.

- **While it is off**, the pass does not run and costs nothing. Whoever reads its output, `final` included, gets `color` instead.
- **If the pass has a false `enabled`**, the same happens, and the player has nothing to choose. In its own `enabled`, `upscaling` and `temporal_upscaling` are always true.
- **On a GPU that cannot run FSR**, there is only the simple upscaler to choose, and the options screen says so. `feature.fsr` (§6.5) tells your pack.
- **Without an upscale pass**, or if its output does not reach the screen, the world is always drawn at the size of the window.

**Sizes.** You do not have to declare anything twice:

- Everything up to the upscale pass has the size the world is drawn at: `scene_color`, `scene_depth`, `hand_depth`, `sky_color`, `motion_vectors` and every resource with a `scale`. `frame.screenSize` and the jitter are about this size.
- The output of the upscale pass has a `scale` relative to the window. So does every resource written by a pass that reads it, directly or through other passes: `bloom` above is half the window. `frame.displaySize` is the size of the window, and `frame.renderScale` is the one divided by the other.
- Passes after the upscale pass still read the earlier images, but those have other sizes. Use `texture` and `uv` as usual, not `texelFetch` with the pass's own pixel. `textureSize` is right everywhere.
- A pass that writes `scene_color` writes the game's image, which has the size of the window. As an input, `scene_color` is the smaller one.
- Fixed sizes (`size`) stay what they are.

A resource cannot be written both before the upscale pass and after it. What is written after it cannot be read by passes that draw the world in the same frame; with `history`, `prev:` works as always. Lumaris checks these rules whether or not the player uses upscaling, so a pack that loads in one mode loads in all.

Iris has no upscaling. Packs that bring their own render the world into a corner of the full image and change every shader for it.

### 4.19 Far terrain (v1 draft)

[Distant Horizons](https://modrinth.com/mod/distanthorizons) is a mod that keeps a simplified version of the land beyond the chunks the player can see, thousands of blocks far. One line in the terrain pass and one in the translucent pass draw it:

```json
"gbuffer":     { "type": "terrain", "vertex": "shaders/terrain.vert", "fragment": "shaders/terrain.frag", "far": true, "outputs": ["albedo", "surface"] },
"translucent": { "type": "translucent", "fragment": "shaders/water.frag", "far": true, "outputs": ["translucent"] }
```

With `true`, the pass runs its own shaders over that land too. It goes into the same outputs and **the same depth** as the chunks, with the same projection. So `scene_depth` holds the whole view, and everything that starts from the depth works for it without a change: lighting, fog, clouds, reflections, `motion_vectors`.

You do not have to blend or cut anything out. Far land is left out exactly where a chunk is drawn, chunk section by chunk section, and stands in for chunks that are still loading.

| Value of `far` | |
|---|---|
| `true` | The vertex and fragment shader of the pass, compiled once more with `LUMARIS_FAR` defined. Not with geometry or tessellation shaders. |
| `"shaders/far.frag"` | Another fragment shader, with the built-in vertex shader (§6, Names). |
| `{ "vertex": ..., "fragment": ..., "writes": ..., "blend": ..., "enabled": ... }` | A program of its own, like `entities`. No geometry or tessellation shaders. |

The shaders include `<lumaris_terrain.glsl>` as for chunks. The fragment shader has to include it even if it uses nothing of it, because the header keeps the land out of the chunks. `terrainVertex()` gives the same fields:

- **`blockId`** is that of `block_groups`, as in chunks. So water, leaves and lamps are told apart in the same way.
- **`tint`** is the average colour of the block, with that of its biome. `terrainSampleAtlas(uv)` says how much a texel differs from that average, around 1. Their product is the colour of the surface, as it is for chunks. Its alpha is 1, 0 in the gaps of plants, and in the translucent pass the opacity of the block.
- **`uv`** counts blocks and goes on from block to block, because one quad covers many of them. Use it with `terrainSampleAtlas` only. `terrainAtlas` is another texture here, and `atlas_normals` and `atlas_specular` know nothing of this land.
- **`light`** is that of the land. `shade` and `visibility` are 1, and `terrainBlockLight()` is 0.
- `normal`, `terrainTangent()` and `terrainBlockCenter()` work.

Flowers and grass out there are boxes as wide as their block. The mod takes their colour mostly from the petals, so darker ones look more like those in chunks.

**What else changes** while your pack draws far land:

- **How far you can see.** `frame.farDistance` is how far the land reaches, 0 otherwise. `frame.farPlane` and the projection reach that far too. The precision of the depth near the camera stays as it is.
- **Fog at the render distance**, `frame.fogRange.xy`, moves to the end of the far land. A pack with that fog needs nothing else. Haze that was made for a few hundred blocks may want another look: `frame.farDistance > 0.0` tells.
- **Fog of a place**, `frame.fogRange.zw`, is out of sight (more than 1e14 blocks) while the camera is in the open air. The mod switches it off, unless the player has the game's fog on in its settings. In the Nether that fog was the air itself, so a pack that lives on it needs its own there.
- **The end of the chunks.** `frame.chunkDistance` is where they end, in blocks along x and z. The shadow map and `world_rays` hold chunks only. The shadow map may cover places beyond, but nothing in them casts, so something else has to take over there.
- **The mod's own** clouds, fog and ambient occlusion are not drawn.

**Without Distant Horizons**, `far` costs nothing, not even the time to compile its shaders. `feature.far_terrain` in conditions and `LUMARIS_FEATURE_FAR_TERRAIN` in shaders say whether the player has such land.

**Without `far` in the terrain pass** of a pack that draws the world, the mod draws nothing, because its picture would lie over yours. Packs that only work on the finished picture get it with that land in it, as the mod draws it.

With Sodium the picture is the same. In Iris, a pack draws this land with programs of its own (`dh_terrain`, `dh_water`) into a second depth with another projection, and every pass that reads the depth has to join the two.

## 5. Options

Options are what the player can change in the settings of your pack. Lumaris builds the screen for them and hands the values to your shaders.

```json
"options": {
  "bloom": true,
  "bloom_strength": [0.6, 0.0, 2.0],
  "blur_steps": [4, 1, 8],
  "tonemap": ["aces", "reinhard", "none"],
  "exposure": { "default": 1.0, "min": 0.25, "max": 4.0, "dynamic": true, "description": "Brightness of the picture." }
}
```

An option is a value, a list (§2.1) or an object with these fields:

| Field | Meaning |
|---|---|
| `default` | `true`, `false`, a number or one of `values`. If there are `values`, you can leave it out, and the first one is the default. |
| `type` | `"bool"`, `"int"`, `"float"` or `"enum"`. Only needed to make a number with whole values a `float`. |
| `min`, `max` | The range of a number, both optional. Values outside are clamped. |
| `values` | The names an enum option chooses from, or the only numbers an `int` or `float` option takes, such as `[1, 2, 3, 4, 6, 8]`. |
| `name` | The label on the options screen. Without it, the `id` in words: "Bloom Strength" for `bloom_strength`. |
| `description` | The tooltip, which appears after a second under the mouse. One or two short sentences are enough. |
| `needs` | What must be on for this option to change anything (below). |
| `dynamic`, `preprocessor` | How shaders get the value (below). |

- **`default`** must lie between `min` and `max`, or be one of `values`.
- **Numbers in `values`** work like `#define PIXEL_SIZE 4 // [1 2 3 4 6 8]` in OptiFine. A value from the config that is not in the list moves to the closest one. The type is `int` when every number is whole.
- **Languages.** A language file (§5.2) can hold labels and tooltips.

**Names of options.** Each `id` must match `[a-z][a-z0-9_]*`. It becomes the name of a GLSL constant or of a dynamic field, so avoid these:

- GLSL keywords and reserved words (`filter`, `sample`, `input`, `output`, `common`, `half`)
- names used by Lumaris (`frame`, `terrain`, `uv`, `texture`, `mix`, `min`, `max`, `clamp`, `length`, `round`, `sign`)
- names that start with `gl_` or `lumaris` (§2.2)
- names that are constants already: enum values (`<id>_<value>`), block groups (`block_<name>`) and entity groups (`entity_<name>`)

**Where values come from.** Lumaris looks into `config/lumaris.json` first (`options.<pack id>.<option id>`), then into the chosen profile, and then takes `default`.

**The options screen** shows options in the order of the file.

- Booleans, enums and numbers with `values` go to the next value with every click.
- Other numbers get a slider when both `min` and `max` are present, otherwise a text field.
- A `float` slider moves in decimal steps of about 1/100 of the range (0.01 for 0–1, 1 for 0–256).
- Closing the screen saves and applies all changes together.

**Options that need others.** The strength of the bloom changes nothing while the bloom is off. Say so with `needs`, and the player sees it instead of trying in vain:

```json
"bloom": true,
"bloom_strength": { "default": 0.6, "min": 0.0, "max": 2.0, "needs": "bloom" },
"ray_shadows": { "default": false, "needs": "shadows && feature.ray_query" }
```

While the condition is false, the option is grey. Its tooltip begins with what is missing, in the player's language: "Changes nothing now. Needed: Bloom: ON". The option keeps its value and shaders get it as always: `needs` is only for the screen.

- The condition is written like `enabled` (§4.11) and follows every click, also a change of upscaling.
- It may name dynamic options, but not `dimension`, because the settings are the same everywhere.
- Conditions are not added up. If `lamp_shadows` needs `local_light`, an option about those shadows needs `local_light && lamp_shadows`.

**Options as constants.** By default, options reach shaders as **specialization constants**. Lumaris declares them right after the `#version` line of every shader, so do not declare them yourself:

```glsl
layout(constant_id = 0) const bool  bloom = true;
layout(constant_id = 1) const float bloom_strength = 0.6;
layout(constant_id = 2) const int   blur_steps = 4;
layout(constant_id = 3) const int   tonemap = 0;
const int tonemap_aces = 0;
const int tonemap_reinhard = 1;
const int tonemap_none = 2;
```

`constant_id` is the place of the option in `options`, counted from 0. An enum is an `int` with the index of the selected value, plus one `const int <id>_<value>` per value. Changing a specialization constant reloads the pack.

**Dynamic options.** Use `"dynamic": true` for values such as exposure, tint strength and vignette amount. If every value the player changed is dynamic, the pack sees the new ones on the next frame, without a reload. Pipelines, resources and history stay as they are.

```json
"exposure_ev": { "default": 0.0, "min": -2.0, "max": 2.0, "dynamic": true }
```

Include `<lumaris.glsl>` and read `frame.options.exposure_ev`, for instance `color *= exp2(frame.options.exposure_ev);`. All four types work. The constants for the values of an enum stay global integers.

The value lives only in the frame block, and there is no specialization constant at its index. So dynamic options cannot control `enabled`, `jitter`, sizes, shadow settings or other expressions in the manifest, and cannot have `preprocessor` set to true. To reload files you have edited, use **F6**.

**Options as macros.** With `"preprocessor": true`, an option is also a macro with its value, named after the `id` in capitals. Use it for what constants cannot do: choosing between declarations, `#include`s, array sizes, inputs. The constant stays as well.

```json
"volumetric_fog": { "default": true, "preprocessor": true },
"fog_samples": { "default": 16, "min": 4, "max": 64, "preprocessor": true },
"tonemap": { "values": ["aces", "reinhard", "none"], "preprocessor": true }
```

```glsl
#define VOLUMETRIC_FOG 1      // a true bool; a false bool is not defined, so #ifdef and #if both work
#define FOG_SAMPLES 16
#define TONEMAP 0             // the index of the value, with a macro per value:
#define TONEMAP_ACES 0
#define TONEMAP_REINHARD 1
#define TONEMAP_NONE 2
```

A `float` is written with all its digits (`0.600000024`). When the player changes such an option, the shaders that use the macro are compiled again. This takes longer than changing a constant, so use macros only where constants do not work.

If your pack was written with macros throughout, put `"option_macros": true` next to `options`. It does the same for all of them.

### 5.1 Profiles

Profiles are presets of option values ("Low", "High"...). The player switches them with one button at the top of the options screen.

```json
"profiles": {
  "low": { "description": "For slow GPUs.", "shadow_resolution": 1024, "bloom": false },
  "medium": { "inherits": "low", "bloom": true },
  "high": {}
}
```

Write the values of options next to `name`, `description` and `inherits`, or in an object `options`. You need that object for an option that is called like one of these fields.

| Field | Type | Required | Meaning |
|---|---|---|---|
| `name`, `description` | string | no | Label and tooltip of the button. Without `name`, the `id` in words. |
| `inherits` | string | no | The id of a profile listed earlier: start from what it sets. |
| `options` | object | no | Option id to value: `true`/`false`, a number inside the option's range, or the name of an enum value. |

- **What a profile sets.** The options that at least one profile names belong to the profiles. Choosing a profile sets **all** of them: to its own value, else the inherited one, else the option's `default`. A profile without `options`, like `high` above, is the defaults.
- **What it leaves alone.** Options that no profile names (exposure, a debug view...) are the player's own. Profiles never change them.
- **Order.** The button goes through the profiles in the order of the file.
- **Errors.** Two profiles with the same values are an error, and so is a list of profiles that names no option.
- **"Custom".** The button shows the profile whose values match the current ones, and "Custom" when none does. Give one profile the default values, or new players start with "Custom".

**Updates of your pack.** Lumaris saves the chosen profile, with the player's own changes on top. If an update changes a profile or adds an option to it, players who had chosen that profile get the new values. What they had changed themselves stays. So an effect that `low` turns off stays off for everyone on `low`. Name every costly new option in the profiles for slow GPUs.

### 5.2 Translations

Put UTF-8 JSON files into a folder `lang/` at the root of the pack. For example, `lang/ru_ru.json` can contain

```json
{
  "pack.name": "Мой пак",
  "pack.description": "Мягкий свет и глубокие тени.",
  "option.bloom": "Свечение",
  "option.bloom.description": "Ореол вокруг ярких источников света.",
  "option.tonemap": "Тональная кривая",
  "value.tonemap.aces": "Кинематографическая",
  "profile.high": "Высокое качество",
  "profile.high.description": "Мягкие тени и отражения."
}
```

Each key belongs to this pack only. `pack.name` and `pack.description` are for the list of packs.

The screens look for a text in this order:

1. the file of the language that the player has selected in Minecraft
2. `lang/en_us.json`
3. the name or description in `pack.json`
4. for missing names and enum values, their ids

Blank strings, values that are not strings and files with invalid JSON are ignored. In conditions and shaders, use the original ids.

### 5.3 Pages

A long list of options is easier to use on pages, as with `screen` in OptiFine's `shaders.properties`:

```json
"pages": {
  "shadows": "shadow_resolution shadow_distance",
  "sky": ["stars sun_size", "[clouds]"],
  "clouds": { "name": "Clouds", "description": "Shape and light of the clouds.", "options": "cloud_height cloud_steps" }
}
```

A page lists ids of options, separated by spaces, in one string or several. `[clouds]` is a button that opens another page. The label is `name`, or the entry `page.clouds` of the language file (with `page.clouds.description`), or the id in words.

The first screen shows a button for every page that no other page links to, then the options that are on no page. For an order of your own, make a page called `main`: its entries come first.

An option or a link may be on several pages. **Reset** on a page resets that page and those it leads to.

### 5.4 Calculations with options

Many fields in `pack.json` take "a number or the id of an option": sizes, `scale`, `invocations`, `repeat`, shadow settings, `update`, buffer sizes and more. All of them also take a short calculation in a string. It can have:

- numbers, and ids of `bool`, `int` and `float` options
- `+ - * /` and parentheses
- `min(a, b)`, `max(a, b)`, `ceil(a)`, `floor(a)`
- optional GPU features (§6.5), written as in conditions: `feature.ray_query`

A `bool` and a feature count as 1 or 0. So a big buffer can shrink to nothing while the effect that needs it is off: `"buffer": "33554432 * bounced_light"`.

```json
"options": { "pixel_size": { "values": [1, 2, 3, 4, 6, 8] }, "fog_quality": [64, 16, 128] },
"resources": {
  "lit": ["rgba16f", "1 / pixel_size"],
  "fog": { "format": "rgba16f", "size": ["fog_quality", "fog_quality / 2", "fog_quality"] }
}
```

A shadow map of half the size where rays do most of its work, but not below 1024 unless the player chose less:

```json
"resolution": "max(shadow_resolution / (1 + ray_shadows * feature.ray_query), min(shadow_resolution, 1024))"
```

- **The result** is used like a number in that place. It is rounded where the field takes whole numbers, then clamped to the range of the field. The ranges in the tables are checked only for plain numbers.
- **A division by zero** gives 0, also in the middle: `min(64 / 0, 8)` is 0.
- **Dynamic options** cannot be used. Changing an option that a calculation uses reloads the pack.

**The size of the picture.** Calculations in `buffer`, `invocations`, `workgroups` and in the `max` of counts from a buffer (§4.16) also know these names, in pixels:

| Name | Value |
|---|---|
| `screen_width`, `screen_height` | what the world is drawn into, `frame.screenSize` in shaders |
| `display_width`, `display_height` | the window, `frame.displaySize` in shaders; different from the above only while the world is upscaled (§4.18) |

For example, this covers any window with tiles of 16 pixels: `"invocations": ["ceil(screen_width / 16)", "ceil(screen_height / 16)"]`.

- When the size changes, the buffers that follow it are made anew and start as zeros. All buffers do then (§3.4).
- In `max` for `draw`, the instances are cut so that no draw exceeds 16777216 vertices.
- If your pack has an option with one of these names, the option wins.
- Images follow the picture with `scale` (§3).

## 6. Shaders

- **Language.** GLSL **460**, Vulkan dialect. Every shader starts with `#version 460`, and only comments and empty lines may come before it.
- **Compilation.** shaderc compiles the shaders to SPIR-V (Vulkan 1.2) when the pack loads. Errors are reported as `file:line: message`.
- **Includes.** `#include "path/to/file.glsl"` is relative to the root of the pack (quotes or angle brackets).
  - A file that includes itself, directly or through other files, needs an include guard (`#ifndef` / `#define` / `#endif`). Without one, the pack is refused, and the message shows the cycle.
  - Includes can be nested 32 deep. One shader can include 4096 files and 16 MB of text, counting a file every time it is included.
- **One file for several stages.** Each shader has `LUMARIS_VERTEX_SHADER`, `LUMARIS_FRAGMENT_SHADER` or `LUMARIS_COMPUTE_SHADER` defined.
- **Options and groups.** Options (§5) and the constants of all groups (`block_<name>`, `entity_<name>`...) are declared before the first line. Line numbers in errors still refer to the file as you wrote it.

These headers are built in:

| `#include` | What it gives you |
|---|---|
| `<lumaris.glsl>` | the frame uniforms (§7) |
| `<lumaris_player.glsl>` | the state of the player (§7.1) |
| `<lumaris_terrain.glsl>` | terrain vertices (§6.1) |
| `<lumaris_entity.glsl>` | vertices of entities and the hand (§6.3) |
| `<lumaris_game.glsl>` | the game's sky, particles, weather, clouds and block outline (§6.4) |
| `<lumaris_shadow.glsl>` | positions in the shadow cascades (§4, shadow) |
| `<lumaris_labpbr.glsl>` | the meaning of material maps (§6.6) |
| `<lumaris_rays.glsl>` | ray tracing in hardware (§3.9) |
| `<lumaris_voxels.glsl>`, `<lumaris_trace.glsl>`, `<lumaris_world_entities.glsl>`, `<lumaris_particles.glsl>`, `<lumaris_changes.glsl>` | the blocks, entities and particles around the camera (§3.5) |

### Names

A shader declares what it uses by name, as in OptiFine. Lumaris fills in sets, bindings, locations and image formats:

```glsl
#version 460

uniform sampler2D lit;                 // the input "lit"
uniform sampler2D prev_taa;            // the input "prev:taa"
uniform sampler2DShadow shadow_depth;  // { "resource": "shadow_depth", "compare": true }

in vec2 uv;                            // what the vertex shader writes to "out vec2 uv"
out vec4 combined;                     // the output "combined"
```

| Declaration | Gets |
|---|---|
| `uniform sampler2D x;` | the input called `x`. Several in one line work: `uniform sampler2D x, y;` |
| `uniform writeonly image2D x;` | in a compute shader the output `x`, in any shader the storage image `x`, with the format of the resource |
| `buffer x { uint data[]; };`, `buffer Block { uint data[]; } x;` | the storage buffer `x` |
| `out vec4 x;` in a fragment shader | the colour output `x`. If one output is left over and one name that fits none, they belong together. So with a single output, you can call it what you like. |
| `out` in other stages, `in` after them | the same location on both sides. Arrays, matrices, structs and blocks work; sizes must be plain numbers. |

The name is that of the resource. You can give it another one inside the shaders, for a shader that several passes share, or when GLSL does not allow the name. Write the list as an object:

```json
"bloom_down_1": { "compute": "shaders/bloom_down.comp", "inputs": { "src": "bloom_0" }, "outputs": { "dst": "bloom_1" } },
"bloom_down_2": { "compute": "shaders/bloom_down.comp", "inputs": { "src": "bloom_1" }, "outputs": { "dst": "bloom_2" } }
```

A file that you include everywhere may declare more than a pass has. Only a name that the shader also uses is an error: `the shader samples 'bloom', but the pass has only the inputs 'lit', 'depth'`. An option is a constant with its id as name, so a resource of the same name needs another one in the shader.

**Built-in vertex shaders.** A program without `vertex` gets one from Lumaris. It passes on every field of the header's struct, and the fragment shader picks from them by name:

| Program | Available as `in` |
|---|---|
| fullscreen | `vec2 uv` |
| terrain, the translucent pass's own program, the shadow pass's `translucent` | the fields of `TerrainVertex` (§6.1): `vec3 position`, `vec3 normal`, `vec3 tint`, `float shade`, `vec2 uv`, `vec2 midUv`, `vec2 light`, `flat int blockId`, `float visibility` |
| `entities`, `hand`, `end_portals`, `eyes`, `beams`, `cracks` | the fields of `EntityVertex` (§6.3): `vec3 position`, `vec3 normal`, `vec4 color`, `vec2 uv`, `vec2 light`, `flat ivec2 overlay`, `flat int entityId`, `flat int blockId` |
| sky, `particles`, `weather`, `clouds`, `outline` | the fields of `GameVertex` (§6.4): `vec3 position`, `vec4 color` (times `gameDraw.colorModulator`), `vec2 uv`, `vec2 light`, `vec3 normal`, `flat int particleId`, `flat int blockId` |

A shadow pass needs no fragment shader either. The built-in one writes depth and cuts out the gaps in leaves and plants, without colours. `"entities": true` does the same for models.

### Binding convention

Numbers still work, also next to names. Lumaris leaves a declaration that has them as it is:

| Set | Binding | Contents | Stages |
|---|---|---|---|
| 0 | 0 | `LumarisFrame` uniform block (§7) | all |
| 0 | 1–4 | the scene for rays, the block atlas (2) and the textures of models, declared by `<lumaris_rays.glsl>`, only while rays are on (§3.9) | all |
| 0 | 5 | `LumarisPlayer` uniform block, declared by `<lumaris_player.glsl>` (§7.1) | all |
| 1 | *i* | `inputs[i]`: `uniform sampler2D` (`usampler2D`, `isampler2D` for integer formats) | all |
| 2 | *i* | `outputs[i]`: `uniform writeonly image2D` (`uimage2D`, `iimage2D`) with a format qualifier (table in §3) | compute only |
| 2 | 0–3 | terrain data, declared by `<lumaris_terrain.glsl>` (§6.1) | terrain, translucent and shadow passes |
| 2 | 0–7 | entity data, declared by `<lumaris_entity.glsl>` (§6.3) | entity programs |
| 2 | 0–5 | the game's draws, declared by `<lumaris_game.glsl>` (§6.4) | sky, particle, weather, cloud and outline programs |
| 3 | *i* | `storage[i]`: an image (`image2D`, `image3D`... with a format qualifier) or a `buffer` block (§4) | all |

Inputs with `"compare": true` are `sampler2DShadow` instead of `sampler2D`. Shadow resources with cascades are the `Array` forms.

Fullscreen outputs are `layout(location = i) out vec4` in the fragment shader (`uvec4`, `ivec4` or fewer components for integer formats).

**Lumaris checks every shader against this table when the pack loads.** If something does not fit, it refuses the pack, with file and line. Vulkan itself would not complain: the result would be undefined, from garbage to a crash of the game. What a shader declares but does not use is ignored. The rules:

- **Sets and bindings.** Every one that the shader uses exists for its pass, with the same type (`sampler2D`, `sampler2DArray`, `sampler2DShadow`, `image2D`, `buffer`...).
- **Storage.** The format qualifier of an image is the format of the resource. The block of a buffer, without a final array of no size, fits in the buffer. Storage that the pass only reads is `readonly`.
- **From vertex to fragment shader.** A fragment shader reads only locations that its vertex shader writes, with the same type.
- **Colour outputs.** A fragment shader writes every colour output of its pass and no location past them. If its program has `writes` (§4.10), it writes those. The types are `float`/`vec`, or `uint`/`uvec` and `int`/`ivec` for integer formats.
- **Vertex attributes** come from the built-in headers. Fullscreen passes have none (`gl_VertexIndex` only).
- **Not allowed:** push constants of your own, and arrays of samplers. Lumaris supplies the iteration values for `repeat` (§4.14) itself.
- **GPU features** (§6.5). Nothing may need a feature that the device does not have:
  - These work only where their feature is on: `double`, 16-bit floats, 64-, 16- and 8-bit integers, `gl_ClipDistance`, `gl_CullDistance`, `textureGatherOffsets` (or `textureGatherOffset` with an offset that is not constant), images without a format qualifier.
  - These never work: per-sample shading and `interpolateAt*`.
  - Subgroup operations work where the GPU has them.

Example fragment shader:

```glsl
#version 460
#include <lumaris.glsl>

uniform sampler2D scene_color;
in vec2 uv;
out vec4 graded;

void main() {
    graded = texture(scene_color, uv) * (bloom ? 1.0 : 0.5);
}
```

Example compute shader:

```glsl
#version 460
#include <lumaris.glsl>

layout(local_size_x = 8, local_size_y = 8) in;
uniform sampler2D src;             // "inputs": { "src": "bloom_0" }
uniform writeonly image2D dst;     // "outputs": { "dst": "bloom_1" }

void main() {
    ivec2 p = ivec2(gl_GlobalInvocationID.xy);
    ivec2 size = imageSize(dst);
    if (p.x >= size.x || p.y >= size.y) return;
    vec2 uv = (vec2(p) + 0.5) / vec2(size);
    imageStore(dst, p, texture(src, uv));
}
```

### 6.1 Terrain shaders

`<lumaris_terrain.glsl>` hides the game's vertex format, which can change between game versions. In the vertex shader of a terrain or shadow pass it provides:

```glsl
struct TerrainVertex {
    vec3  position;    // relative to the camera, world axes, in blocks
    vec3  normal;      // world space, unit length (flat, per face)
    vec3  tint;        // biome / block colour (grass, leaves, water...)
    float shade;       // the game's directional shading times ambient occlusion, 0..1; only the latter with "directional_shade": false (§2)
    vec2  uv;          // block atlas coordinates
    vec2  midUv;       // the middle of the face in the atlas
    vec2  light;       // x: block light, y: sky light, 0..1
    int   blockId;     // block group id (§4.4)
    float visibility;  // < 1 while a freshly loaded chunk fades in
};

TerrainVertex terrainVertex();               // the current vertex
vec4 terrainTangent();                       // v1 draft: xyz where the texture's u grows, w = 1 or -1
vec3 terrainBlockCenter();                   // v1 draft: middle of the block, relative to the camera like position
int  terrainBlockLight();                    // v1 draft: light the block gives off itself, 0 to 15
vec4 terrainClipPosition(vec3 position);     // the game's transform; use it for gl_Position
```

**`terrainTangent()`** is for normal maps. With `t` the tangent, `mat3(t.xyz, cross(t.xyz, v.normal) * t.w, v.normal)` turns a normal of the texture (green pointing down the texture) into the world. With Sodium, the tangent of flowing water is up to 22 degrees off; everything else is exact.

**`terrainBlockCenter()`** tells where a face belongs. With it, a whole plant or lamp moves as one, or a voxel is written into the right cell.

Both cost a few more reads per vertex, so call them only where you need them.

**`midUv`** tells corners apart. At the upper corners of a plant, `v.uv.y < v.midUv.y`, because `v` of the atlas points down. This is how plants sway while their roots stay. Move them by the same function in the shadow pass, and tell temporal passes about it (§3.7).

`abs(v.uv - v.midUv)` is half the size of the face's part of the atlas, for parallax effects that must stay inside the sprite. `midUv` is `mc_midTexCoord` of OptiFine.

And in both stages:

| Name | Meaning |
|---|---|
| `terrainAtlas` | `sampler2D`, the block texture atlas with linear filtering, and with mipmaps and anisotropy as set in the video options, with Sodium too. |
| `terrainSampleAtlas(vec2 uv)` | Fragment shader only. Samples the atlas the way the game shows blocks: texels stay sharp up close, and only their borders are smoothed. Plain `texture(terrainAtlas, uv)` is bilinear and blurs magnified blocks. |
| `terrainLightmap` | `sampler2D`, the game's lightmap. `terrainLightmapColor(vec2 light)` looks it up. |
| `terrainAlphaCutout` | `float` specialization constant: 0 when drawing the solid layer, the game's threshold (0.5) for the cutout layer. Discard below it. |
| `terrain.projection`, `terrain.modelView` | The matrices the game draws terrain with this frame (the projection is jittered when `jitter` is on). In a shadow pass: the shadow matrices (§4, `shadow`). |
| `terrain.shadowCascade.x` | In a shadow pass: the cascade being drawn (0 without cascades). 0 elsewhere. |

`gl_Position` must come from `terrainClipPosition()`. The game draws against the depth that this pass writes, and any other transform makes things disappear or flicker. Vertex outputs and fragment inputs are up to you.

A minimal gbuffer with the built-in vertex shader (§6, Names) and `"outputs": ["albedo", "surface"]`:

```glsl
#version 460
#include <lumaris.glsl>
#include <lumaris_terrain.glsl>
in vec2 uv;
in vec3 normal;
in vec3 tint;
out vec4 albedo;
out vec4 surface;
void main() {
    vec4 color = terrainSampleAtlas(uv);
    if (color.a < terrainAlphaCutout) discard;
    albedo = vec4(color.rgb * tint, 1.0);
    surface = vec4(normal, 0.0);
}
```

Write a vertex shader of your own for what the built-in one does not do, such as moving plants. This one hands on what the fragment shader above reads:

```glsl
#version 460
#include <lumaris.glsl>
#include <lumaris_terrain.glsl>
out vec2 uv;
out vec3 normal;
out vec3 tint;
void main() {
    TerrainVertex v = terrainVertex();
    vec3 p = v.position;
    if (v.blockId == block_plants && v.uv.y < v.midUv.y) {
        p.x += 0.05 * sin(frame.time * 2.0 + p.z + frame.cameraPosition.z);
    }
    gl_Position = terrainClipPosition(p);
    uv = v.uv;
    normal = v.normal;
    tint = v.tint;
}
```

Use the same movement in the shadow pass, or plants and their shadows part ways.

### 6.2 With Sodium

When Sodium is installed, it builds and draws the chunks instead of the game, and Lumaris draws from its meshes. The terrain pass draws the sections Sodium drew this frame, with those behind the game's fog, unless `fog_culling` is set (§2). The shadow pass draws every loaded section in the shadow box, with the same culling as without Sodium.

Your terrain and shadow shaders do not change. `<lumaris_terrain.glsl>` decodes Sodium's vertices into the same `TerrainVertex`, and `terrainClipPosition` and the helpers for atlas and lightmap work the same. You may notice these differences:

- **`visibility`** is always 1. Sodium's fade-in of chunks is not passed on yet.
- **`LUMARIS_SODIUM`** is defined, for the rare case where your pack wants to know.
- **Memory.** While a pack with a terrain or shadow pass is active, Sodium's chunk vertices are 32 bytes instead of 20, because normal, tint, shade and block id are added for the pack. So chunk meshes take about 60% more video memory. Loading or unloading such a pack rebuilds all chunks once. Until the rebuild has happened (usually the next frame), the outputs of the terrain pass stay 0.
- **Hidden sides of blocks** are left out, as in Sodium itself. In the terrain pass these are the opaque sides the camera cannot see. In the shadow pass they are the sides of solid blocks (not of leaves and plants) that face away from the light. A vertex shader that moves terrain far, for example for a curved world, can turn such sides into view. **Use Block Face Culling** in Sodium's settings turns this off for both passes.
- **Sodium's own looks** are the same with any pack. Its smooth lighting next to water and other fluids differs slightly from the game's, and so do its fog and the sky colour seen under water. Its setting **Pixel filtering** does not reach packs: `terrainAtlas` filters linearly, as without Sodium.
- **`normal`** is stored in two bytes, so on slanted faces it can be off by up to half a degree. Faces along the axes are exact.
- **Versions.** Lumaris reads internals of Sodium that are not an API, so it checks the version at startup. With a version it does not know, a pack with terrain, translucent or shadow passes does not load, and says so in the chat and in the pack list. Packs that only work on the finished picture still load. The log says which versions are known.

### 6.3 Entity shaders

`<lumaris_entity.glsl>` hides the vertex formats of the game's models. In the vertex shader of an entity program it provides:

```glsl
struct EntityVertex {
    vec3  position;   // relative to the camera, world axes, in blocks
    vec3  normal;     // world space, unit length; (0, 0, 0) for models without normals (blocks carried by entities)
    vec4  color;      // vertex colour (tint, dyed leather, ...)
    vec2  uv;         // coordinates in entityTexture
    vec2  light;      // x: block light, y: sky light, 0..1
    ivec2 overlay;    // texel of entityOverlayTexture (hurt flash, creeper flash)
    int   entityId;   // entity group id (§4.6)
    int   blockId;    // v1 draft: cracks: block group id of the block they are on (§4.5), 0 for everything else
};

EntityVertex entityVertex();               // the current vertex
vec4 entityClipPosition(vec3 position);    // the game's transform; use it for gl_Position
vec2 entityMidUv();                        // v1 draft: middle of this face's piece of entityTexture
vec4 entityTangent();                      // v1 draft: as terrainTangent() (§6.1), for the face this vertex belongs to
vec3 entityFaceNormal();                   // v1 draft: the normal of the face itself, also for models without normals
vec3 entityBlockCenter();                  // v1 draft: cracks: the middle of the block they are on, as terrainBlockCenter()
```

The last four look at all four corners of the face and cost nothing unless you call them. `entityFaceNormal()` stands in where `normal` is zero. On curved models it is the flat side, not the smooth normal.

And in both stages:

| Name | Meaning |
|---|---|
| `entityTexture` | `sampler2D`, the texture of the current draw (a mob skin, the item or block atlas...) with the game's sampler. |
| `entityNormalMap`, `entitySpecularMap` | v1 draft: `sampler2D`, the maps of `entityTexture` from the player's resource pack, read with the same `uv`, texel by texel. (128, 128, 255, 255) and zeros where there are none. See §3.3 and `<lumaris_labpbr.glsl>` (§6.6). A program that does not use them pays nothing for them. |
| `entityOverlayTexture`, `entityOverlayColor(ivec2)` | The game's overlay: red while a mob is hurt, white while a creeper is about to explode. Apply it like the game: `albedo.rgb = mix(o.rgb, albedo.rgb, o.a)`. |
| `entityLightmap`, `entityLightmapColor(vec2 light)` | The game's lightmap, as for terrain. |
| `entityAlphaCutout` | `float` specialization constant: 0 for solid models, otherwise the game's threshold (0.1, 0.5 for carried blocks, 0.004 for the patterns of banners). Discard below it. |
| `entityPass.projection`, `entityPass.modelView` | The matrices of the pass, as `terrain.*` in §6.1 (shadow matrices in a shadow pass, the hand's projection in a hand program). |
| `entityPass.shadowCascade.x` | In a shadow pass: the cascade being drawn, as `terrain.shadowCascade` in §6.1. |

Many models are drawn without back-face culling (capes, wings, armour). Use `gl_FrontFacing` to flip the normal of back faces.

Models without normals give a zero normal. Take `entityFaceNormal()`, or compute one from the surface: `normalize(cross(dFdx(p), dFdy(p)))`, with the position passed from the vertex shader.

A minimal gbuffer program, with the built-in vertex shader (§6, Names):

```glsl
#version 460
#include <lumaris.glsl>
#include <lumaris_entity.glsl>
in vec2 uv;
in vec4 color;
in vec3 normal;
out vec4 albedo;
out vec4 surface;
void main() {
    vec4 c = texture(entityTexture, uv) * color;
    if (c.a < entityAlphaCutout) discard;
    albedo = vec4(c.rgb, 1.0);
    surface = vec4(gl_FrontFacing ? normal : -normal, 0.0);
}
```

### 6.4 Game shaders

`<lumaris_game.glsl>` is for the sky pass and for the programs `particles`, `weather`, `clouds` and `outline` of the translucent pass. In the vertex shader it provides:

```glsl
struct GameVertex {
    vec3 position;  // relative to the camera, world axes, in blocks (the sky: a dome of fixed size around the camera)
    vec4 color;     // vertex colour, or 1 (cloud faces: the game's shade for the face times the cloud colour)
    vec2 uv;        // coordinates in gameTexture, or 0; the outline: x: blocks along the line, y: 0..1 across it
    vec2 light;     // x: block light, y: sky light, 0..1 (particles, rain, snow and the outline; 1, 1 otherwise)
    vec3 normal;    // clouds: the face's normal; the outline: which way the line goes; 0 otherwise
    int particleId; // particles: the group of their kind (particle_<name>, §4.9), or 0
    int blockId;    // the outline and pieces of a block: the block's group (block_<name>), or 0
};

GameVertex gameVertex();               // the current vertex
vec4 gameClipPosition(vec3 position);  // the world projection (with jitter); use it for gl_Position
vec4 gameLinePosition(vec3 position, vec3 direction, float width);  // v1 draft: the outline with a width of your own (§4.9)
```

And in both stages:

| Name | Meaning |
|---|---|
| `gameTexture` | `sampler2D`: the texture of the draw (particle atlas, sun, moon, rain, snow...), with the game's sampler. White for draws without one (`gameHas(2)` is false). |
| `gameLightmap`, `gameLightmapColor(vec2 light)` | The game's lightmap and its colour for `GameVertex.light`, sampled as the game does. |
| `gameDraw.colorModulator` | The draw's colour from the game: the sky colour for the dome, the brightness of the stars, the sun's fade in rain... The built-in vertex shader already multiplies the vertex colour by it. |
| `gameDraw.modelView`, `gameDraw.textureMatrix` | The game's matrices for the draw. |
| `gameElement()` | What is drawn, one of the names below. |
| `gameLineWidth()`, `gameBlockCenter()` | v1 draft, the outline only: how wide the game draws it, as a part of the picture's height, and the middle of the block (§4.9). |
| `gameHas(int)` | Whether the vertices of the draw have a colour (1), texture coordinates (2) or light (4). |

`gameElement()` gives one of these:

- **Sky:** `GAME_SKY_DISC`, `GAME_SUNRISE`, `GAME_CELESTIAL`, `GAME_STARS`, `GAME_END_SKY`. `GAME_CELESTIAL` is the sun, the moon and the flash in the End's sky. To tell them apart, compare the direction with `frame.sunDirection` and `frame.endFlash`.
- **Translucent pass:** `GAME_PARTICLE_OPAQUE`, `GAME_PARTICLE_TRANSLUCENT`, `GAME_WEATHER`, `GAME_CLOUDS`, `GAME_OUTLINE`
- **Anything else:** `GAME_OTHER`

The header uses set 2 and a push constant. Sets 0 and 1 stay as in every pass. A minimal sky pass, with the built-in vertex shader (§6, Names):

```glsl
#version 460
#include <lumaris.glsl>
#include <lumaris_game.glsl>
in vec4 color;
in vec2 uv;
out vec4 sky;
void main() {
    vec4 c = color;
    if (gameHas(2)) c *= texture(gameTexture, uv);
    sky = c;
}
```

### 6.5 GPU features

Some things your pack may want are optional in Vulkan. When the game starts, Lumaris has it turn on each of these that the GPU has, and tells your pack which ones it got:

| Feature | What it allows |
|---|---|
| `independent_blend` | Different blending for different outputs of one program (§4). |
| `fragment_stores` | Writes and atomics on storage images and buffers in fragment shaders. |
| `vertex_stores` | The same in vertex (and geometry, tessellation) shaders. |
| `geometry_shaders` | Geometry shaders. |
| `tessellation` | Tessellation shaders. |
| `image_gather_extended` | `textureGatherOffset` with a non-constant offset, `textureGatherOffsets`. |
| `storage_read_without_format`, `storage_write_without_format` | Storage images declared without a format qualifier. |
| `clip_distance`, `cull_distance` | `gl_ClipDistance`, `gl_CullDistance`. |
| `float64`, `int64`, `int16` | `double`, 64-bit and 16-bit integer types. |
| `float16`, `int8` | 16-bit floats and 8-bit integers (`#extension GL_EXT_shader_explicit_arithmetic_types : enable`). |
| `storage_16bit`, `storage_8bit` | Such types as members of storage buffers. |
| `subgroup_extended_types` | Subgroup operations on 8, 16 and 64-bit types. |
| `ray_query` | Ray tracing in hardware, §3.9: `world_rays` and `<lumaris_rays.glsl>`. Only where the GPU has room for the textures of the scene (129, with 2 samplers) next to 16 `inputs`. |
| `fsr` | FSR 3.1, one of the upscalers of the `upscale` pass (§4.18), can run. It does not say whether the player turned it on: that is the condition `temporal_upscaling`. |
| `normal_maps`, `specular_maps` | Not the GPU but the player's resource packs: they have such maps (§3.3). A pack cannot require them. |
| `far_terrain` | Not the GPU but the player's mods: there is land beyond the chunks (§4.19). A pack cannot require it. |

- Every shader has `#define LUMARIS_FEATURE_<NAME>` (upper case: `LUMARIS_FEATURE_FRAGMENT_STORES`) for each feature that is on. So your pack can keep a path for GPUs without it.
- `"requires"` in `pack.json` (§2) lists features that your pack cannot do without. On a GPU that lacks one, the pack is refused.
- A shader that uses a feature the GPU does not have is refused with file and line, and the message names the feature.

Most desktop GPUs have the first five. Which of the others are there varies: Apple GPUs through MoltenVK have no geometry shaders, and some GPUs have no 64-bit floats. So test the macros rather than assuming a feature.

### 6.6 Material maps (v1 draft)

`<lumaris_labpbr.glsl>` decodes the maps of resource packs (§3.3, §6.3) by [LabPBR 1.3](https://shaderlabs.org/wiki/LabPBR_Material_Standard), in every stage:

```glsl
struct LabMaterial {
    vec3  f0;          // how much it mirrors of what is straight in front of it; of a metal in the metal's colour
    float roughness;   // 0 a mirror, 1 dull: the "alpha" of GGX, (1 - smoothness)^2
    bool  metal;       // no light of its own colour, only what it mirrors
    float porosity;    // how much water it soaks up, 0..1
    float scattering;  // how much light goes through and around in it, 0..1
    float emission;    // how much it glows, 0..1
};

LabMaterial labMaterial(vec4 specular, vec3 albedo);  // albedo: linear
bool  labKnown(vec4 specular);     // false for zeros: the resource pack says nothing about this texel
vec3  labNormal(vec4 normal);      // in the space of the texture: x along u, y along v, z out of the surface
float labOcclusion(vec4 normal);   // how open the texel is, 0..1
float labDepth(vec4 normal);       // how deep it lies below the surface, 0..0.25 widths of the texture
```

From the texture into the world, with `t` from `terrainTangent()` or `entityTangent()` and `n` the normal of the face:

```glsl
#include <lumaris_labpbr.glsl>
vec3 bumpedNormal(vec3 n, vec4 t, vec4 normalTexel) {
    return mat3(t.xyz, cross(t.xyz, n) * t.w, n) * labNormal(normalTexel);
}
```

The eight metals of the standard get their `f0` from the measured values it lists. Others take the colour of the texture. Do not average specular texels in the shader: green and blue are numbers with several meanings.

### 6.7 Descriptor sets (v1 draft)

If you declare things by name, you can skip this section. The table in [Binding convention](#binding-convention) has all bindings; this is how the sets are divided:

- **Set 0** is for what all passes share. Binding 0 is the frame. Bindings 1 to 4 belong to `<lumaris_rays.glsl>` while rays are on (§3.9), and have no descriptor otherwise. Binding 5 is the state of the player (§7.1).
- **Set 1** holds sampled inputs.
- **Set 2** depends on the pass.
- **Set 3** holds storage buffers and images in the order of `storage`. `world_voxels`, `world_entities`, `world_particles`, `world_changes` and `world_rays` take their place in that list like any buffer. They are read-only, and their headers find them by name.

`frame.renderScale` is the size the world is drawn at, divided by the size of the window, in XY. It is (1,1) unless the pack has an upscale pass and the player turned upscaling on (§4.18). Motion is in normalized UV and does not depend on it.

## 7. Frame uniforms

`#include <lumaris.glsl>` gives your shader the data of the frame: matrices, the sun, the weather, the camera. It declares:

```glsl
layout(set = 0, binding = 0, std140) uniform LumarisFrame {
    mat4  viewMatrix;              // world-relative-to-camera -> view (rotation only)
    mat4  projectionMatrix;        // view -> clip; reverse-Z, z in [0, 1]; without jitter
    mat4  viewMatrixInverse;
    mat4  projectionMatrixInverse;
    mat4  prevViewMatrix;          // previous frame
    mat4  prevProjectionMatrix;
    vec4  cameraPosition;          // xyz: camera position in world space (blocks)
    vec4  prevCameraPosition;      // xyz: previous frame
    vec4  cameraMotion;            // xyz: cameraPosition - prevCameraPosition, computed in double precision
    vec4  sunDirection;            // xyz: unit vector towards the sun, world space
    vec4  moonDirection;           // xyz: unit vector towards the moon, world space
    vec4  screenSize;              // width, height, 1/width, 1/height
    vec4  jitter;                  // xy: this frame's jitter in pixels, zw: last frame's; 0 without jitter (§4.2)
    float time;                    // seconds since the pack was loaded; starts over at 0 every hour (3600) to stay precise
    float deltaTime;               // seconds since the previous frame, at most 0.25
    int   frameIndex;              // frames since the pack was loaded, from 0
    float rain;                    // 0 = clear, 1 = full rain
    float dayFactor;               // 1 = day, 0 = night (from sun height), smooth around sunrise/sunset
    float nearPlane;
    float farPlane;
    int   historyValid;            // 0 when prev: resources and storage buffers were just filled with zeros, 1 otherwise (below)
    mat4  shadowViewMatrix;        // camera-relative position -> shadow view (§4, shadow pass; cascade 0); identity without a shadow pass
    mat4  shadowProjectionMatrix;  // shadow view -> shadow clip: orthographic, z in [0, 1], 0 nearest to the light
    vec4  shadowLightDirection;    // xyz: unit vector towards the light that casts shadows: the sun, or the moon while the sun is below the horizon; moves in steps of light_step (§4, shadow)
    vec4  shadowMapSize;           // resolution, resolution, 1/resolution, 1/resolution; 0 without a shadow pass
    float shadowDistance;          // how far from the camera the shadow map reaches, blocks, at most as far as the player can see; without cascades also half the side of its square (with cascades, each has its own size: <lumaris_shadow.glsl>)
    float thunder;                 // 0 = no thunderstorm, 1 = full thunderstorm
    int   moonPhase;               // 0 = full moon ... 4 = new moon ... 7, as the game counts
    float starBrightness;          // 0..1, as the game draws the stars
    vec4  skyColor;                // rgb: the colour the game gives the sky above the camera (sRGB-encoded), a = 1
    vec4  fogColor;                // rgba: the game's fog colour (sRGB-encoded); a scales how much fog applies
    vec4  sunsetColor;             // rgb: the sunrise/sunset glow near the horizon (sRGB-encoded), a: its strength; 0 when there is none
    vec4  fogRange;                // x, y: render-distance fog start and end (blocks, cylindrical distance);
                                   // z, w: environmental fog (water, lava, blindness, ...) start and end (blocks, spherical distance)
    mat4  handProjectionMatrix;    // view -> clip for the first-person hand: its own field of view, reverse-Z, without jitter (§4.7)
    mat4  handProjectionMatrixInverse;
    vec4  fogEnd;                  // x: distance at which the game fades the sky fully into the fog colour, y: distance at which it
                                   // fades clouds out (alpha 0); blocks, spherical distance. Clouds reach far beyond the render distance.
    mat4  shadowCascadeViewProjection[4]; // camera-relative position -> clip space of each shadow cascade (§4, shadow); [0] is
                                   // shadowProjectionMatrix * shadowViewMatrix; unused entries are identity
    vec4  shadowCascadeSize;       // per cascade: half the side of its square, blocks; 0 for unused cascades
    vec4  shadowCascadeSplit;      // per cascade: where it ends (distance from the camera for the "view" fit, half side for "camera"), blocks
    int   shadowCascadeCount;      // cascades of the shadow pass; 1 without "cascades"; 0 without a shadow pass
    int   cameraFluid;             // what the camera is in: FLUID_NONE, FLUID_WATER, FLUID_LAVA, FLUID_POWDER_SNOW
    int   worldDay;                // days the world's clock has counted
    float worldTime;               // ticks of the day, 0 (sunrise) to 24000, with the fraction of the current tick
    ivec4 cameraBlock;             // xyz: the block the camera is in
    vec4  cameraFract;             // xyz: where in that block, from 0, always below 1
    vec4  cameraLight;             // x, y: block and sky light at the camera, 0..1; z, w: the same, smoothed over about a second
    vec4  climate;                 // biome at the camera: x: temperature, y: downfall, z: 1 where it can rain, w: 1 where it snows instead;
                                   // smoothed over about 5 seconds
    vec4  effects;                 // x: night vision (also conduit power under water), y: blindness, z: darkness, w: pulse of the
                                   // Darkness effect, as dark as the game makes the lightmap with it; 0..1
    vec4  playerEye;               // xyz: the player's eyes relative to the camera (0 in first person), where a held light is
    ivec4 worldBounds;             // x: lowest block y, y: height in blocks, z: sea level
    ivec4 heldLight;               // x, y: light of the blocks in the main hand and off hand, 0..15; z, w: their block ids (§4.4), 0 for none
    float wetness;                 // rain that stays a while: follows rain within wetness_time (pack.json, §2)
    float lightningFlash;          // 1 while lightning lights the sky, 0 otherwise and with the game's flashes turned off
    float gamma;                   // the player's brightness setting, 0 = moody, 1 = bright
    float cloudHeight;             // y of the game's clouds
    vec4  endFlash;                // xyz: unit vector towards the flash in the End's sky, w: its strength, 0 when there is none
    vec4  biomeWeights[4];         // read with biomeWeight(biome_<name>), §4.12
    int   dimensionFlags;          // DIMENSION_SKY_LIGHT, DIMENSION_CEILING, DIMENSION_SUN (the game draws sun, moon and stars),
                                   // DIMENSION_END_SKY, DIMENSION_FIXED_TIME, added up
    int   cameraView;              // 0 = first person, 1 = third person
    vec2  renderScale;             // screenSize.xy / displaySize.xy, 1 without upscaling (§4.18)
    vec4  displaySize;             // the window: width, height, 1/width, 1/height; the same as screenSize without upscaling
    vec4  ambientLight;            // rgb: the light the game gives every place in this dimension and biome, with no sky and no lamp near:
                                   // next to nothing in the Overworld, more in the Nether and the End (sRGB-encoded), a = 1
    float farDistance;             // how far the land beyond the chunks reaches, in blocks; 0 while the pack draws none (§4.19)
    float chunkDistance;           // how far chunks reach in blocks: the render distance, always. Measured along x and z
    // Optional fields supplied by the built-in header.
    // vec4 entityMotion[512] when entity motion is enabled (reserved for the runtime)
    // LumarisOptions options when dynamic settings are present (§5)
    // LumarisAges age when passes have "update": frame.age.<pass>, frames since it ran (§4.17)
} frame;
```

**Without a sun.** The Nether, the End and many dimensions of mods have no Overworld sky: `(frame.dimensionFlags & DIMENSION_SUN) == 0`. There:

- `sunDirection` and `moonDirection` point straight down.
- `rain`, `thunder`, `dayFactor`, `starBrightness`, `moonPhase`, `skyColor` and `sunsetColor` are 0.
- `shadowLightDirection` is where the sun would be at noon. A shadow pass still runs, unless your pack turns it off (`"enabled": "dimension == default"`, §4.11).

**History.** `historyValid` is 0:

- in the first frame after loading
- after the window was resized
- in the first frame of another world or dimension
- after the camera jumped by more than 48 blocks (a teleport)

`prev:` resources and storage buffers hold zeros then, and the previous matrices and camera position equal the current ones.

**Far from the origin.** `cameraPosition` is a float and gets coarse: 1/16 of a block at a million blocks. Patterns tied to the world, such as waves and noise, stay smooth with `cameraBlock` and `cameraFract`. Take the block modulo the period of the pattern as an integer, then add the fraction.

**The game's colours.** `skyColor`, `fogColor` and `sunsetColor` are colours that the game puts on the screen as they are. If your pack lights in linear HDR and tonemaps, decoding sRGB is not enough. Turn them into the scene value that your tonemap maps back to the same display colour. Otherwise the dark blue fog under water, for example, turns almost black in the toe of a filmic curve.

The game's own shaders mix fog in display space, with `max(environmental, render distance)` as the factor (see `fogRange`).

#### Positions from depth

Minecraft renders the world relative to the camera. Vertex positions are `world - cameraPosition`, and `viewMatrix` only rotates. To get a world position from depth:

```glsl
vec4 clip = vec4(uv * 2.0 - 1.0, depth, 1.0);
vec4 view = frame.projectionMatrixInverse * clip;
vec3 relative = (frame.viewMatrixInverse * vec4(view.xyz / view.w, 1.0)).xyz;
vec3 world = relative + frame.cameraPosition.xyz;
```

With jitter on, subtract it from `uv` first: `uv - frame.jitter.xy * frame.screenSize.zw`.

For a view ray without a depth (sky, fog, clouds), go through the far plane, depth 0:

```glsl
vec3 ray = normalize(mat3(frame.viewMatrixInverse) * (frame.projectionMatrixInverse * vec4(uv * 2.0 - 1.0, 0.0, 1.0)).xyz);
```

Never go through the near plane (depth 1). `projectionMatrix` is the one the game draws with, so it has the view bobbing in it. That moves the camera by up to a tenth of a block, twice as far as the near plane is away. Such rays look right while the player stands or flies, and swing by tens of degrees at every step.

#### Where it was last frame

To find where a surface was on the screen last frame (reprojection), use `cameraMotion`. Do not subtract the two camera positions: far from the world origin, the difference of two large floats loses precision.

```glsl
vec3 prevRelative = relative + frame.cameraMotion.xyz;
vec4 prevClip = frame.prevProjectionMatrix * (frame.prevViewMatrix * vec4(prevRelative, 1.0));
vec2 prevUv = prevClip.xy / prevClip.w * 0.5 + 0.5;
```

Clouds, fog and anything else drawn along the view rays above need a direction (`w` = 0) instead of a point, with the distance along the ray:

```glsl
vec3 prevRelative = ray * distance + frame.cameraMotion.xyz;
vec4 prevClip = frame.prevProjectionMatrix * vec4(mat3(frame.prevViewMatrix) * prevRelative, 0.0);
```

These rays leave out the small sideways step of the view bobbing, so the position in the last frame has to leave it out as well. With `w` = 1, the history slips a little every frame. While the player walks, the clouds then lag behind the land and leave trails.

Also, do not blend the distance of a cloud with the 0 of the empty sky next to it, which linear filtering does. Take the nearest one, for example with `textureGather`.

### Orientation

Minecraft keeps the conventions of OpenGL on Vulkan. In the projection, y of the clip space points **up**. Images are stored **bottom-up**: texel row 0 is the bottom of the screen. The game flips the image when it presents it. For your pack this means:

- `uv = (0, 0)` is the **bottom-left** of the screen, and `uv = (1, 1)` is the top-right. The built-in vertex shader outputs `uv = clipPosition.xy * 0.5 + 0.5`.
- In compute shaders, texel `(0, 0)` is the bottom-left pixel.
- The reconstruction above needs no y flip.

Outside a world (title screen), passes do not run.

### 7.1 The player (v1 draft)

`#include <lumaris_player.glsl>` declares what your pack may want to know about the player. It works in any shader of any pass. You do not have to ask for it in `pack.json`, and a pack that does not use it pays nothing:

```glsl
layout(set = 0, binding = 5, std140) uniform LumarisPlayer {
    vec4  look;           // xyz: unit vector where the player looks, world axes; not the camera's while it looks at the player
    ivec4 targetBlock;    // xyz: the block the player aims at, w: 1 while one is in reach, 0 otherwise
    ivec2 heldItem;       // item groups of the main hand and the off hand (item_<name>), 0 for none
    int   targetBlockId;  // block group of the block aimed at (block_<name>), 0 for none
    int   flags;          // PLAYER_..., see playerIs
    float health;         // 0..1 of maxHealth
    float maxHealth;      // two for every heart, normally 20
    float hunger;         // 0..1, 1 = not hungry
    float air;            // 0..1, 1 = all of it
    float armor;          // 0..1, 1 = a full bar
    float hurt;           // 1 right after damage, 0 half a second later
} player;
```

`playerIs(PLAYER_SNEAKING)` tells whether a flag is set. With several flags added up, it tells whether any of them is:

| Flag | True while the player |
|---|---|
| `PLAYER_SURVIVAL` | plays in survival or adventure, where hearts and hunger are shown |
| `PLAYER_SPECTATOR` | is a spectator |
| `PLAYER_SNEAKING`, `PLAYER_SPRINTING`, `PLAYER_SWIMMING` | does that |
| `PLAYER_GLIDING` | flies with an elytra |
| `PLAYER_ON_GROUND` | stands on something |
| `PLAYER_RIDING`, `PLAYER_SLEEPING` | sits on or in something, lies in a bed |
| `PLAYER_IN_WATER`, `PLAYER_IN_LAVA` | touches it with any part of the body; whether the camera is in it is `frame.cameraFluid` |
| `PLAYER_BURNING`, `PLAYER_INVISIBLE` | does that |
| `PLAYER_LEFT_HANDED` | has the main hand on the left |
| `PLAYER_HUD_HIDDEN` | has hidden the interface with F1 |

A pulse at the edges of the picture while little health is left:

```glsl
#version 460
#include <lumaris.glsl>
#include <lumaris_player.glsl>
uniform sampler2D scene_color;
in vec2 uv;
out vec4 color;
void main() {
    color = texture(scene_color, uv);
    float danger = playerIs(PLAYER_SURVIVAL) ? smoothstep(0.3, 0.05, player.health) : 0.0;
    float edge = smoothstep(0.4, 0.75, distance(uv, vec2(0.5)));
    color.rgb = mix(color.rgb, vec3(0.5, 0.0, 0.0), max(danger, player.hurt * 0.5) * edge);
}
```

- **Creative.** The values are what the game keeps there, which is full bars. There are no special numbers to watch for.
- **Pace.** Everything changes at the pace of the game, 20 times a second and often in steps. To fade something in, keep a value of your own in a buffer (§3.4).
- **The block aimed at.** Relative to the camera, the middle of `targetBlock` is `vec3(player.targetBlock.xyz - frame.cameraBlock.xyz) - frame.cameraFract.xyz + 0.5`. It is there also while the game draws no outline around the block: with the interface hidden, and around most blocks in adventure and spectator mode.

## 8. Errors

A mistake in a pack does not crash the game. The pack is turned off, and the game keeps running as vanilla. This happens with:

- invalid JSON
- a missing file
- a validation error
- an error when a shader is compiled
- a Vulkan error, when the pack loads or while it renders

The error is written to the log and shown in chat, or as a toast outside a world. It names the file and the line when they are known. Fix the file and press F6.
