# Refract pack format

**Format version: 0** (experimental; may change in incompatible ways until 1).

A Refract pack is a set of GLSL shaders plus a `pack.json` that describes the textures the pack needs and the passes that run every frame. Packs run on the Vulkan backend only.

## 1. Location and layout

Packs live in `.minecraft/refractpacks/`. A pack is either

- a folder `refractpacks/<id>/` with `pack.json` at its root, or
- a zip `refractpacks/<id>.zip` with `pack.json` at the root of the archive.

`<id>` (the folder or file name without `.zip`) identifies the pack. All paths inside `pack.json` and in `#include` are relative to the pack root, use `/`, and may not leave the pack (`..` is rejected).

The active pack is chosen in `config/refract.json`:

```json
{
  "pack": "basic",
  "options": { "basic": { "bloom_strength": 0.8 } }
}
```

`"pack": null` (or no config file) means no pack: the game renders exactly as vanilla. `options` holds per-pack overrides of option defaults (see §5).

Press **F6** (rebindable, category *Refract*) to reload the config and the active pack from disk.

## 2. `pack.json`

```json
{
  "format_version": 0,
  "name": "Basic",
  "description": "Tonemapping, bloom and vignette.",
  "options": [ ... ],
  "resources": [ ... ],
  "passes": [ ... ],
  "final": "composite"
}
```

| Field | Type | Required | Meaning |
|---|---|---|---|
| `format_version` | int | yes | Must be `0`. |
| `name` | string | yes | Display name. |
| `description` | string | no | Free text. |
| `options` | array | no | User options, §5. |
| `resources` | array | no | Textures owned by the pack, §3. |
| `passes` | array | yes | Passes in execution order, §4. |
| `final` | string | no | A resource whose contents are copied into `scene_color` after all passes. Use it when the last pass cannot write `scene_color` directly (for example because it also reads it). |

Unknown fields are an error, so typos are caught.

## 3. Resources

```json
{ "name": "bloom_0", "format": "rgba16f", "scale": 0.5, "clear": true, "history": false }
```

| Field | Type | Default | Meaning |
|---|---|---|---|
| `name` | string | — | `[a-z][a-z0-9_]*`. Must not clash with built-in names. |
| `format` | string | — | See the table below. |
| `scale` | number | `1.0` | Size relative to the screen, `0 < scale ≤ 4`. Width and height are `max(1, floor(screen * scale))`. Resources are recreated when the window size changes. |
| `clear` | bool | `false` | Clear to zero at the start of every frame. |
| `history` | bool | `false` | Keep a copy of the previous frame's contents, readable as `prev:<name>`. |

Formats:

| `format` | Vulkan format | Fullscreen output | Compute output (storage) | GLSL image qualifier |
|---|---|---|---|---|
| `rgba8` | `R8G8B8A8_UNORM` | yes | yes | `rgba8` |
| `rgba16f` | `R16G16B16A16_SFLOAT` | yes | yes | `rgba16f` |
| `rgba32f` | `R32G32B32A32_SFLOAT` | yes | yes | `rgba32f` |
| `r32f` | `R32_SFLOAT` | yes | yes | `r32f` |
| `rg32f` | `R32G32_SFLOAT` | yes | yes | `rg32f` |
| `r16f` | `R16_SFLOAT` | yes | no | — |
| `rg16f` | `R16G16_SFLOAT` | yes | no | — |
| `r11g11b10f` | `B10G11R11_UFLOAT_PACK32` | yes | no | — |

Compute passes can only write the "storage" formats: the game's Vulkan device does not enable `shaderStorageImageExtendedFormats`.

### Built-in resources

| Name | Contents | Read | Write |
|---|---|---|---|
| `scene_color` | The rendered world, including the hand and vanilla post effects; GUI not yet drawn. `rgba8`, sRGB-encoded values in a UNORM texture (sample → you get the sRGB value; decode yourself). | yes | fullscreen passes only, and only if the pass does not also read it |
| `scene_depth` | Depth of the world and hand, `D32_FLOAT`. **Reverse-Z**: 1.0 at the near plane, 0.0 at the far plane / sky. Always sampled with nearest filtering. | yes | no |

