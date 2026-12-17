# Refract

Native shader pack runtime for Minecraft on the Vulkan backend, with its own pack format.

**Status: experimental.** Post-processing chains with temporal history and a terrain gbuffer for deferred lighting work (format version 0); the format is not stable yet.

Refract is not compatible with OptiFine or Iris shader packs and does not translate legacy OpenGL GLSL.
Packs are written for Refract: GLSL 460 (Vulkan dialect) compiled to SPIR-V, described by a `pack.json`.

## Requirements

- Minecraft Java Edition 26.4
- Fabric Loader 0.20.1+ and Fabric API
- Vulkan renderer (the default in 26.4). On the OpenGL fallback Refract stays inactive.
- Client only

Sodium 0.9.4: supported. Terrain and shadow passes draw from Sodium's chunk meshes; packs look the same with and without it.

Iris: cannot be installed together with Refract; the loader says so at start.

## Using a pack

1. Put the pack folder or zip into `.minecraft/refractpacks/`.
2. Open **Options → Video Settings → Shader Pack** (with Sodium: **Refract → Shader Packs** in Sodium's video settings) and pick it. **Pack Options…** on that screen changes the pack's settings. The choice is saved to `config/refract.json`.
3. Press **F6** in game to reload the pack after editing its files. Errors are shown in chat with file and line; the game keeps running without the pack.

## Building

Requires JDK 25.

```
./gradlew build        # jar in build/libs/
./gradlew runClient    # start a development client
```

## Documentation

- [Pack format](docs/FORMAT.md)
