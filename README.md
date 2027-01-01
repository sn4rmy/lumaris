<p align="center">
  <img src="docs/images/logo.png" width="200" alt="Lumaris logo">
</p>

<h1 align="center">Lumaris</h1>

<p align="center">
  <b>A shader mod for Minecraft's new Vulkan renderer.</b><br>
  It comes with its own shader pack, Amber Hour, so there is nothing else to download:<br>
  put the mod in, pick the pack in the video settings and go watch a sunset.
</p>

<p align="center">
  <a href="https://discord.gg/xudBDkeGUP"><img src="https://img.shields.io/badge/Discord-join-5865F2?style=for-the-badge&amp;logo=discord&amp;logoColor=white" alt="Join the Discord server"></a>
</p>

![Sunrise over a misty valley, seen from a cliff with cherry trees](docs/images/sunrise.jpg)

> **This is an alpha.** It works, but I can only test it on one PC (RTX 3060, Windows 11). One player has it running on Linux with a GTX 1650. If you have an AMD or Intel card, or play on Linux, please tell me how it went. A plain "works for me" helps too.
>
> Questions, bugs, or a screenshot to show? Come to [Discord](https://discord.gg/xudBDkeGUP). If you prefer GitHub, [open an issue](https://github.com/sn4rmy/lumaris/issues/new/choose).

## Amber Hour

| | |
|---|---|
| ![A village by a lake on a sunny day, big clouds over the hills](docs/images/village-day.jpg) | ![The same village at dusk, lit by torches and lanterns](docs/images/village.jpg) |
| ![Autumn trees standing in the morning mist](docs/images/autumn.jpg) | ![The sun coming up between two hills behind a misty lake](docs/images/lake.jpg) |
| ![A room with bookshelves and a fireplace, the sun rises behind its window](docs/images/room.jpg) | ![A campfire at night, everyone around it casts a shadow](docs/images/camp.jpg) |
| ![Cherry trees below a snowy peak](docs/images/cherry.jpg) | ![A cabin on a lake at night, its lanterns reflected in the water](docs/images/cabin.jpg) |

- Big volumetric clouds that follow the weather and throw shadows on the ground
- Light that changes with the height of the sun, with soft shadows and sun shafts, and nights that are blue instead of black
- Torches, lanterns, campfires and the light in your hand cast real shadows: fences, mobs, you
- Stained glass around a lamp colours its light
- Light bounces: a patch of sun or a single lantern lights up the whole room, in the colour of its walls
- Gold, copper, ice and polished stone shine and mirror the room around them
- Water that reflects the sky, the shore and even blocks that are off the screen
- Under water the distance sinks into turquoise, sun shafts sway around you, and above you there is the sky behind a rippling surface
- Grass, flowers, crops and leaves move in the wind, more in rain and storms
- Rain leaves wet ground and puddles behind, splashes, and drips from roofs and leaves
- Lightning branches out of the clouds and lights up the land around it for a moment
- Broken blocks fall apart into little pieces, lava and fireworks throw sparks, and smoke finds its way out through the chimney
- The Nether and the End have a mood of their own, and portals light up the room they stand in
- Your eyes get used to the dark: a cave slowly gets brighter, and on the way out the sun dazzles you for a moment
- Mist in the valleys at dawn, leaves falling in the colour of their tree, embers around fires
- Off by default, try them: volumetric fog and, with a graphics card that can do it (GeForce RTX, Radeon RX 6000, Arc or newer), ray traced shadows and reflections

There are four profiles, from Low to Ultra, and nearly everything can be changed in the game. Some effects are only on in the higher profiles. The pictures here were taken in the game on Ultra, with no other setting of the pack changed and a render distance of up to 32 chunks.

### How fast is it?

On an RTX 3060 at 1080p, with Sodium and 12 chunks, looking over open land at noon, rounded:

| Low | Medium | High (default) | Ultra |
|---|---|---|---|
| 500 FPS | 395 FPS | 270 FPS | 220 FPS |

Low sun, water, houses full of lamps and a long render distance cost more. If the game feels slow, go down to Medium first: it is about one and a half times as fast and looks a lot like High.

After that try **Upscaling** on the same screen: the world is drawn smaller than the window and enlarged, by AMD FSR 3.1 or a plain stretch. It works on graphics cards of any brand and helps most on big screens. The same view on High at 2560×1440 goes from 180 FPS to 205 with the mode Quality and to 255 with Performance.

## Installing

You need Minecraft **26.4 or 26.4.1**, [Fabric Loader](https://fabricmc.net/use/installer/) 0.20.1 or newer and Fabric API.

1. Put Lumaris and Fabric API into your `mods` folder.
2. Start the game and open **Options → Video Settings → Shader Pack**. If you use Sodium, it is under **Lumaris → Shader Packs** in the video settings.
3. Pick Amber Hour. Profiles and settings are behind **Pack Options…** on the same screen.

Until you pick a pack, the game looks and runs like vanilla. Other packs go into `.minecraft/shaderpacks/`, as a folder or a zip: packs made for Lumaris, and packs made for OptiFine and Iris.

## Questions

**Can I use my OptiFine or Iris shader packs?**
Yes. Put them into `shaderpacks` as they are, with their own profiles and settings, and pick one from the same list. This is new, so a pack can still look a little different here than in Iris. Which packs were tried and what does not work yet is in [this table](docs/LEGACY_COMPAT.md). If yours breaks, please [open an issue](https://github.com/sn4rmy/lumaris/issues).

**Can I have Iris and Lumaris installed together?**
No, the loader will stop and tell you so.

**Does it work with Sodium?**
Yes, with 0.9.4, and it looks the same with and without it. With another Sodium version, packs that draw the world will not load and will tell you why.

**Does it work with Distant Horizons?**
Yes, with 3.5 or newer. Amber Hour draws its land all the way to the horizon, with its own light, shadows and haze. Packs for OptiFine and Iris draw it too, if they have support for the mod; without that they show the world without that land. It costs the most when you look over the land from high up: there High goes from 365 FPS to 190 on an RTX 3060, and on the ground from about 185 to 155.

**I installed it and nothing happens.**
Pick a pack first (see above). If there is a message that Lumaris is off, the game is running on OpenGL: set **Video Settings → Graphics API** to Vulkan.

**A pack broke. Did I lose my world?**
No. An error turns the pack off, the game keeps going, and the chat shows the file and the line.

**Do I need it on the server?**
No, it is client only.

**Something looks wrong.**
Tell me on [Discord](https://discord.gg/xudBDkeGUP) or [open an issue](https://github.com/sn4rmy/lumaris/issues/new/choose), best with a screenshot and your graphics card. The form on GitHub takes a minute.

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