`prev:<name>` reads the previous frame's copy of a resource that has `history: true`. On the first frame (and after a reload or resize) it is zero.

## 4. Passes

A pass reads its `inputs` and writes its `outputs`. In format 0 passes run in the order they are listed.

Common fields:

| Field | Type | Meaning |
|---|---|---|
| `name` | string | Unique, used in error messages. |
| `type` | string | `"fullscreen"` or `"compute"`. |
| `inputs` | array | Resources to sample. Each entry is a name (`"bloom_0"`, `"prev:taa"`, `"scene_depth"`) or an object `{ "resource": "bloom_0", "filter": "nearest" }`. `filter` is `"linear"` (default) or `"nearest"`; addressing is always clamp-to-edge. |
| `outputs` | array of names | Resources written by the pass. At least one. Built-in `scene_depth` and `prev:` names are not allowed. |

A pass may not list the same resource as both input and output.

### `fullscreen`

| Field | Meaning |
|---|---|
| `vertex` | Optional. Vertex shader path. If omitted, a built-in full-screen triangle is used; it writes `layout(location = 0) out vec2 uv` (see §7 for orientation). |
| `fragment` | Fragment shader path. |

All outputs must have the same size. The viewport covers the whole output. `outputs[i]` is the fragment output at `layout(location = i)`. Outputs are loaded (not cleared) before drawing, so the pass overwrites only what it draws; with the built-in vertex shader that is every pixel.

### `compute`

| Field | Meaning |
|---|---|
| `compute` | Compute shader path. |

The shader declares its own `local_size_x/y` (`local_size_z` must be 1). The dispatch covers the size of `outputs[0]`: `ceil(width / local_size_x) × ceil(height / local_size_y) × 1`. Shaders must bounds-check (`imageSize`).

## 5. Options

```json
"options": [
  { "id": "bloom",          "type": "bool",  "default": true },
  { "id": "bloom_strength", "type": "float", "default": 0.6, "min": 0.0, "max": 2.0 },
  { "id": "blur_steps",     "type": "int",   "default": 4,   "min": 1,   "max": 8 },
  { "id": "tonemap",        "type": "enum",  "values": ["aces", "reinhard", "none"], "default": "aces" }
]
```

- `id`: `[a-z][a-z0-9_]*`, unique, not a GLSL keyword.
- `min`/`max` are optional for `int` and `float`; values outside are clamped.
- Values come from `config/refract.json` (`options.<pack id>.<option id>`), falling back to `default`.

Options reach shaders as **specialization constants**. Refract declares them for you right after the `#version` line of every shader:

```glsl
layout(constant_id = 0) const bool  bloom = true;
layout(constant_id = 1) const float bloom_strength = 0.6;
layout(constant_id = 2) const int   blur_steps = 4;
layout(constant_id = 3) const int   tonemap = 0;
const int tonemap_aces = 0;
const int tonemap_reinhard = 1;
const int tonemap_none = 2;
```

`constant_id` is the option's index in the `options` array. An enum is an `int` holding the index of the selected value, plus one `const int <id>_<value>` per value. Do not declare these yourself. Changing an option rebuilds the pipelines (reload).

## 6. Shaders

- GLSL **460**, Vulkan dialect. Every shader starts with `#version 460`.
- Compiled to SPIR-V (Vulkan 1.2) by shaderc when the pack loads. Errors are reported as `file:line: message`.
- `#include "path/to/file.glsl"` is resolved relative to the pack root (quotes or angle brackets).
- `#include <refract.glsl>` is built in and declares the frame uniforms (§7).

### Binding convention

