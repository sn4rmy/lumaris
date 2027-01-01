# Changes in the pack format

This page is for you if you make packs in Lumaris's own format. It says what changed from version to version and how to bring an older pack up to date. What players notice is in the [changelog](../CHANGELOG.md).

The format is still a draft: `format_version` is 0, and it can change between versions. Numbers like §3.5 lead to the chapter in the [format reference](FORMAT.md).

## [Unreleased]

Nothing yet.

## [0.2.0] - 2027-01-02

### Update your pack

If a pack for `0.1.0-alpha.1` uses something from the left column, change it:

| Before | Now | |
|---|---|---|
| The folder `.minecraft/lumarispacks/` | `.minecraft/shaderpacks/` | [§1](FORMAT.md#1-location-and-layout) |
| `"colour"` in `world_voxels` | `"color"` | [§3.5](FORMAT.md#block-colours) |
| `worldVoxelColour()` and `LUMARIS_VOXEL_COLOUR` in shaders | `worldVoxelColor()` and `LUMARIS_VOXEL_COLOR` | [§3.5](FORMAT.md#block-colours) |
| `#include <lumaris_entities.glsl>` | `#include <lumaris_world_entities.glsl>` | [§3.5](FORMAT.md#nearby-entities) |
| A list: `"passes": [{ "name": "sky", ... }]` | An object: `"passes": { "sky": { ... } }` | [§2.1](FORMAT.md#21-short-forms) |
| `null` for `final`, `jitter` or a program | Leave the field out | [§2](FORMAT.md#2-packjson) |
| `feature.dlss`, `feature.bindless`, `feature.async_compute`, `feature.mesh_shaders` | Gone, they were always false | [§6.5](FORMAT.md#65-gpu-features) |

- The change from a list to an object goes for all sections of `pack.json`, such as `resources` and `options`.
- The header for `world_entities` has a new name because the old one was too easy to mix up with `<lumaris_entity.glsl>`.

Some mistakes went unnoticed before and are errors now:

- a `default` that is not between `min` and `max`
- an `option_macros` that is not `true` or `false`
- more than 1000 values, pages or resources in one list ([§1](FORMAT.md#1-location-and-layout))
- an image with `"size": "shadow"` in a pack without a shadow pass ([§3](FORMAT.md#3-resources))
- a file name that differs from the real one in capital and small letters. In a folder on Windows this used to work, and then the zip of the same pack failed. The error names the file that is there.
- an option called `abs`, `any`, `ceil`, `equal`, `inversesqrt`, `isinf`, `isnan`, `round`, `sign` or `sqrt`. These are GLSL functions, and the headers use them.

Links that lead out of the pack's folder are not read any more.

### What works differently

Your pack still loads, but these may change its picture:

- **Shadow distance.** `distance` of the shadow pass is an upper limit now: the map never reaches past the farthest block the player can see. Take the real value from `frame.shadowDistance` ([§4](FORMAT.md#shadow)).
- **Changes of light.** When only `skyLight` or `blockLight` changes, `world_changes` has the new record `CHANGE_RELIT`. Before, it had `CHANGE_SECTION`, which said that every block of the section had changed ([§3.5](FORMAT.md#what-changed-in-the-world)).
- **Order of lights.** The light list of `world_voxels` has lamps first and lava after them, so a lake of lava no longer leaves lamps out ([§3.5](FORMAT.md#light-sources)).
- **Invisible players.** `world_entities` lists the player even while they are invisible, with the new flag `ENTITY_INVISIBLE`. The game still draws the torch in their hand, so it should still shine. Other invisible entities stay out ([§3.5](FORMAT.md#nearby-entities)).
- **Banners and shields.** If your pack draws their cloth, their dye and patterns go to the `entities` and `hand` programs of the translucent pass. Until now the game lit them itself and put them over everything the pack had drawn ([§4.8](FORMAT.md#48-the-translucent-pass)).
- **Motion of the hand.** `motion_vectors` cover the first-person hand: steps, swings, eating, and how it lags behind when you turn. They were zero there before ([§3.7](FORMAT.md#37-motion-vectors-v1-draft)).
- **Chunks nobody has looked at.** Without Sodium, chunk sections the camera has not seen yet are in the shadow map and in the ray tracing scene too. Only those that lie entirely under the ground are left out ([§4](FORMAT.md#shadow)).
- **Passes that are off.** If only disabled passes write an image, it takes one pixel of video memory. Shaders read the same value from it as before. An image you use with `texelFetch`, with `textureSize` or as a storage image keeps its size ([§4.11](FORMAT.md#411-passes-that-depend-on-options-and-dimensions)).
- **Draws without a texture.** `gameTexture` is white for them. It used to hold whatever was bound last ([§6.4](FORMAT.md#64-game-shaders)).
- **Division by zero.** In a calculation it gives 0 on the spot. Before, only the whole result became 0 ([§5.4](FORMAT.md#54-calculations-with-options)).
- **With Sodium,** `terrainAtlas` has linear filtering, `blockId` is the same as without it, and the normals of slanted faces are off by half a degree at most ([§6.1](FORMAT.md#61-terrain-shaders), [§6.2](FORMAT.md#62-with-sodium)).

### New: the world and its light

- **Ray tracing in hardware.** With `world_rays`, any shader can send rays for exact shadows, reflections and bounced light. Rays hit the faces the game draws, with their holes and textures. Where the graphics card cannot do it, or the player turns it off, the same pass runs without them ([§3.9](FORMAT.md#39-ray-tracing-in-hardware-v1-draft)).
  - With `entities`, rays hit mobs, items, chests and the player too, even out of view.
  - With `moving`, rays hit plants and other blocks where your vertex shader has moved them, so their shadows and reflections sway along. You name the block groups and write no extra shader.
  - `hit.entityId` of enchanted armour is the id of whoever wears it, in view and behind the camera. Other enchanted things have 0.
  - The GPU feature `ray_query` is on only if the card has room for the textures of the scene next to 16 inputs. Otherwise your pack takes its path without rays ([§6.5](FORMAT.md#65-gpu-features)).
- **Far land.** With `far` in the terrain and translucent passes, the land of Distant Horizons goes through your own shaders, into the same images and the same depth as the chunks. For most packs `true` is enough. `frame.farDistance` says how far it reaches, `frame.chunkDistance` where the chunks end, and `feature.far_terrain` whether the player has it ([§4.19](FORMAT.md#419-far-terrain-v1-draft)).
- **Light of a dimension.** `frame.ambientLight` is the light the game gives every place in a dimension or biome, with no sky and no lamp near. With it you can light the Nether, the End and dimensions of mods without knowing their names ([§7](FORMAT.md#7-frame-uniforms)).
- **Light of the game.** Every pass can read `game_lightmap`, the colours the game gives to light. Before, only the programs that draw the world could ([§3](FORMAT.md#built-in-resources)).
- **Blocks.** `terrainTangent()` is the tangent for normal maps, `terrainBlockCenter()` the middle of the block and `terrainBlockLight()` the light it gives. All three work with Sodium too ([§6.1](FORMAT.md#61-terrain-shaders)).

### New: models, the hand and the player

- **The player.** `<lumaris_player.glsl>` has health, hunger, air, armour and damage, where the player looks and which block they aim at. It also tells whether they sneak, swim, glide and so on, and whether the interface is hidden ([§7.1](FORMAT.md#71-the-player-v1-draft)).
- **Held items.** With `item_groups` your shaders can tell what the player holds in each hand, not only blocks ([§4.6](FORMAT.md#item-groups-v1-draft)).
- **A light in the hand.** With `hand_light` it lights the hands and what they hold, including the enchanted items that the game draws itself ([§4.7](FORMAT.md#47-the-hand)).
- **LabPBR on models.** `entityNormalMap` and `entitySpecularMap` in entity and hand programs are the normal and specular maps of mobs, items, armour, chests and other models. Until now only blocks had them ([§6.3](FORMAT.md#63-entity-shaders)).
- **Better maps.** All these maps have proper smaller copies for the distance and move along with animated textures. They may have another size than the texture. They are read in the background and stay when the pack is loaded again ([§3.3](FORMAT.md#33-texture-files)).
- **What the maps mean.** `<lumaris_labpbr.glsl>` decodes their numbers, with the metals of the standard ([§6.6](FORMAT.md#66-material-maps-v1-draft)). `feature.normal_maps` and `feature.specular_maps` say whether the player's resource packs have such maps, so your pack does nothing extra for players without them ([§6.5](FORMAT.md#65-gpu-features)).
- **Faces of models.** `entityMidUv()` and `entityTangent()` do for models what the terrain header does for blocks. `entityFaceNormal()` also gives a normal to blocks carried by entities, which have none of their own ([§6.3](FORMAT.md#63-entity-shaders)).

Only the game could draw the following before. Now your pack can have a program for each:

| Program | Pass | Draws | |
|---|---|---|---|
| `end_portals` | terrain | The starry surfaces of End portals and gateways | [§4.5](FORMAT.md#end-portals) |
| `eyes` | translucent | The glowing eyes of mobs | [§4.5](FORMAT.md#glowing-eyes-and-beams-v1-draft) |
| `beams` | terrain, translucent | Beacon beams | [§4.5](FORMAT.md#glowing-eyes-and-beams-v1-draft) |
| `cracks` | terrain, translucent | The cracks of a block being broken | [§4.5](FORMAT.md#cracks-v1-draft) |
| `outline` | translucent | The outline of the block the player aims at | [§4.9](FORMAT.md#the-block-outline-v1-draft) |

`cracks` and `outline` know the block and its light, so they can follow a block that your pack moves.

### New: particles and sky

- With `particle_groups`, shaders can tell kinds of particles apart and know which block a crumb is from. `hide` can turn off a single kind ([§4.9](FORMAT.md#kinds-of-particles-v1-draft)).
- `world_particles` lists the particles the game has just made, for compute shaders that move and draw their own ([§3.5](FORMAT.md#new-particles)).
- `"lightning"` in `hide` leaves out the game's lightning bolts, so your pack can draw its own ([§2](FORMAT.md#2-packjson)). Bolts come first in `world_entities`, so a crowd of mobs near the player no longer pushes them out of the list ([§3.5](FORMAT.md#nearby-entities)).
- Sky passes can have `storage` like all other passes ([§4.9](FORMAT.md#49-the-games-sky-particles-weather-and-clouds)).
- The flash in the End's sky is documented now: the sky pass gets it as `GAME_CELESTIAL` ([§4.9](FORMAT.md#49-the-games-sky-particles-weather-and-clouds)).

### New: the picture

- **Upscaling.** Add an `upscale` pass, and the player can have the world drawn smaller than the window. Resources written after it have the window's size on their own, and `frame.displaySize` tells that size ([§4.18](FORMAT.md#418-upscaling-v1-draft)).
  - The condition `upscaling` and the macro `LUMARIS_UPSCALING` tell your pack that it is on.
  - `temporal_upscaling` and `LUMARIS_TEMPORAL_UPSCALING` tell it that the upscaler (FSR) averages frames in place of your own anti-aliasing.
  - You can give the pass a `reactive` mask of what moves on its own, and `motion` vectors of your own for glass or leaves that sway.
- **Motion of what you move.** `fullscreen` passes can write `motion_vectors`, to add the motion of what a vertex shader moves, like plants in the wind. Anti-aliasing over time and FSR see it then, and nothing smears ([§3.7](FORMAT.md#37-motion-vectors-v1-draft)).

### New: options and `pack.json`

- **Options that need others.** With a condition like `"needs": "bloom"`, the options screen greys an option out while it has no effect, and tells the player what is missing ([§5](FORMAT.md#5-options)).
- **Calculations** can do more ([§5.4](FORMAT.md#54-calculations-with-options)):
  - `min()`, `max()`, `ceil()` and `floor()` work in all of them.
  - `bool` options and GPU features such as `feature.ray_query` count as 1 or 0. So a buffer can shrink to nothing while the effect that needs it is off.
  - `screen_width`, `screen_height`, `display_width` and `display_height` work in `buffer`, `invocations`, `workgroups` and `max`. A list of screen tiles no longer has to be sized for one resolution.
- **Parts of a pass.** Single entries of `inputs`, `outputs` and `storage` take `"enabled"`, so an effect can bring its own buffer along without a second copy of the pass ([§4.11](FORMAT.md#411-passes-that-depend-on-options-and-dimensions)).
- **Translations.** `pack.name` and `pack.description` in the language files translate the name and the description in the list of packs ([§5.2](FORMAT.md#52-translations)).
- **Small number types.** The GPU features `float16`, `int8`, `storage_16bit`, `storage_8bit` and `subgroup_extended_types` are for shaders and storage buffers ([§6.5](FORMAT.md#65-gpu-features)).

### New: tools, errors and guides

- **F7** lists the slowest passes first. What does not fit on the screen becomes one line with its total. There is room for the times of about 240 passes. Before, a pack with more than about 55 lost the times of the whole frame and the whole pack.
- **F8** has a list with a search field instead of one button for all resources, and a slider for the slice.
- **A pack for a newer Lumaris** says "update Lumaris" before any other error, whatever else is new in it (`format_version` and `min_lumaris`, [§2](FORMAT.md#2-packjson)).
- **Clearer errors** for:
  - a buffer listed in `inputs` or `outputs`
  - a world buffer missing from `storage`
  - `=`, `and`, `or`, quotes and `== true` in conditions
  - a compute pass that needs `invocations`
  - the line of `final` when nothing reaches the screen
- **The guide that draws the world** has a fifth step, [upscaling in three lines](GUIDE_WORLD.md#5-more-frames-per-second), and so has the starter pack.
- **Examples in the documentation** are compiled with every build of Lumaris. Three that did not load as printed are fixed.
- **For mods:** `LumarisApi.packActive()` tells whether a shader pack is on ([mod API](MOD_API.md#asking-whether-a-pack-is-on)).

### Faster

- `traceWorld` and `traceWorldShapes` cross sections of nothing but air in one step. Elsewhere they cross cubes of air of up to 8 blocks. Rays towards the sky or over a lake, like those of reflections, are much cheaper, and they hit the same things as before ([§3.5](FORMAT.md#tracing-blocks)).
- `cascade_intervals` saves time while the camera turns too. Every cascade but the last keeps its map at up to about 7 degrees per frame. Until now the limit was 1.25 degrees, so an ordinary look around had all of them drawn in every frame ([§4](FORMAT.md#cascades)).
- When an option, ray tracing or the dimension changes, Lumaris compiles only the shaders whose code really changes, with `option_macros` too. Until now one `bool` or the first trip to the Nether could rebuild the whole pack ([§5](FORMAT.md#5-options)).

### Fixed

- `world_voxels` notices when a chunk arrives beside one it already has. After a teleport or a portal, buried lights at chunk borders no longer stay in the light list, and colours there are of the right biome. The colours also follow the game's setting "Biome Blend" ([§3.5](FORMAT.md#35-world-voxels-v1-draft)).
- Groups that name tags follow a data pack that changes those tags, for entities as well as for blocks. Chunks are rebuilt only when a block really is in another group now ([§4.4](FORMAT.md#44-block-groups), [§4.6](FORMAT.md#46-entity-groups)).
- Options with names like `position` or `delta` no longer break Lumaris's own shaders ([§5](FORMAT.md#5-options)).

## [0.1.0-alpha.1]

The first version of the format, still a draft. What it could do from the start:

- A pack is a folder or a zip with `pack.json` and shaders in GLSL 460. You declare images, buffers, uniforms and outputs by name. Lumaris works out the order of the passes, and how they wait for each other, from what they read and write.
- There are fullscreen, compute, terrain, entity, hand, translucent, shadow and sky passes, and programs for the game's particles, weather and clouds.
- Shadows can have cascades and colour. Images can have history and mip chains. Passes can repeat, or run only when something changed. The GPU can write work sizes and draw counts, and compute shaders can make geometry.
- The world is there as data: voxels around the camera with block colours, light sources and block shapes, rays through them, nearby entities, and a list of what changed.
- Packs have options, profiles, pages and translations, and conditions on options, dimensions and GPU features.
- F6 reloads a pack, F7 shows GPU times, and F8 shows any image or buffer of the pack.
- There are guides for [a first pack](GUIDE.md), for [a pack that draws the world](GUIDE_WORLD.md) (the result is in [`starter/`](../starter)), and for [moving a pack over from OptiFine](PORTING.md). The code in them is free to use (CC0).
