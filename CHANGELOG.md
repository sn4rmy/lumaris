# Changelog

All notable changes to this project are documented here.
The project follows [Semantic Versioning](https://semver.org/); while the pack format is evolving it stays on `0.x`.

## [Unreleased]

The short version: Amber Hour has a new look, from the sky to the Nether, with bigger clouds, bounced light, metal and polished stone that shine, wet ground and puddles, pieces of broken blocks, smoke and glowing portals, and shadows of lamps cost about half as much. There is upscaling with FSR 3.1 for more frames per second, and ray traced shadows and reflections for graphics cards that can do it. Packs load about three times faster.

### For players
- Shader packs made for OptiFine and Iris run in Lumaris: put them into the folder as they are and pick one from the list. Their own profiles, settings, pages and languages are there too. `docs/LEGACY_COMPAT.md` says which packs were tried and what is still missing.
- Distant Horizons 3.5 or newer works with Lumaris: the land it shows thousands of blocks away is drawn by the shader pack, with its light, shadows, water, fog and clouds, and the place where the chunks end does not show. Amber Hour does it, and so do packs for OptiFine and Iris that support the mod, such as Photon, Complementary, BSL or Bliss. Other packs show the world without that land.
- All packs live in `.minecraft/shaderpacks/` now, like everywhere else. The folder `lumarispacks` of the first alpha is no longer read: move your packs over.
- Upscaling, on the pack's options screen: the world is drawn smaller than the window and enlarged, for more frames per second. There are two upscalers to choose from: AMD FSR 3.1, sharper, and a simple stretch, faster and softer. The interface and outlines stay sharp. Off by default, and only for packs that support it; Amber Hour does. Works on graphics cards of any brand.
- A block of another mod whose colour cannot be worked out no longer turns the pack off: it counts as grey, and the log names it.
- Packs load about three times faster. On an RTX 3060 the very first load of Amber Hour went from 7 seconds to 2.5, later ones from 3 to about 1.
- Changing a setting of a pack builds only what the setting changes, and the first trip to the Nether no longer stops the game for seconds.
- The game no longer freezes for a moment at the first rain or the first particles after a new pack was loaded.
- No more frame with holes in the terrain just after joining a world.
- Shadows are a little finer at small render distances: the shadow map no longer covers land that is too far away to be seen.
- Without Sodium, what is behind you casts its shadow right after joining a world, a teleport or a change of settings, and the sun no longer shines through hills you have not looked at yet.
- Zips with file names in Russian or other old encodings open.
- When a pack runs out of video memory, the message says so and what to do about it.
- The quality profile you chose is remembered by name. When an update of a pack changes a profile, you get the new version of it and keep your own changes. Until now an update could leave you with a mix of old and new values.
- Settings that change nothing at the moment are grey, and their tooltip says what to turn on first. Tooltips on the settings screen appear after a second, not at once.
- Messages from the start of the game, like "Lumaris needs Vulkan" or an error in a pack, wait for the end of the loading screen instead of getting lost behind it.
- The list of packs notices new packs in the folder by itself, and you can drop zips and folders into the window.
- The button in the video settings shows the pack you have just chosen, no longer the one from before.
- A key for the list of packs: "Shader packs" in the controls, with no button assigned at first.
- With Sodium, packs read block textures as smoothly as without it: the edges inside them are a little softer.
- With Sodium, water next to stained glass or ice looks like water everywhere. Pieces of it were drawn like glass.
- In reflections with ray tracing: the beam of an End crystal is no longer a few black stripes, and enchanted compasses and clocks are there.
- When a pack stops with an error, mobs no longer turn black for a moment.
- With the game's "Improved Transparency", players cast shadows in packs that leave the drawing of the world to the game.
- Ray tracing with little video memory: when the memory is full, what is near stays and what is far away is left out. Before, a wall you had just built could be missing in reflections. A pack is no longer turned off when the memory runs out for a moment.
- Ray tracing gives its video memory back when you leave a world, and takes less of it with a long ray distance.
- Effects that are turned off take less video memory: about 50 MB less in Amber Hour on Low at 2560×1440, 20 MB at 1280×720.
- Banners seen at an angle are no longer covered in stripes and dots, and neither are the eyes of endermen and spiders.

### For pack authors
- Changed in the format, so packs for `0.1.0-alpha.1` may need an edit:
  - One spelling, `color`: the field `color` of `world_voxels` and its shader names `worldVoxelColor()` and `LUMARIS_VOXEL_COLOR` (§3.5) were spelled `colour`.
  - The header of `world_entities` is `<lumaris_world_entities.glsl>`, not `<lumaris_entities.glsl>`, which was too easy to mix up with `<lumaris_entity.glsl>`.
  - Sections like `passes` and `resources` are objects only: `"passes": { "sky": { ... } }`. A list of entries with a `name` or `id` inside is an error now (§2.1).
  - `null` for `final`, `jitter` or a program is an error: leave the field out.
  - `feature.dlss`, `feature.bindless`, `feature.async_compute` and `feature.mesh_shaders` are gone. They were always false.
- Sizes that follow the window: `screen_width`, `screen_height`, `display_width` and `display_height` in calculations for `buffer`, `invocations`, `workgroups` and `max` (§5.4), and `ceil()` and `floor()` in all calculations. A list of screen tiles no longer has to be sized for one resolution.
- `far` in the terrain and translucent passes (§4.19): the land of Distant Horizons goes through the pack's own shaders into the same images and the same depth as the chunks. `true` is enough for most packs. `frame.farDistance` says how far it reaches, `frame.chunkDistance` where the chunks end, `feature.far_terrain` whether the player has it.
- The `upscale` pass (`docs/FORMAT.md` §4.18) and `frame.displaySize`. Resources written after the pass have the window's size on their own. The condition `upscaling` and the macro `LUMARIS_UPSCALING` tell a pack that it is on, `temporal_upscaling` and `LUMARIS_TEMPORAL_UPSCALING` that the upscaler (FSR) averages frames in place of the pack's own anti-aliasing, and the pack can give the pass a `reactive` mask of what moves on its own and `motion` vectors of its own, for glass or leaves that sway.
- `particle_groups` (§4.9): shaders can tell kinds of particles apart, and which block a crumb is from, and `hide` can turn off one kind.
- `world_particles` (§3.5): a list of the particles the game has just made, for compute shaders that move and draw their own.
- `world_rays` (§3.9): ray tracing in hardware, for exact shadows, reflections and bounced light. Rays see the faces the game draws, with holes and textures, in any shader of a pack. On graphics cards that cannot do it, or when the player turns it off, the same pass goes on without them. With `entities` the rays meet mobs, items, chests and the player too, also those out of view.
- Calculations with options (§5.4) take `bool` options too, as 1 or 0, so a buffer can shrink to nothing while the effect that needs it is off. GPU features (`feature.ray_query`) count the same way, and there are `min` and `max`.
- `motion_vectors` cover the first-person hand too: steps, swings, eating, lagging behind a turn. They were zero there before.
- `world_voxels` (§3.5) notices when a chunk arrives beside one it already has: after a teleport or a portal, buried lights at chunk borders no longer stay in the light list, and colours there are of the right biome. They follow the game's setting "Biome Blend" as well.
- After a change of an option, of ray tracing or of the dimension, only the shaders whose code really changes are compiled again, also with `option_macros` (§5). Until now one `bool` or the first trip to the Nether could rebuild the whole pack.
- F7 lists the slowest passes first, and what does not fit on the screen as one line with its total.
- F8 has a list with a search field instead of one button for all resources, and a slider for the slice.
- F7 has room for the times of about 240 passes. From some 55 on, the times of the whole frame and the whole pack were missing.
- `traceWorld` and `traceWorldShapes` cross sections of nothing but air in one step, and in all others cubes of air of up to 8 blocks. Rays towards the sky or over a lake, like those of reflections, are much cheaper; what they hit stays the same.
- `world_changes` (§3.5) tells changes of light apart from changes of blocks: when only `skyLight` or `blockLight` changes there is the new record `CHANGE_RELIT`. Before, `CHANGE_SECTION` said that every block of the section had changed.
- `distance` of the shadow pass (§4) is an upper limit now: the map never reaches past the farthest block the player can see. Shaders take the real value from `frame.shadowDistance`.
- Without Sodium, chunk sections the camera has not seen yet are in the shadow map and in the ray tracing scene too, except for what lies entirely under the ground.
- The light list of `world_voxels` (§3.5) has lamps first and lava after them, so a lake of lava no longer leaves lamps out.
- `world_entities` (§3.5) lists the player also while invisible, with the new flag `ENTITY_INVISIBLE`: the game still draws the torch in the hand, so it should still shine. Other invisible entities stay out.
- A pack made for a newer Lumaris says "update Lumaris" before any other error, whatever else is new in it (`format_version`, `min_lumaris`, §2).
- File names have to match in capital and small letters too, also in a folder on Windows, where the zip of the same pack would have failed. The error names the file that is there. Links that lead out of the pack's folder are not read (§1).
- Clearer errors: a buffer listed in `inputs` or `outputs`, a world buffer missing from `storage`, `=`, `and`, `or`, quotes and `== true` in conditions, a compute pass that needs `invocations`, the line of `final` when nothing reaches the screen.
- New errors for what went unnoticed: a `default` outside `min` and `max`, an `option_macros` that is not `true` or `false`, more than 1000 values, pages or resources in one list (§1), an image with `"size": "shadow"` in a pack without a shadow pass (§3).
- Options cannot be called like the GLSL functions `abs`, `any`, `ceil`, `equal`, `inversesqrt`, `isinf`, `isnan`, `round`, `sign` and `sqrt`, which the headers use. Names like `position` or `delta` no longer break Lumaris's own shaders.
- A division by zero in a calculation (§5.4) is 0 on the spot, no longer only for the whole result.
- `needs` of an option (§5): a condition like `"needs": "bloom"`. While it is false, the options screen greys the option out and tells the player what is missing.
- `pack.name` and `pack.description` in the language files (§5.2) translate the name and the description in the list of packs.
- `end_portals` in the terrain pass (§4.5): a program of the pack's own for the starry surfaces of End portals and gateways, which only the game could draw before.
- `<lumaris_player.glsl>` (§7.1): health, hunger, air, armour, damage, where the player looks and which block they aim at, whether they sneak, swim, glide and so on, and whether the interface is hidden.
- `hand_light` (§4.7): a light in the player's hand lights the hands and what they hold, enchanted items too, which the game draws itself.
- `item_groups` (§4.6): shaders can tell what the player holds in each hand, not only blocks.
- `eyes` in the translucent pass and `beams` in the terrain and the translucent pass (§4.5): programs of the pack's own for the glowing eyes of mobs and for beacon beams, which only the game could draw before.
- `motion_vectors` can be written by `fullscreen` passes (§3.7), to add the motion of what a vertex shader moves, like plants in the wind. Anti-aliasing over time and FSR see it then, and it no longer smears.
- `cracks` in the terrain and the translucent pass (§4.5) and `outline` in the translucent pass (§4.9): programs of the pack's own for the cracks of a block being broken and for the outline of the block you aim at. Both know the block and its light, so they can follow a block that the pack moves.
- `moving` in `world_rays` (§3.9): rays meet plants and other blocks where the pack's vertex shader has moved them, so shadows and reflections by rays sway along. The pack names the block groups and writes no extra shader.
- `"lightning"` in `hide` (§2): the game leaves out its lightning bolts, for packs that draw their own. Bolts come first in `world_entities` (§3.5), so a crowd of mobs near the player no longer pushes them out of the list.
- Normal and specular maps of resource packs (LabPBR) work on mobs, items, armour, chests and other models too: `entityNormalMap` and `entitySpecularMap` in entity and hand programs (§6.3). Until now only blocks had them.
- These maps (§3.3) have proper smaller copies for the distance, move along with animated textures, and may have another size than the texture. They are read in the background and stay when the pack is loaded again.
- `feature.normal_maps` and `feature.specular_maps` (§6.5): whether the player's resource packs have such maps. A pack does nothing extra for players without them.
- `<lumaris_labpbr.glsl>` (§6.6): what the numbers in the maps mean, with the metals of the standard.
- `"enabled"` on single entries of `inputs`, `outputs` and `storage` (§4.11), so that an effect can bring its own buffer along without a second copy of the pass.
- `frame.ambientLight` (§7): the light the game gives every place in a dimension or biome, with no sky and no lamp near. With it a pack can light the Nether, the End and dimensions of mods without knowing their names.
- For mods: `LumarisApi.packActive()` tells whether a shader pack is on (`docs/MOD_API.md`).
- `terrainAtlas` (§6.1) has linear filtering with Sodium too, and `blockId` and the normals of slanted faces (§6.2) are the same with and without it.
- Groups that name tags (§4.4, §4.6) follow a data pack that changes those tags, for entities as well as for blocks. Chunks are rebuilt only when a block really is in another group now.
- `hit.entityId` of rays (§3.9): enchanted armour has the id of who wears it, in view as well as behind the camera. Other enchanted things have 0.
- What only passes write that are not enabled (§4.11) takes one pixel in video memory. Shaders read the same value from it. With `texelFetch`, `textureSize` or as a storage image it keeps its size.
- `ray_query` (§6.5) is there only if the GPU has room for the textures of the ray tracing scene next to 16 inputs. Otherwise the pack takes its path without rays, where it was turned off with a strange message before.
- The flash in the End's sky is documented: the sky pass gets it as `GAME_CELESTIAL` (§4.9).
- The dye and the patterns of banners and shields go to the `entities` and `hand` programs of the translucent pass (§4.8), if the pack draws their cloth. Until now the game lit them, over everything the pack had drawn.
- The guide that draws the world has a fifth step, upscaling in three lines, and so has the starter pack. The examples in the documentation are compiled with every build of Lumaris now; three that did not load as printed are fixed.
- `cascade_intervals` (§4) saves time while the camera turns too: every cascade but the last keeps its map at up to about 7 degrees per frame. Until now 1.25 degrees, an ordinary look around, had all of them drawn in every frame.
- `terrainTangent()`, `terrainBlockCenter()` and `terrainBlockLight()` (§6.1): the tangent for normal maps, the middle of the block and the light it gives, also with Sodium.
- `entityMidUv()`, `entityTangent()` and `entityFaceNormal()` (§6.3): the same for models, and a normal for blocks carried by entities, which have none.
- `game_lightmap` (§3): every pass can read the colours the game gives to light, not only the programs that draw the world.
- `gameTexture` (§6.4) is white for draws without a texture. It held whatever was bound last.
- Sky passes (§4.9) can have `storage` like all other passes.
- New GPU features (§6.5): `float16`, `int8`, `storage_16bit`, `storage_8bit` and `subgroup_extended_types`, for small number types in shaders and storage buffers.

### Amber Hour
- With Distant Horizons the land goes on to the horizon: hill after hill fades into the air, mist lies in far valleys, forests and mountains out there have light and shade, villages glow at night, and a mountain far away hides the low sun. "Distant haze" on the page "Air and fog" and "Distant shadows" on the page "Shadows" belong to it; without the mod they are grey.
- A torch or lantern in the hand glows, and lights the other hand and what is in it. Until now they stayed dark in a room that the torch lit.
- Stained glass right beside a lamp colours its light by default ("Light through glass").
- Redstone torches give red light, as weak as before, also in the hand.
- LabPBR resource packs: blocks, mobs, armour and items get bumps, metal and polish that mirror the world, and texels that glow, as the resource pack says. Near blocks have real relief: their texels stand out, hide each other and cast small shadows. "Materials of the resource pack" and "Relief" are on the page "Light". Without such a resource pack nothing changes, neither the picture nor the speed.
- Under water it looks like under water: the distance sinks into a pale turquoise, it gets darker and bluer further down, sun shafts sway through the water, and above you there is the sky with its clouds, seen through a surface with ripples that bend and soften it. Swamps are murky green, warm oceans bright. The picture sways a little. "Murky water" and "Swaying under water" on the page "Water" set how much of it there is.
- Grass, flowers, crops, vines and leaves move in the wind, their shadows with them. Gusts run over the meadows the way the clouds go, rain and thunder make them stronger, and under a roof or in a cave everything stands still. "Waving plants" and "Wind" are on the page "Wind and particles", on in all profiles.
- The picture is calmer: days are less bright, lamps no longer turn walls and paths yellow and white, and shade keeps the colours of earth, grass and snow instead of turning turquoise. Nights and caves are about as bright as before.
- The sun no longer stands straight above at noon, so there are shadows all day.
- Corners, gaps and the ground under blocks and mobs get darker, so hills, stairs and chests stand out. The setting is "Ambient occlusion" on the page "Light", on in the profiles High and Ultra.
- Blocks of gold, iron, copper, netherite, diamond, emerald, obsidian, ice, quartz and polished stone shine: they mirror the room and the sky around them, sharp or blurred depending on the block, and the sun glints on them. Copper loses its shine as it weathers. The setting is "Shiny blocks" on the page "Light", on in the profiles High and Ultra.
- The eye gets used to the light: in a dark cave or tunnel the picture slowly brightens, on the way out the sun dazzles for a moment, and a field of snow in the sun keeps its texture. Nights in the open and caves without any light stay dark. The setting is "Eye adaptation" on the page "Camera and image", on in all profiles.
- Trees are no longer almost black: the sun shines into their crowns and through the leaves, and every crown has a bright side and a dark one.
- The light on the land follows the sun: orange with violet shade in the morning and the evening, white at noon, and slopes that face a low sun are warm even in the shade. Snow is no longer yellow at noon. At sunset the light fades out before the moon takes over.
- A sky of its own: it goes smoothly from deep blue to the horizon and turns golden and violet when the sun is low, and distant land melts into it. The sun is round, with a halo, and so is the moon, with its seas and all eight phases.
- Nights are dark blue instead of nearly black. The stars differ in brightness and colour, twinkle and fade near the horizon, and there is a Milky Way.
- Bright places keep their detail: snow in the sun is no longer a plain white patch, and at dawn it shows peach light and violet shade.
- Under the moon the land turns blue and loses some of its colour, the way the eye sees at night. Lamplight stays warm.
- In rain the horizon is as grey as the clouds, no longer lilac.
- The Nether is no longer half black: the air glows in the colour of each biome, with dark shapes in front of it, and lava shows from farther away. Night vision no longer turns it bright pink.
- The End has a sky of its own, deep blue with stars and slow turquoise veils, and its light is blue too. The flashes in its sky light up the land.
- A light mist lies in the valleys and over water at dawn and lifts during the morning. It is the new value "At dawn only" of "Fog", and the default; "Off" brings the clear mornings back.
- Torches, lanterns and lights in hands have a soft halo without the volumetric fog too, on every profile but Low. "Lamp halos" sets how strong it is.
- Bloom is wider and softer. It spreads the light of bright places instead of adding to it, so the picture gets softer but not paler.
- A hill in front of the rising or setting sun is no longer covered in an orange glow. The glow stays where the sun reaches the air.
- Clouds are much bigger: separate heaps with bright tops and dark undersides, clear sky between them, and higher up, so mountains no longer stand in them. They cost a little less than before.
- Clouds no longer stay white in a black sky when you are blinded.
- Every setting explains itself in one or two short sentences, and the expensive ones say so. The two settings of shadow cascades moved to the page "Advanced".
- Faster, with the same picture: water seen from above, water and glass behind a wall, a day without lamps around, the Nether. With shadows turned off the shadow map is no longer drawn, which frees 192 MB of video memory in High and 432 MB in Ultra.
- Shadows of lamps cost about half as much in houses, in Ultra well under half, and the picture stays the same. When you open a door or break a wall the light follows faster.
- Shadows of lamps no longer get two or three times as expensive near a pen of animals, near somebody who walks about with a torch or where blocks change nearby, as on a server with friends. What is behind a wall costs nothing now.
- Shadows of the sun and moon cost about a quarter less, and up to two fifths less while you look around.
- Shadows of the sun and moon glide along with them. Until now they moved one step every other second.
- Lighting the picture costs up to a third less.
- Water costs about a third less, and the sky, sun shafts and halos of lamps about half as much, most of all in houses and in towns.
- Ultra is faster and takes 336 MB less video memory: its shadow map is a little smaller, but no longer spent on land out of sight. The old size is still there as "Resolution" on the page "Shadows".
- The setting "Cloud tiling" is gone: turning it off only made clouds slower. On 5K screens the finest clouds no longer miss a part of the sky.
- No more black dots on water on some graphics cards.
- Mountains no longer turn into ghosts at the end of the render distance: what stands above the horizon stays, and only the land at its foot goes into a haze.
- Maps, signs and enchanted armour behind glass or water are behind it, no longer on top.
- The markings of horses no longer stand out black from the haze.
- Lamps near lakes of lava, so nearly everywhere in the Nether, keep their light and their shadows.
- The waves no longer change all at once at some places in the world and once an hour.
- Bounced light: the light of the sky, the sun, lamps and lava bounces off the blocks around you and takes their colour. A patch of sun or a lantern lights up a room and the shadows in it, a green wall gives a green glow, the shade under autumn trees is warm. What you hold, water, glass and smoke get it too. On in High and Ultra, off in Low and Medium; the switch is on the page "Light".
- Ray traced shadows of the sun and the moon, for graphics cards with hardware ray tracing: sharp at the foot of a wall, soft under a tree. Off by default; the switch is on the page "Shadows".
- Ray traced reflections in water and puddles, for the same graphics cards: what the screen does not show, like the hill beside you or the roof above, appears in the water with its textures and light, and so do mobs, chests and you yourself. They are faster than the reflections "Screen + world". Off by default: the value "Rays" of "Reflections" on the page "Water".
- Volumetric fog: distant mountains keep their colours instead of fading to white, while the mist in the valleys and over water stays as it was.
- Volumetric fog: torches, lanterns and campfires have a visible halo at night, in mist and in caves. "Lamp halos" still sets how strong it is.
- Rain changes the ground: it gets wet and dark, puddles gather in the hollows, reflect the world and show a ring for every drop, and it all dries up slowly afterwards. Under roofs, bridges and trees it stays dry.
- Rain splashes where it lands and drips from the edges of roofs and from leaves, for a while after the rain too. Rain itself has the colour of water instead of deep blue.
- New page "Rain" in the settings: dry, wet or puddles, the size of the puddles, splashes with drips and rings. Low only gets wet ground. In dry weather it costs next to nothing.
- Water no longer shows the glint of the sun while it rains.
- Broken blocks fall apart into real little pieces: they tumble, bounce, sink in water and lie on the ground for a while, with light and shadows like any block. Pieces of glowstone glow.
- Lava and campfires throw glowing sparks that bounce and burn out, and fireworks shine and rain sparks in their colours.
- Smoke of campfires, fire, torches and explosions comes in soft puffs that the sun, the sky and the lamps light. It spreads under ceilings, finds the way out through a hole or a chimney, stops at walls and glass and drifts off in the wind.
- Explosions are a ball of fire that turns into dark smoke and fills the room or the tunnel it happens in.
- All three can be turned off on the settings page "Particles" (Leaves and Embers before). Low keeps the game's own particles. They cost next to nothing while nothing flies.
- Lightning is a thin, jagged channel with branches that comes out of the clouds, flickers once or twice and lights up the land, the rain and the air around it. With the game's "Hide Lightning Flashes" there is only the channel, without flicker and flash. "Forked lightning" on the sky page turns it off.
- Drops of water have the colour of the light around them in any weather, and blue flames no longer turn pale in the rain.
- The torch in your hand keeps shining after a potion of invisibility.
- The cracks of a block you are breaking darken it as they do without shaders. They were plain black.
- Portals glow. A portal to the End and the gateways there are a window onto deep blue space with stars at different depths, and light up the room in blue. A portal to the Nether shines violet, itself and on everything around it, with shadows. Before, both gave the orange light of a torch.
- The faint light in the shadows around soul torches and soul lanterns is blue too, no longer orange.
- Sun, shade and lamps light banners like everything around them, and water, glass and fog in front of a banner cover it.
- Walls in houses with many lamps are no longer grainy, neither while you stand still nor while you walk or look around. The grain came from the shadows of lamps in other rooms.
- In bases with hundreds of lamps their light and shadows no longer come and go when you take a few steps. Only the 255 nearest lamps had shadows, now it is 1023.

## [0.1.0-alpha.1] - unreleased

The first public version, for Minecraft 26.4 and 26.4.1 on the Vulkan renderer.

### For players
- **Amber Hour**, a shader pack that comes with the mod: soft shadows, volumetric clouds that follow the weather, light and shadows from torches, lanterns and lights in hands, water that reflects the world around it, falling leaves, embers, sun shafts and optional volumetric fog. Four quality profiles and settings on pages by subject, in English and Russian.
- Choose a pack, a profile and settings in the game: Video Settings, or Sodium's video settings with Sodium. Many settings change without reloading the pack.
- Works with and without Sodium 0.9.4, with the same picture.
- Without a pack the game looks and runs as it does without the mod. On the OpenGL renderer Lumaris stays off and says so.
- An error in a pack turns the pack off, not the game. The message names the file and the line.
- If the game ends unexpectedly twice in a row with the same pack running, the pack is turned off at the next start.

### For pack authors
- A pack format of its own (`docs/FORMAT.md`), **still a draft**: `format_version` is 0 and can change between versions. Your feedback is welcome before version 1 is fixed.
- A pack is a folder or zip with `pack.json` and shaders in GLSL 460. Images, buffers, uniforms and outputs are declared by name; the order of the passes and the synchronisation between them follow from what they read and write.
- Fullscreen, compute, terrain, entity, hand, translucent, shadow and sky passes, and programs for the game's particles, weather and clouds.
- Cascaded and coloured shadows, history, mip chains, repeated passes, passes that run only when something changed, work sizes and draw counts written by the GPU, geometry made by compute shaders.
- The world as data: a voxel volume around the camera with block colours, light sources and block shapes, rays through it, nearby entities, and a list of what changed.
- Options, profiles, pages, translations and conditions on options, dimensions and GPU features.
- F6 reloads a pack, F7 shows GPU times, F8 shows any image or buffer of the pack.
- Guides: a first pack, a pack that draws the world (the result is in `starter/`), and moving a pack over from OptiFine. The code in them is free to use (CC0).

### Known issues
- Tested on one NVIDIA card (RTX 3060) under Windows. AMD, Intel, Linux and macOS have not been tried yet: reports are welcome.
- Without Sodium, what is behind the camera casts no shadow until you have looked at it once after the pack was loaded or changed.
- Iris and Lumaris cannot be installed together. OptiFine and Iris packs do not work in Lumaris.
