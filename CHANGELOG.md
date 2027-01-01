# Changelog

What is new for players. If you make shader packs, look into [the changes in the pack format](https://github.com/sn4rmy/lumaris/blob/main/docs/FORMAT_CHANGES.md) too.

Versions follow [Semantic Versioning](https://semver.org/). They stay at `0.x` while the pack format can still change.

## [Unreleased]

Nothing yet.

## [0.2.0] - 2027-01-02

### New
- OptiFine and Iris shader packs work. Put them into `shaderpacks` as they are. [This table](https://github.com/sn4rmy/lumaris/blob/main/docs/LEGACY_COMPAT.md) says how each of the 39 tried packs did.
- Distant Horizons 3.5 or newer works. Amber Hour draws the far land too, with the same light, water and fog, and so do OptiFine and Iris packs that support the mod.
- LabPBR resource packs work: bricks stand out, metal shines, and what should glow does. On mobs, armour and items too.
- Upscaling gives you more FPS, with AMD FSR 3.1 or a simple stretch. It runs on any graphics card, in packs that support it, and is off until you turn it on.
- Ray traced shadows and reflections, on graphics cards that can do it and in packs that support it. Off until you turn them on.
- Drop a zip or a folder into the list of packs to install it. New packs in the folder show up by themselves.
- Settings that change nothing at the moment are grey, and the tooltip says what to turn on first.
- Lumaris remembers which profile you chose. If an update changes that profile, you get its new values and keep your own changes.

### Amber Hour
- A new look: calmer colours, much bigger clouds, mist in the valleys at dawn, and dark blue nights with a Milky Way.
- Light bounces off blocks and takes their colour, so a patch of sun or a lantern lights up the whole room. On in High and Ultra.
- Gold, copper, polished stone and other smooth blocks mirror what is around them. On in High and Ultra.
- Rain makes the ground wet, fills puddles and drips from the roofs. Lightning has branches and lights up the land.
- Grass, flowers and leaves move in the wind.
- Under water everything sinks into a murky turquoise, with sun shafts from above.
- Your eyes get used to the dark, and the sun dazzles you for a moment when you leave a cave.
- Broken blocks fall to pieces, lava throws sparks, and smoke finds its way out through the chimney.
- The Nether and the End have a mood of their own, and portals light up what is around them.
- A torch in your hand lights your other hand too, and redstone torches give red light.

### Faster
- Packs load about three times faster. On an RTX 3060 the very first load of Amber Hour takes 2.5 seconds instead of 7.
- The game no longer stops on your first trip to the Nether or at the first rain.
- In Amber Hour, shadows of lamps cost about half as much in houses, shadows of the sun and moon about a quarter less, and water about a third less.

### Fixed
- Without Sodium, what is behind you casts its shadow right away.
- Walls in houses with many lamps are no longer grainy.
- In bases with hundreds of lamps, their light and shadows no longer come and go as you walk.
- Shadows of the sun and moon glide along instead of moving in steps.
- Banners seen from the side are no longer covered in stripes.
- Maps, signs and enchanted armour no longer show on top of the glass or water in front of them.
- Zips with Russian file names open.

### After updating
- Move your packs from `lumarispacks` to `shaderpacks`. The old folder is no longer read.
- Packs made for Lumaris `0.1.0-alpha.1` may need a small edit. [Here is how](https://github.com/sn4rmy/lumaris/blob/main/docs/FORMAT_CHANGES.md).

## [0.1.0-alpha.1] - 2026-12-27

The first public version, for Minecraft 26.4 and 26.4.1 on the Vulkan renderer.

- **Amber Hour**, a shader pack that comes with the mod: soft shadows, clouds that follow the weather, torches and lanterns that cast shadows, water that reflects the world, and four profiles.
- You pick a pack, a profile and settings in the video settings of the game. Many settings change without reloading the pack.
- Works with and without Sodium 0.9.4, and looks the same.
- Until you pick a pack, the game looks and runs like vanilla. On OpenGL Lumaris stays off and tells you so.
- A broken pack does not crash the game. The pack turns off, and the message names the file and the line.
- If the game ends unexpectedly twice in a row with the same pack, that pack is off at the next start.
- Authors get a pack format of its own. It is still a draft, so tell me what is missing.

### Known issues
- Tested on one NVIDIA card (RTX 3060) under Windows. Nobody has tried AMD, Intel, Linux or macOS yet, so reports are welcome.
- Without Sodium, what is behind the camera casts no shadow until you have looked at it once after the pack was loaded or changed.
- Iris and Lumaris cannot be installed together. OptiFine and Iris packs do not work in Lumaris.
