# Lumaris

Native shader pack runtime for Minecraft on the Vulkan backend, with its own pack format.

**Experimental.** Lumaris supports world rendering, compute and post-processing with temporal history. The current loader uses format version 0 while the v1 draft evolves.

Lumaris is not compatible with OptiFine or Iris shader packs and does not translate legacy OpenGL GLSL.
Packs are written for Lumaris: GLSL 460 (Vulkan dialect) compiled to SPIR-V, described by a `pack.json`.

## Requirements

- Minecraft Java Edition 26.4 or 26.4.1: Lumaris hooks parts of the renderer that are not an API, so each game version is checked before it is allowed
- Fabric Loader 0.20.1+ and Fabric API
- Vulkan renderer (the default in 26.4). On the OpenGL fallback Lumaris stays inactive.
- Client only

Sodium 0.9.4: supported. Terrain and shadow passes draw from Sodium's chunk meshes; packs look the same with and without it. With another Sodium version, packs that draw the world do not load and say why; post-processing packs still work.

Iris: cannot be installed together with Lumaris; the loader says so at start.

## Using a pack

1. Put the pack folder or zip into `.minecraft/lumarispacks/`.
2. Open **Options → Video Settings → Shader Pack** (with Sodium: **Lumaris → Shader Packs** in Sodium's video settings) and pick it. **Pack Options…** on that screen changes the pack's settings. The choice is saved to `config/lumaris.json`.
3. Press **F6** in game to reload the pack after editing its files. Errors are shown in chat with file and line; the game keeps running without the pack.
4. Use **F7** to check GPU timings and **F8** to inspect the images and buffers used by a pass.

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

The code in [`starter/`](starter) and in the guides (GUIDE, GUIDE_WORLD and PORTING) is free to use in your own packs, without credit: [CC0 1.0](https://creativecommons.org/publicdomain/zero/1.0/). This does not cover the mod itself.
