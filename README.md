<p align="center">
  <img src="docs/images/logo.png" width="200" alt="Lumaris logo">
</p>

<h1 align="center">Lumaris</h1>

<p align="center">
  <b>A shader mod for Minecraft's new Vulkan renderer.</b><br>
  It comes with its own shader pack, Amber Hour, so there is nothing else to download:<br>
  put the mod in, pick the pack in the video settings and go watch a sunset.
</p>

![Sunrise over a valley full of fog, seen from a cliff with cherry trees](docs/images/sunrise.jpg)

> **This is an alpha.** It works, but it has only been tested on one PC so far (RTX 3060, Windows 11). If you have an AMD or Intel card, or play on Linux, please [say how it went](https://github.com/sn4rmy/lumaris/issues/new/choose). A plain "works for me" helps too.

## Amber Hour

| | |
|---|---|
| ![Autumn trees standing in the morning mist](docs/images/autumn.jpg) | ![The sun coming up between two hills behind a foggy lake](docs/images/lake.jpg) |
| ![A village on a cliff in the first light, snowy mountains behind it](docs/images/village.jpg) | ![Cherry trees below a snowy peak](docs/images/cherry.jpg) |
| ![A cabin on a lake at night, its lanterns reflected in the water](docs/images/cabin.jpg) | ![A campfire at night, everyone around it casts a shadow](docs/images/camp.jpg) |

- Volumetric clouds that follow the weather and throw shadows on the ground
- Soft sun and moon shadows, and sun shafts when the light is low
- Torches, lanterns, campfires and the light in your hand cast real shadows: fences, mobs, you
- Water that reflects the sky, the shore and even blocks that are off the screen
- Leaves falling in the colour of their tree, and embers around fires
- Volumetric fog with morning mist in the valleys, and stained glass that tints lamp light. Both are off by default, try them.

There are four profiles, from Low to Ultra, and nearly everything can be changed in the game. Some effects are only on in the higher profiles. The pictures here were taken on Ultra with a render distance of 32 chunks and the volumetric fog turned on, with its sliders moved a little.

### How fast is it?

On an RTX 3060 at 1080p, with Sodium and 12 chunks, looking over open land at noon:

| Low | Medium | High (default) | Ultra |
|---|---|---|---|
| 541 FPS | 438 FPS | 337 FPS | 228 FPS |

Low sun, water and a long render distance cost more. If the game feels slow, go down to Medium first. It looks a lot like High.

## Installing

You need Minecraft **26.4 or 26.4.1**, [Fabric Loader](https://fabricmc.net/use/installer/) 0.20.1 or newer and Fabric API.

1. Put Lumaris and Fabric API into your `mods` folder.
2. Start the game and open **Options → Video Settings → Shader Pack**. If you use Sodium, it is under **Lumaris → Shader Packs** in the video settings.
3. Pick Amber Hour. Profiles and settings are behind **Pack Options…** on the same screen.

Until you pick a pack, the game looks and runs like vanilla. Other packs made for Lumaris go into `.minecraft/lumarispacks/`, as a folder or a zip.

## Questions

**Can I use my OptiFine or Iris shader packs?**
No. Lumaris has a pack format of its own, so a pack has to be made for it. If you want to play with the packs you already have, use [Iris](https://github.com/IrisShaders/Iris), it is great at that.

**Can I have Iris and Lumaris installed together?**
No, the loader will stop and tell you so.

**Does it work with Sodium?**
Yes, with 0.9.4, and it looks the same with and without it. With another Sodium version, packs that draw the world will not load and will tell you why.

**I installed it and nothing happens.**
Pick a pack first (see above). If there is a message that Lumaris is off, the game is running on OpenGL: set **Video Settings → Graphics API** to Vulkan.

**A pack broke. Did I lose my world?**
No. An error turns the pack off, the game keeps going, and the chat shows the file and the line.

**Do I need it on the server?**
No, it is client only.

**Something looks wrong.**
Please [open an issue](https://github.com/sn4rmy/lumaris/issues/new/choose), best with a screenshot and your graphics card. There is a form for it, so it takes a minute.

## Making your own pack

If you have ever wanted to write a shader pack, this part is for you. A pack is a folder with a `pack.json` and GLSL shaders. You name your images and passes and say what each pass reads and writes, and Lumaris works out the order. You also get the blocks around the camera as voxels, with light sources and block shapes, ready to trace rays through.

While you work, **F6** reloads the pack, **F7** shows what every pass costs on the GPU, and **F8** lets you look at any image or buffer.

The format is still a **draft** (`format_version` 0) and can change between versions. That also means it is a good time to tell me what is missing.

To see how Amber Hour does something, look into [`examples/showcase`](examples/showcase). To change it, copy that folder into `.minecraft/lumarispacks/` as `amber-hour`: the game then uses your copy instead of the built-in one, and you can take it apart.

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