| Set | Binding | Contents | Stages |
|---|---|---|---|
| 0 | 0 | `RefractFrame` uniform block (§7) | all |
| 1 | *i* | `inputs[i]`: `uniform sampler2D` | all |
| 2 | *i* | `outputs[i]`: `uniform writeonly image2D` with a format qualifier (table in §3) | compute only |

Fullscreen outputs are `layout(location = i) out vec4` in the fragment shader.

Example fragment shader:

```glsl
#version 460
#include <refract.glsl>

layout(set = 1, binding = 0) uniform sampler2D sceneColor;   // inputs[0]
layout(location = 0) in vec2 uv;
layout(location = 0) out vec4 outColor;                       // outputs[0]

void main() {
    outColor = texture(sceneColor, uv) * (bloom ? 1.0 : 0.5);
}
```

Example compute shader:

```glsl
#version 460
#include <refract.glsl>

layout(local_size_x = 8, local_size_y = 8) in;
layout(set = 1, binding = 0) uniform sampler2D src;                       // inputs[0]
layout(set = 2, binding = 0, rgba16f) uniform writeonly image2D dst;      // outputs[0]

void main() {
    ivec2 p = ivec2(gl_GlobalInvocationID.xy);
    ivec2 size = imageSize(dst);
    if (p.x >= size.x || p.y >= size.y) return;
    vec2 uv = (vec2(p) + 0.5) / vec2(size);
    imageStore(dst, p, texture(src, uv));
}
```

## 7. Frame uniforms

`#include <refract.glsl>` declares:

```glsl
layout(set = 0, binding = 0, std140) uniform RefractFrame {
    mat4  viewMatrix;              // world-relative-to-camera -> view (rotation only)
    mat4  projectionMatrix;        // view -> clip; reverse-Z, z in [0, 1]
    mat4  viewMatrixInverse;
    mat4  projectionMatrixInverse;
    mat4  prevViewMatrix;          // previous frame
    mat4  prevProjectionMatrix;
    vec4  cameraPosition;          // xyz: camera position in world space (blocks)
    vec4  prevCameraPosition;      // xyz: previous frame
    vec4  sunDirection;            // xyz: unit vector towards the sun, world space
    vec4  moonDirection;           // xyz: unit vector towards the moon, world space
    vec4  screenSize;              // width, height, 1/width, 1/height
    float time;                    // seconds since the pack was loaded
    float deltaTime;               // seconds since the previous frame
    int   frameIndex;              // frames since the pack was loaded, from 0
    float rain;                    // 0 = clear, 1 = full rain
    float dayFactor;               // 1 = day, 0 = night (from sun height), smooth around sunrise/sunset
    float nearPlane;
    float farPlane;
    float _pad0;
} frame;
```

Minecraft renders the world relative to the camera: vertex positions are `world - cameraPosition`, and `viewMatrix` only rotates. To reconstruct a world position from depth:

```glsl
vec4 clip = vec4(uv * 2.0 - 1.0, depth, 1.0);
vec4 view = frame.projectionMatrixInverse * clip;
vec3 relative = (frame.viewMatrixInverse * vec4(view.xyz / view.w, 1.0)).xyz;
vec3 world = relative + frame.cameraPosition.xyz;
```

### Orientation

Minecraft keeps OpenGL conventions on Vulkan: the projection has clip-space y pointing **up**, images are stored **bottom-up** (texel row 0 is the bottom of the screen) and the game flips the image when it presents it. For packs this means:

- `uv = (0, 0)` is the **bottom-left** of the screen, `uv = (1, 1)` the top-right; the built-in vertex shader outputs `uv = clipPosition.xy * 0.5 + 0.5`;
- in compute shaders texel `(0, 0)` is the bottom-left pixel;
- the reconstruction above needs no y flip.

Outside a world (title screen) passes do not run.

## 8. Errors

If anything is wrong — invalid JSON, a missing file, a validation error, a shader compile error, a Vulkan error at load time or while rendering — the pack is disabled, the game keeps running as vanilla, and the error is written to the log and shown in chat (or as a toast outside a world) with the file and line when known. Fix the file and press F6.
