# Refract

Native shader pack runtime for Minecraft on the Vulkan backend, with its own pack format.

**Status: experimental.** Nothing usable yet; the pack format is not stable.

Refract is not compatible with OptiFine or Iris shader packs and does not translate legacy OpenGL GLSL.
Packs are written for Refract: GLSL 460 (Vulkan dialect) compiled to SPIR-V, described by a `pack.json`.

## Requirements

- Minecraft Java Edition 26.4
- Fabric Loader 0.20.1+ and Fabric API
- Vulkan renderer (the default in 26.4). On the OpenGL fallback Refract stays inactive.
- Client only

## Building

Requires JDK 25.

```
./gradlew build        # jar in build/libs/
./gradlew runClient    # start a development client
```

## Documentation

- [Pack format](docs/FORMAT.md)
