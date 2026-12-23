# Changelog

All notable changes to this project are documented here.
The project follows [Semantic Versioning](https://semver.org/); while the pack format is evolving it stays on `0.x`.

## [Unreleased]

### Added
- `hide` takes a condition for each element, `"hide": { "clouds": "clouds != game" }`, so the player can choose between the game's clouds and the pack's.
- The size of `world_voxels`, its number of lights and `world_entities` can follow an option or a calculation, for quality settings.
- `"as"` on an entry of `inputs`, `outputs` or `storage` says what the shaders call it. One resource can be read twice in different ways without rewriting the whole list as an object.
- `worldVoxelOriginPrevious()`: where the volume was in the last frame, for light that spreads from block to block.
- `VOXEL_TRANSLUCENT` marks stained glass, ice, slime and honey in `world_voxels`: rays can take the colour of the glass they pass.
- `"shape": true` in `world_voxels`: the real shape of every block, to 1/16 of a block, taken from its model. `traceWorldShapes` traces rays through it, so light passes between the rails of a fence, over a slab and through the gaps in leaves; before, every block was a full cube for a ray. `worldVoxelShape` and `voxelShapeSolid` tell whether a point is inside something solid. Like `"colour"`, it takes a condition on the pack's options and costs nothing while it is off.
- The format reference says what an update may change once version 1 is frozen, and what happens when a new built-in name is one a pack already uses.
- The code in `starter/` and in the guides is free to use in your own packs (CC0).

### Changed
- Lumaris runs on Minecraft 26.4.1 too, the same jar works on both versions.
- Names that start with `lumaris` belong to Lumaris: options, resources, names in shaders and included files cannot use them. Before, only `lumaris_` was refused, and not everywhere.

### Fixed
- Rain, particles and water that a pack draws in its translucent pass no longer cover the first-person hand when they are very close to the camera.
- A shader without `void main()` says so in plain words, and errors without a line name the file once.
- Every line Lumaris writes to the log starts with `[Lumaris]`, and a wrong option value in the config is reported once instead of twice.
- `frame.cameraFract` is always below 1. With the camera a hair before the next block it rounded up to 1, and a pack that keeps light in a volume around the camera read it one block off every frame.
- The list of light sources keeps lamps covered by a carpet, a slab, stairs or a fence; before, only blocks the game lets light through completely counted as open.
- One unexpected end of the game no longer turns the selected pack off: another mod may have crashed, or the game was closed in the task manager. The pack is turned off when it happens twice in a row.
- Block groups and the voxel volume are updated once, on the render thread, when a data pack reload changes block tags in singleplayer; the integrated server's thread no longer touches them.
- A pack that repeats a pass over mip levels is no longer turned off when the window gets too small for the smallest of them: repetitions without a level to write are skipped.
- When the GPU driver refuses the pipeline for the game's particles, sky, clouds or weather, the pack is turned off with a message. Before, they silently disappeared and only the log said why.
- A model of another mod that fails while it is drawn only into the shadow map no longer crashes the game; the pack is turned off with the cause, as for other errors.
- Small things that kept a pack from loading: a file that starts with a byte order mark, a `/* */` comment before `#version`, a folder or zip with one more folder around the pack ("Download ZIP" on GitHub), and `.ZIP` in capitals.
- `"clear": [4294967295]` clears unsigned formats to that value; before, everything above 2147483647 silently became 2147483647. A value the format cannot hold, also `-1` for an unsigned one, is an error with a line now.
- A typo in `config/lumaris.json` no longer costs the settings of every pack: a file that cannot be read is kept as `lumaris.json.bad` when Lumaris writes a new one. The file is also replaced in one step, so a crash cannot leave half of it.
- With a pack that uses `world_entities`, the world you left no longer stays in memory while you are in the menu.
- Items in the first-person hand no longer disappear with a pack that draws entities but has no `hand` program, and the totem of undying animation shows with packs that draw the hand.
- Another mod's own feature renderer no longer turns off a pack that draws entities.
- Temporal anti-aliasing smooths terrain with Sodium also for packs that leave the terrain to the game: Sodium now draws it with the pack's jitter.

## [0.1.0-rc.1] - 2026-12-21

Release candidate for testing, not published. Packs still use format version 0; the v1 draft is frozen after shader authors have
looked at it, and the first release follows that.

### Added
- `"colour": true` in `world_voxels`: every voxel also carries the block's colour, the average of its textures with grass, leaves and water tinted by the biome, and how opaque it is (`worldVoxelColour`). Reflections, bounced light and particles can look like the block they come from without a shadow pass. Like `enabled`, it takes a condition on the pack's options, so the colours cost nothing while the effects that use them are off.
- `min_lumaris` in `pack.json`: the oldest Lumaris a pack needs. An older one refuses the pack and says to update, and an unknown field mentions that the pack may need a newer Lumaris.
- Number options can list the only values they take, `"pixel_size": { "values": [1, 2, 3, 4, 6, 8] }`, like `// [1 2 3 4 6 8]` in OptiFine; the options screen cycles through them.
- Number fields in `pack.json` take calculations with options, `"scale": "1 / pixel_size"`, and a resource's `scale` can follow an option.
- Passes can skip frames with `update`: run once, every few frames, or when the camera moves or turns, the sun moves, the weather or the world changes. `frame.age.<pass>` says how old the result is.
- Compute passes can give their size in `workgroups`, like `workGroups` in OptiFine, as well as in `invocations`. Both, and the vertex and instance counts of draws, can come from a buffer a shader wrote. Lumaris clamps them on the GPU to limits in `pack.json`, so a wrong count cannot hang the GPU.
- Terrain, translucent and shadow passes can draw geometry made by the pack (`generated`): it has the depth test of the world, lands in the gbuffer and casts shadows.
- `world_changes`: a ring of what changed in the voxel volume (sections loaded, changed or gone, light sources added or removed), so a pack can update its own data only where the world changed.
- Entities in `world_entities` carry their look direction, eye height, age, the blocks in their hands and the light they give; new flags for players, dropped items, mobs, water and ground.
- Draw instanced triangles from compute buffers with `draw` and a custom vertex shader.
- Optional `world_entities` snapshots expose nearby entities, their bounds, movement, groups and instance IDs to shaders.
- Packs can list emitting blocks in the streamed world volume and trace rays through it with `traceWorld`.
- Fullscreen and compute passes can repeat. Pick a mip level by name, or walk a chain in either direction with `bloom[i]` and `bloom[r]`. Manual mipmaps let the pack choose its own filter.
- Shaders declare samplers, images, buffers, outputs and what one stage hands to the next by name, as in OptiFine: `uniform sampler2D lit;`, `out vec4 color;`. Sets, bindings, locations and image formats are filled in; numbers still work.
- Short forms in `pack.json`: named entries instead of lists of objects, options like `"bloom_strength": [0.6, 0.0, 2.0]`, groups like `"foliage": "#leaves vine"`, shaders found by the name of the pass, comments, and options and groups in files of their own.
- Built-in vertex shaders for terrain, models, sky, particles, weather and clouds, and built-in shaders for shadow passes: most passes need one fragment shader.
- Pages in the options screen (`pages`), like `screen` in OptiFine.
- A second guide that builds a pack with sunlight, shadows and water, and the pack itself in `starter/`.
- `cascade_intervals` on a shadow pass: far cascades are drawn every few frames and kept in between. Shadows take about half the time with `[1, 1, 2, 4]`.
- A first-pack tutorial, a manual OptiFine porting guide and a task index in the format reference.
- Optional normal and specular textures aligned to the block atlas, loaded from active resource packs.
- Dynamic shader settings in `frame.options` can change without reloading the pack or losing history.
- Search shader packs by name or ID, show optional pack icons and load pack translations for settings and profiles.
- Client material registrations and draw categories for compatible mod entity pipelines.
- Render scale in frame uniforms and reserved capability names for upscaling, ray queries and advanced GPU paths.
- On-demand motion vectors from scene depth and tracked translations of visible opaque entities.
- F8 resource viewer for images, history, depth, volumes and buffers with channel, gain, zoom and slice controls. Motion previews show both signs around neutral grey.
- Optional world voxels with block groups, light and material flags, updated by chunk section.
- Fabric project skeleton for Minecraft 26.4 (client-only mod, Java 25).
- CI build on GitHub Actions.
- Pack format version 0 (`docs/FORMAT.md`): `pack.json` with resources, fullscreen and compute passes, options, built-in `scene_color`/`scene_depth`, frame uniforms.
- Pack runtime on raw Vulkan: GLSL 460 compiled with shaderc at load time, options as specialization constants, passes recorded into the game's frame submission.
- Packs from folders or zips in `.minecraft/lumarispacks/`, selected in `config/lumaris.json`; F6 reloads.
- Errors in a pack disable it and are reported in chat/toast and the log with file and line; the game keeps running as vanilla.
- Lumaris stays inactive on the OpenGL backend and says so once.
- Render graph: pass order computed from inputs and outputs, unused passes skipped, errors for cycles, missing writers and resources with two writers.
- Synchronisation between passes derived from their inputs and outputs instead of a full barrier after every pass.
- History resources are ping-pong pairs (no copy per frame); `frame.historyValid` tells when `prev:` is empty.
- `jitter` in pack.json: sub-pixel jitter of the world projection for temporal anti-aliasing; `frame.jitter` and `frame.cameraMotion` uniforms.
- `terrain` passes: the opaque terrain redrawn with pack shaders into several targets at once (gbuffer), depth-tested against the game's depth.
- `<lumaris_terrain.glsl>`: decoded terrain vertices (position, normal, tint, shade/AO, uv, light, block id), atlas and lightmap.
- `block_groups` in pack.json: block ids and tags mapped to ids that terrain shaders read, as `block_<name>` constants.
- `LUMARIS_VERTEX_SHADER` / `LUMARIS_FRAGMENT_SHADER` / `LUMARIS_COMPUTE_SHADER` defines.
- `shadow` pass: the opaque terrain drawn from the sun (or the moon at night) into the built-in `shadow_depth`, with its own chunk culling against the shadow box. Resolution and distance can be set by options.
- `"compare": true` on a `shadow_depth` input: depth comparison sampler (`sampler2DShadow`, hardware 2x2 PCF).
- Shadow uniforms: `shadowViewMatrix`, `shadowProjectionMatrix`, `shadowLightDirection`, `shadowMapSize`, `shadowDistance`.
- Shader pack screen in Video Settings: lists the packs in `lumarispacks/` (with parse errors), selects one, opens the pack folder.
- Pack options screen generated from `options` in pack.json: toggles, value cycles, sliders and text fields, reset to defaults; saved to `config/lumaris.json`.
- Optional `name` and `description` on options for the options screen.
- English and Russian translations.
- Built-in `hand_depth`: depth of the first-person hand alone (0 elsewhere), usable as a hand mask.
- `light_step` on the shadow pass: the shadow light direction moves in steps (default 0.5°), so shadow edges no longer crawl as the sun moves.
- F7 overlay: FPS, frame time and GPU times from timestamp queries for the game's world, its opaque terrain, the whole pack, each pass and the GUI.
- Terrain and shadow passes work with Sodium 0.9.4: they draw from Sodium's chunk meshes, with block ids, normals, tint and shade, through the same `<lumaris_terrain.glsl>` functions. Sodium is optional and not bundled.
- World mode: with a terrain pass, the pack draws the opaque terrain and the game's depth before the game's main pass; the game skips its own opaque terrain and sky, and `scene_color` becomes the overlay of what the game drew on top (premultiplied, coverage in alpha). The full example pack gains about 20% FPS.
- Built-in `sky_color`: the game's sky alone, drawn only when a pass reads it.
- Frame uniforms `thunder`, `moonPhase`, `starBrightness`, `skyColor`, `fogColor`, `sunsetColor`, `fogRange`.
- Entity programs (`entities` in terrain and shadow passes): the pack draws mobs, block entities and items in the world into its gbuffer and the shadow map, through `<lumaris_entity.glsl>`; the game skips them.
- `entity_groups` in pack.json: entity and block entity types mapped to ids that entity shaders read, as `entity_<name>` constants.
- `hide` in pack.json: turn off the game's round entity shadows, clouds, weather, vignette or the water texture over the screen.
- Hand programs (`hand` in the terrain pass): the pack draws the first-person arm and held items into its gbuffer and `hand_depth` with the hand's projection; the game draws only glint and translucent parts on top.
- Frame uniforms `handProjectionMatrix` and `handProjectionMatrixInverse`.
- `translucent` passes: the pack draws water, other translucent blocks, translucent models and translucent parts of the hand with forward shading into its own layer, after its opaque world; the game leaves them out of the overlay. Works with Sodium.
- Built-in `translucent_depth`: depth with the nearest translucent surface.
- `sky` passes: the pack draws the game's sky elements (sky dome, sunrise glow, sun, moon, stars, end sky) with its own shaders into its own HDR resources.
- `particles`, `weather` and `clouds` programs in the translucent pass: the pack draws the game's particles, rain, snow and clouds into its translucent layer, lit like the rest of its world.
- `<lumaris_game.glsl>`: the game's sky, particle, weather and cloud vertices in one form, with `gameElement()` telling what is drawn.
- Frame uniform `fogEnd`: the distances at which the game fades the sky into the fog and clouds out, so packs can fade far clouds like the game.
- Cascaded shadow maps: `cascades` (1–4), `cascade_fit` (`view` around what the camera sees, or `camera` squares), `cascade_distances` and `cascade_split` on the shadow pass, all of them bindable to options. `shadow_depth` is then a 2D array with a layer per cascade; per-cascade matrices, sizes and ends in the frame uniforms; `shadowCascade` in the terrain and entity uniforms.
- `<lumaris_shadow.glsl>`: picking the cascade for a position, fading between cascades, texel size and depth scale per cascade.
- Coloured and translucent shadows: resources with `"size": "shadow"` as colour outputs of the shadow pass (cleared to white, layered with cascades), a `translucent` program for the translucent layer with blending, and the built-in `shadow_depth_translucent` (depth of the translucent layer alone; `shadow_depth` holds only what blocks the light).
- Fullscreen and compute passes whose results a world pass reads run in the world slot too (shadowcomp-style processing of the shadow targets); compute passes over layered resources dispatch one z slice per cascade.
- The player casts a shadow in first person, and so do entities and block entities outside the camera's view (with an `entities` program in the shadow pass; `entity_distance` limits it).
- Option profiles: `profiles` in pack.json are presets of option values with a button on the options screen.
- Optional GPU features (`requires`, `LUMARIS_FEATURE_...` macros, `feature.<name>` in conditions): stores in vertex and fragment shaders, independent blending and others, as far as the GPU has them.
- More resource formats: 8-bit, 16-bit UNORM, `rgb10a2` and integer ones. Compute passes write any format the GPU can store; a format the GPU cannot use is replaced by a wider one.
- Resources with a fixed size or three dimensions, clear values, mipmaps; `wrap` on inputs.
- Textures from the pack's files: PNG and raw texels, 2D and 3D.
- Options as preprocessor macros (`"preprocessor": true`).
- Storage images and storage buffers for any pass (`storage`), `invocations` for compute passes.
- Several passes can write one resource; they run in the listed order.
- Each program can choose which outputs it writes (`writes`) and how it blends (`blend`), also per output.
- `enabled` and `bypass`: passes and programs switched by options, dimension and GPU features. `dimensions`: named groups of dimensions, so the Nether and the End can have passes and shader code of their own.
- Geometry and tessellation shaders in programs that draw geometry, on GPUs that have them.
- Block states in `block_groups` (`minecraft:redstone_lamp[lit=true]`), `midUv` in terrain vertices, `directional_shade` for ambient occlusion without the darker block sides, and one resource as two inputs that are sampled differently.
- `wetness_time` in pack.json: how fast `frame.wetness` follows the rain.
- `biome_groups` with smoothed weights at the camera, `sun_tilt`, and much more frame data: world time, dimension, fluid, light and climate at the camera, effects, held light, lightning, end flashes.
- Benchmark for development: `./gradlew bench` and `benchFull`, with a baseline and reference pictures to compare with (`bench/README.md`). Not part of the jar.

### Changed
- Lumaris names the exact Minecraft version it runs on (26.4): it reads parts of the renderer that are not an API, so a later 26.4.x has to be checked first.
- With a Sodium version Lumaris does not know, a pack that draws the world says so and does not load, instead of loading and showing the world without its terrain. Packs that only change the finished picture still work.
- The mod is called Lumaris now, it was Refract. The mod id is `lumaris`, packs go in `.minecraft/lumarispacks/` and settings in `config/lumaris.json`. Packs need the new names too: `<lumaris.glsl>` and the other headers, `LUMARIS_` macros.
- `world_voxels` can stand anywhere in a pass's `storage`, like the other world buffers, instead of first. Its header gives `worldVoxelOrigin()` and `worldVoxelSize()`; the `lumarisWorld` block is gone.
- The shadow pass takes less CPU time with Sodium: chunk sections are looked through once per frame instead of once per cascade and layer.
- With Sodium, packs no longer draw the sides of blocks that face away from the camera or, in the shadow map, from the light: 11–18% more FPS in the example pack at 24 chunks. It follows Sodium's **Use Block Face Culling** setting.
- F6, option changes and profiles reload a pack much faster: shaders whose text and includes did not change are not compiled again, pipelines come from a cache kept for the session, and chunks are rebuilt only if the pack's block groups or vertex format changed.
- Lumaris refuses to start next to Iris: both change Sodium's chunk vertex format, so together a pack's terrain would read the wrong vertex layout.
- With cascades, shadows near the camera are about as sharp at the sides of the screen as in the middle: cascades end at distances from the camera. Every cascade reaches as far towards the light as the last one, so far mountains shade the ground nearby in the morning and evening.
- With Sodium, chunks behind the game's fog are drawn for packs (`fog_culling` turns that off).
- Cascades with `cascade_fit: "view"` draw only casters that can shadow something in view: with Sodium up to 65% fewer chunk sections and about 20% more FPS in the example pack.
- `block_groups` is limited to 65535 groups.
- Format version 0: passes no longer run in listed order; a resource can have only one writer per frame. The `_pad0` uniform became `historyValid`.
- Terrain and shadow passes run before the game's main pass and cannot read `scene_color`, `scene_depth`, `hand_depth` or results of later passes.
- The game's "improved transparency" is off while a pack with a terrain pass is active.

### Fixed
- Shadow passes of packs without a terrain pass saw block id 0 everywhere: block groups now reach the shadow pass too.
- Without Sodium, block ids come from two hooks, one in the game and one in Fabric API's renderer. If a Fabric API update changed its renderer, blocks would silently get random ids; now packs that need block ids refuse to load with a message.
- In third person the block outline, particles and name tags behind the player no longer show through the player: translucent models (player skins) now leave their depth before the game draws those.
- The list of light sources no longer fills up with buried blocks and the inside of lava lakes. It can also leave out weak emitters (`min_emission`) and whole block groups (`exclude`).
- Entity velocity in `world_entities` comes from interpolated positions: other players were always standing still, and mobs moved differently from what was drawn.
- World voxels: a chunk section that changed went missing for a few frames, so light computed from voxels could blink. It now shows its old blocks until the new ones are uploaded, and filling a section is several times faster.
- Restore the benchmark world and settings before every client run, even when the previous session added files that Gradle did not track.
- Packs with dimension groups can be listed and selected before joining a world.
- Casters at a low sun went missing from the shadow map when looking towards the sun through a spyglass.
- With Sodium, `sky_color` and the pack's sky were missing under water.
- Temporal effects carried over the old picture after a teleport or a change of world; `time` lost precision after hours of play.
- With Sodium the pack list could not be opened from the game, only by editing `config/lumaris.json`: Sodium replaces the video settings screen. Lumaris now has a page in Sodium's settings.
- After the game crashed while a pack was loading or drawing a world (a GPU hang, a driver crash), the pack stayed selected and could crash the game again on the next world. It is turned off on the next start, with a message saying why.
- An error late in loading a pack left it half active after the "pack disabled" message.
- An error while a pack that draws the world renders still crashed the game when its "improved transparency" setting was on (the highest graphics preset turns it on). Now the pack is disabled with a message, as with the setting off.
- Compute shaders whose workgroup size comes from an option (`local_size_x_id`) ran with the wrong number of workgroups: far too many, or too few to fill the image.
- With a pack that draws the world (a `terrain` pass), glowing entities had no outline, the game's post effects (the view of a spectated creeper or enderman, `/posteffect`) hid the whole world, and new worlds got an empty icon. The pack now finishes its image before the game does all that, so it works on the pack's picture. `scene_color` therefore no longer contains the game's post effects.
- Option ids that are reserved words in GLSL (`filter`, `sample`, `input`...) or clash with another option's enum constants gave a puzzling error in a shader; the message points to `pack.json` now.
- A pass with more outputs than the GPU supports, or a compute shader with a too large `local_size`, crashed the game. Packs are checked against the GPU's limits when they load.
- Shaders that do not fit their pass (a wrong binding or type, a missing or extra output, a `buffer`, `double`...) were undefined behaviour and could crash the game. They are checked when the pack loads and reported with file and line.
- A fullscreen pass with a `"size": "shadow"` output next to a screen-sized one crashed the game; it is an error in `pack.json` now.
- A deeply nested `pack.json` or a zip that unpacks to gigabytes crashed the game, even from the pack list. Such packs are listed with an error; from zips only the files in use are read.
- `#include` of a path with a space at its end (or another name Windows does not allow) crashed the game, and files that include each other in a cycle froze it. Both are errors with file and line now.
- An error while a pack renders no longer crashes the game: the pack's Vulkan objects are freed only after the GPU has finished the frame that uses them. Errors while collecting models for the shadow map are caught too.
- Stutter while flying over the world at long render distances with a shadow pass (without Sodium): the list of chunk sections for the shadow map was built from scratch for every cascade.
- Player bodies cast no shadow, only their armour and held items did.
- Water flickered in patches while the camera moved (for example flying down toward a lake): the translucent pass read chunk index data the game had already moved to another place in the same frame.
- A rare crash when compiling shaders with includes: include buffers were freed by reading them as zero-terminated strings.
- The hand disappeared behind blocks with a terrain pass active when standing close to a wall: terrain targets now stay empty under the hand.
- Vulkan objects of the active pack leaked when the game was closed (found with the validation layers).
