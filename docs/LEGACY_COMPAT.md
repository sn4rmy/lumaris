# Packs made for OptiFine and Iris

Lumaris runs shader packs that were written for OptiFine or Iris. Put the zip or the folder into `.minecraft/shaderpacks/`, open the list of packs and pick it. You do not have to unpack or convert anything.

Lumaris does not change the pack either. It reads it, translates its programs for Vulkan and draws it with the same machinery as its own packs.

What a pack brings along works too: its profiles, its settings with their pages, names and tooltips, its languages, and its folders for the Nether and the End.

- **Your settings** are saved in `config/lumaris.json`, not next to the pack. Lumaris does not read the `.txt` files that OptiFine and Iris keep there.
- **Sodium** may be installed or not, the picture is the same.
- **Upscaling** with FSR is only for packs in Lumaris's own format. Old packs do their own scaling, if they have any.

## Packs that were tried

Each of these packs was loaded with its default settings on an RTX 3060, in a scene with blocks, water, glass, mobs and a hand. Then it was compared with Iris 1.12.5 on Vulkan in the same place. Not every setting of every pack was tried.

| Pack | Version | Remarks |
|---|---|---|
| Arc Shader | newest | does not load in Iris on Vulkan, so there was nothing to compare with |
| AstraLex | newest | fine |
| Aurora's Shaders | newest | fine |
| Bliss | 2.1.2 | fine |
| Bloop Shaders | newest | Iris crashes with it on Vulkan, nothing to compare with |
| Body Camera Shader | newest | does not load in Iris on Vulkan, nothing to compare with |
| BSL Shaders | 10.1.10 | fine |
| BSL Shaders Classic | newest | fine |
| Clarity Shader | newest | fine |
| Complementary Reimagined | 5.10.1 | fine |
| Complementary Unbound | 5.10.1 | fine |
| DrDesten's Shaders | newest | fine |
| FastPBR | newest | fine |
| Hysteria Shaders | newest | fine |
| I Like Vanilla | newest | fine |
| Insanity Shader | newest | the ground is lit; in Iris on Vulkan it is black, because the pack uses a value it never set |
| Kappa Shader | newest | fine |
| Lite Shaders | newest | shaded sides are lit by the sky; in Iris on Vulkan they are black |
| Lux | 1 | fine |
| MakeUp - Ultra Fast | 9.6c | fine |
| Mellow | 3.5.1 | fine |
| Miniature Shader | 2.19 | fine |
| Noble | newest | does not load in Iris on Vulkan, nothing to compare with |
| Nostalgia | 5.1 | fine |
| Pastel Shaders | newest | fine |
| Pegasus | newest | fine |
| Photon | 1.4 | fine |
| Potato Shaders | newest | fine |
| RedHat Shaders | newest | draws its own clouds and says `clouds=false`; Iris does not know that word and adds those of the game |
| RenderPearl | newest | does not load in Iris on Vulkan, nothing to compare with |
| Rethinking Voxels | newest | fine |
| Shrimple | newest | fine |
| Sildur's Vibrant Extreme | 2.03 | fine |
| Solas | 3.10 | fine |
| Spooklementary | newest | fine |
| Super Duper Vanilla | newest | fine |
| Vanilla Plus Shader | newest | fine |
| Vanillaa | newest | fine |
| Visual Vibrance | newest | fine |

"Newest" is what Modrinth had on 30 December 2026.

A pack that is not in the list will most likely run as well. If one does not, or looks wrong, please [open an issue](https://github.com/sn4rmy/lumaris/issues/new/choose) with the name and version of the pack and a picture.

## When a pack does not load

The game goes on without it. The chat and the list of packs say what was wrong, and in which file and line. The rest is in the log.

Many packs have sloppy code, because OpenGL drivers let a lot pass. Lumaris forgives the usual mistakes, but surely not all of them.

## What is still missing

Some things are drawn by the game over the finished picture, not by the pack. They look like in the game without shaders:

- the glint of enchanted things
- name tags and leashes
- the outline of the block you look at, and the cracks in a block you break

Not done yet:

- tessellation shaders, and geometry shaders in fullscreen programs
- an item in the hand of a mob or on its body: a pack gets the number of the item, but not that of the mob at the same time
- `shadowPlayer` in packs that switch the shadows of all other entities off
- `particles.ordering` and `particles.before.deferred`
- `voxelizeLightBlocks`, `beacon.beam.depth`, `rain.depth`, `frustum.culling`, `occlusion.culling`, `oldHandLight` and `separateEntityDraws` in `shaders.properties`
- `previousEndFlashIntensity`
- the programs for Voxy (`voxy_*`)

### Distant Horizons

You need version 3.5 or newer. The far land goes through `dh_terrain` and `dh_water` of the pack, with the uniforms, macros and depth textures that Iris has for it. A pack without `dh_terrain` shows the world without that land.

- `dh_generic` is not used. Neither is `dh_shadow`, which packs have off by default.
- The clouds and beacons that Distant Horizons draws itself are not shown.
- Distant Horizons switches the clouds of the game off when it starts. If your pack uses them, switch them on again in the video settings.

## For pack authors

To find out whether your pack runs on Lumaris, use `#ifdef LUMARIS`.

`IS_IRIS` is defined too. Packs ask for it before they use compute shaders, images or storage buffers, and Lumaris has all of them. `MC_VERSION`, the `MC_GL_*` family and the macros for card and system are there as well.

If you are starting something new, have a look at the [format of Lumaris itself](FORMAT.md). There is a [guide](GUIDE.md) for the first pack and [a page](PORTING.md) for people who know the old format.
