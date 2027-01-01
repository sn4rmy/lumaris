<p align="center">
  <img src="docs/images/logo.png" width="200" alt="Lumaris logo">
</p>

<h1 align="center">Lumaris</h1>

<p align="center">
  <b>A shader mod for Minecraft's new Vulkan renderer.</b><br>
  It runs the OptiFine and Iris shader packs you already have,<br>
  and brings a pack of its own, so there is nothing else to download.
</p>

<p align="center">
  <a href="https://www.curseforge.com/minecraft/mc-mods/lumaris-shaders"><img src="docs/images/curseforge.svg" height="40" alt="CurseForge Page"></a>
  <a href="https://discord.gg/xudBDkeGUP"><img src="docs/images/discord.svg" height="40" alt="Discord Server"></a>
</p>

![A town on a river at sunrise: a castle with green roofs, cherry trees, lanterns along the quay](docs/images/sunrise.jpg)

> **This is an alpha.** It works, but I can only test it on one PC (RTX 3060, Windows 11). One player has it running on Linux with a GTX 1650. If you have an AMD or Intel card, or play on Linux, please tell me how it went on [Discord](https://discord.gg/xudBDkeGUP) or in [an issue](https://github.com/sn4rmy/lumaris/issues/new/choose). A plain "works for me" helps too.

## What it does

### Runs the packs you already have

Put a shader pack made for OptiFine or Iris into `shaderpacks` as it is and pick it from the list. Its profiles, settings and languages are there too. 39 packs were tried, and [this table](docs/LEGACY_COMPAT.md) says how each of them did.

![The same sunrise in four packs: Photon, Complementary Unbound, BSL and Bliss](docs/images/packs.jpg)

### Draws the land to the horizon

With [Distant Horizons](https://modrinth.com/mod/distanthorizons) the shader pack draws the far land too, with the same light, shadows and haze as the land around you.

![A huge jagged mountain range stands out of a sea of clouds at sunset](docs/images/far.jpg)

### Gives blocks real depth

LabPBR resource packs work: bricks stand out, metal shines, and what should glow does. On mobs, armour and items too.

![The same wall twice, with a LabPBR resource pack: the stones stand out with its material maps on and are flat with them off](docs/images/labpbr.jpg)

### And the rest

- **Everything is in the game.** Packs, profiles and settings are in the video settings. Drop a zip into the window and it is in the list.
- **More frames when you need them.** Upscaling with AMD FSR 3.1, on graphics cards of any brand, in packs that support it.
- **Ray traced shadows and reflections** on graphics cards that can do it, in packs that support it. You turn them on yourself.
- **Works with Sodium**, and looks the same with and without it.
- **A broken pack does not crash the game.** The pack turns off, and the chat names the file and the line.
- **No pack, no change.** Until you pick one, the game looks and runs like vanilla.

## Installing

You need Minecraft **26.4 or 26.4.1**, [Fabric Loader](https://fabricmc.net/use/installer/) 0.20.1 or newer and Fabric API.

1. Put Lumaris and Fabric API into your `mods` folder.
2. Start the game and open **Options → Video Settings → Shader Pack**. With Sodium it is **Lumaris → Shader Packs** in the video settings.
3. Pick Amber Hour, or put your own packs into `.minecraft/shaderpacks/` and pick one of those.

Profiles and settings are behind **Pack Options…** on the same screen.

## Amber Hour, the pack inside

![The town at noon, the left half without shaders, the right half with Amber Hour](docs/images/vanilla.jpg)

| | |
|---|---|
| ![A street in the rain at dusk, lightning strikes behind the castle](docs/images/storm.jpg) | ![A hall with stained glass windows that colour the sunlight on the floor](docs/images/hall.jpg) |
| ![The town at night under a full moon](docs/images/night.jpg) | ![Columns and corals under water, sun shafts come down from the surface](docs/images/reef.jpg) |
| ![A huge portal in the Nether with piglins in front of it](docs/images/nether.jpg) | ![The End portal under a starry sky, an End ship above it](docs/images/end.jpg) |

- **Sky:** big clouds that follow the weather and throw shadows, mist in the valleys at dawn, blue nights, lightning with branches that lights up the land
- **Light:** soft sun shadows and sun shafts. Torches, lanterns and the light in your hand cast shadows too, stained glass colours the light, and a sunny patch on the floor lights up the whole room
- **Water:** reflections, even of blocks off the screen, and a murky turquoise world below the surface
- **Weather:** wet ground, puddles, splashes, and wind that moves grass and leaves
- **Little things:** gold and polished stone mirror the room, smoke leaves through the chimney, broken blocks fall to pieces, your eyes get used to the dark
- **Nether and End:** a mood of their own, and portals that light up what is around them

There are four profiles, from Low to Ultra, and nearly everything can be changed. Some effects are only on in High and Ultra. Volumetric fog and ray tracing are off until you turn them on.

<sub>All pictures are screenshots from the game. Those of Amber Hour are on Ultra with its default settings, the ones of the town and the mountains with Distant Horizons. The town and the other builds were made for them, the mountains come from the world generator [Tectonic](https://modrinth.com/mod/tectonic) with its height turned up.</sub>

### How fast is it?

On an RTX 3060 at 1080p, with Sodium and 12 chunks, looking over open land at noon:

| Low | Medium | High (default) | Ultra |
|---|---|---|---|
| 500 FPS | 395 FPS | 270 FPS | 220 FPS |

Low sun, water, houses full of lamps and a long render distance cost more. If the game feels slow:

1. Go down to **Medium**. It is about one and a half times as fast and looks a lot like High.
2. Turn on **Upscaling** on the same screen. On High at 2560×1440 it goes from 180 FPS to 205 with the mode Quality and to 255 with Performance.

## Questions

**Can I have Iris and Lumaris installed together?**
No, the loader will stop and tell you so. You do not need Iris for its packs.

**My OptiFine or Iris pack looks wrong.**
That part is new, so it can happen. Look into [the table](docs/LEGACY_COMPAT.md) first, and if your pack is not in it or should be fine, please [open an issue](https://github.com/sn4rmy/lumaris/issues/new/choose).

**Which versions of Sodium and Distant Horizons?**
Sodium 0.9.4 and Distant Horizons 3.5 or newer. With another Sodium, packs that draw the world will not load and will tell you why.

**What does Distant Horizons cost?**
On High and an RTX 3060: from about 185 FPS to 155 on the ground, and from 365 to 190 when you look over the land from high up. OptiFine and Iris packs draw the far land if they support the mod.

**I installed it and nothing happens.**
Pick a pack first. If a message says that Lumaris is off, the game is running on OpenGL: set **Video Settings → Graphics API** to Vulkan.

**Do I need it on the server?**
No, it is client only.

**Something looks wrong.**
Tell me on [Discord](https://discord.gg/xudBDkeGUP) or [open an issue](https://github.com/sn4rmy/lumaris/issues/new/choose), best with a screenshot and your graphics card.

## Making your own pack

If you have ever wanted to write a shader pack, this part is for you. A pack is a folder with a `pack.json` and GLSL shaders. You name your images and passes and say what each pass reads and writes, and Lumaris works out the order. You also get the blocks around the camera as voxels, with light sources and block shapes, ready to trace rays through, and hardware ray tracing where the graphics card has it. Upscaling takes three lines.

While you work, **F6** reloads the pack, **F7** shows what every pass costs on the GPU, and **F8** lets you look at any image or buffer.

The format is still a **draft** (`format_version` 0) and can change between versions. That also means it is a good time to tell me what is missing.

To see how Amber Hour does something, look into [`examples/showcase`](examples/showcase). To change it, copy that folder into `.minecraft/shaderpacks/` as `amber-hour`: the game then uses your copy instead of the built-in one, and you can take it apart.

## Building

Requires JDK 25.

```
./gradlew build        # jar in build/libs/, with Amber Hour inside
./gradlew runClient    # start a development client
```

## Documentation

- [Write your first shader pack](docs/GUIDE.md)
- [Draw the world: light, shadows and water](docs/GUIDE_WORLD.md), with the result in [`starter/`](starter)
- [Pack format reference](docs/FORMAT.md)
- [Port an OptiFine shader pack by hand](docs/PORTING.md)
- [Register block and entity materials from another mod](docs/MOD_API.md)

## Licence

Lumaris and Amber Hour are [LGPL-3.0](LICENSE), like Iris: use them, change them, share them, and if you publish a changed version, keep it open too.

The code in [`starter/`](starter) and in the guides (GUIDE, GUIDE_WORLD and PORTING) is [CC0](https://creativecommons.org/publicdomain/zero/1.0/): use it in your own packs however you like, no credit needed.

NOT AN OFFICIAL MINECRAFT PRODUCT. NOT APPROVED BY OR ASSOCIATED WITH MOJANG OR MICROSOFT.
