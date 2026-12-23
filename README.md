# Lumaris

A shader mod for Minecraft's Vulkan renderer, with a shader pack of its own, **Amber Hour**, and a pack format made for Vulkan.

**Alpha.** The mod works, but so far it has been tested on one NVIDIA card under Windows. The pack format is a draft (`format_version` 0) and can still change between versions.

OptiFine and Iris shader packs do not work in Lumaris. Packs are written for it: GLSL 460 (Vulkan dialect) and a `pack.json` that describes the frame.

## Requirements

- Minecraft Java Edition 26.4 or 26.4.1: Lumaris hooks parts of the renderer that are not an API, so each game version is checked before it is allowed
- Fabric Loader 0.20.1+ and Fabric API
- Vulkan renderer (the default in 26.4). On the OpenGL fallback Lumaris stays inactive.
- Client only

Sodium 0.9.4: supported. Terrain and shadow passes draw from Sodium's chunk meshes; packs look the same with and without it. With another Sodium version, packs that draw the world do not load and say why; post-processing packs still work.

Iris: cannot be installed together with Lumaris; the loader says so at start.

## Using a pack

1. Put the mod into `mods/`, next to Fabric API. Amber Hour is inside; other packs go into `.minecraft/lumarispacks/` as a folder or zip.
2. Open **Options → Video Settings → Shader Pack** (with Sodium: **Lumaris → Shader Packs** in Sodium's video settings) and pick a pack. Nothing changes in the game until you do.
3. **Pack Options…** on that screen has the pack's quality profiles and settings. If the game runs slowly, try the profile *Low* or *Medium* first. The choice is saved to `config/lumaris.json`.

If a pack has an error, the chat shows the file and line, and the game goes on without the pack.

## Making a pack

- **F6** reloads the pack after you edit its files, **F7** shows GPU times, **F8** shows the images and buffers of a pass.
- Start with the guides below. To look into Amber Hour, open the mod's jar as a zip and copy the folder `lumarispacks/amber-hour` into `.minecraft/lumarispacks/`: your copy is then used instead of the built-in one.

## Building

Requires JDK 25.

```
./gradlew build        # jar in build/libs/
./gradlew runClient    # start a development client
```

## Documentation

- [Write your first shader pack](docs/GUIDE.md)
- [Draw the world: light, shadows and water](docs/GUIDE_WORLD.md), with the result in [`starter/`](starter)
- [Pack format reference](docs/FORMAT.md)
- [Port an OptiFine shader pack by hand](docs/PORTING.md)
- [Register block and entity materials from another mod](docs/MOD_API.md)

The code in [`starter/`](starter) and in the guides (GUIDE, GUIDE_WORLD and PORTING) is free to use in your own packs, without credit: [CC0 1.0](https://creativecommons.org/publicdomain/zero/1.0/). The mod itself and Amber Hour are not covered by it: all rights reserved.

NOT AN OFFICIAL MINECRAFT PRODUCT. NOT APPROVED BY OR ASSOCIATED WITH MOJANG OR MICROSOFT.
