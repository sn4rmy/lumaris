# Your first Refract pack

Build a two-pass colour filter for Minecraft Java Edition 26.4. One pass converts the game image to linear light. The other warms the highlights and cools the shadows. A slider lets you fade between the original and the graded image without reloading the pack.

Use a client with Fabric, Fabric API and Refract. Select Vulkan in the video settings. Close the game before changing the installed mods. Refract and Iris require separate installations.

## 1. Make a folder

Inside the game directory create `refractpacks/daylight/`. Save the following three files as UTF-8 text. The file names are case sensitive in an archive.

```text
refractpacks/
  daylight/
    pack.json
    shaders/
      decode.frag
      grade.frag
```

The directory name `daylight` is the pack ID used in the configuration. The display name comes from the manifest.

## 2. Describe the two passes

Save as **`pack.json`**.

```json
{
  "format_version": 0,
  "name": "Daylight",
  "options": [
    {
      "id": "grade_amount", "name": "Warm highlights",
      "type": "float", "min": 0.0, "max": 1.0,
      "default": 0.75, "dynamic": true
    }
  ],
  "resources": [
    { "name": "linear_scene", "format": "rgba16f" },
    { "name": "display", "format": "rgba8" }
  ],
  "passes": [
    {
      "name": "decode", "type": "fullscreen",
      "fragment": "shaders/decode.frag",
      "inputs": ["scene_color"], "outputs": ["linear_scene"]
    },
    {
      "name": "grade", "type": "fullscreen",
      "fragment": "shaders/grade.frag",
      "inputs": ["linear_scene"], "outputs": ["display"]
    }
  ],
  "final": "display"
}
```

Read this as a chain. Minecraft supplies `scene_color`. The `decode` pass writes `linear_scene`, which `grade` reads. Refract schedules the writer first and displays the resource named in `final`. Neither pass needs a vertex shader because Refract supplies a fullscreen triangle.

The current experimental loader accepts `format_version: 0`. This guide uses features of the v1 draft.

## 3. Convert the game image

Save as **`shaders/decode.frag`**.

```glsl
#version 460

layout(set = 1, binding = 0) uniform sampler2D sourceImage;
layout(location = 0) in vec2 uv;
layout(location = 0) out vec4 result;

void main() {
    vec3 c = texture(sourceImage, uv).rgb;
    vec3 linear = mix(c / 12.92, pow((c + 0.055) / 1.055, vec3(2.4)),
                      greaterThan(c, vec3(0.04045)));
    result = vec4(linear, 1.0);
}
```

Refract binds sampled inputs to set 1 in array order. Here `binding = 0` means the first input of `decode`, the game's sRGB-encoded image. Fragment output location 0 goes to the first output, `linear_scene`. The floating-point texture keeps dark shades precise through the conversion. It cannot recover highlights already clipped by the game.

## 4. Grade and encode the result

Save as **`shaders/grade.frag`**.

```glsl
#version 460
#include <refract.glsl>

layout(set = 1, binding = 0) uniform sampler2D sourceImage;
layout(location = 0) in vec2 uv;
layout(location = 0) out vec4 result;

void main() {
    vec3 c = texture(sourceImage, uv).rgb;
    float light = dot(c, vec3(0.2126, 0.7152, 0.0722));
    vec3 tint = mix(vec3(0.78, 0.93, 1.18), vec3(1.18, 1.02, 0.73),
                    smoothstep(0.04, 0.65, light));
    c = clamp(mix(c, c * tint, frame.options.grade_amount), 0.0, 1.0);
    vec3 srgb = mix(12.92 * c, 1.055 * pow(c, vec3(1.0 / 2.4)) - 0.055,
                    greaterThan(c, vec3(0.0031308)));
    result = vec4(srgb, 1.0);
}
```

Binding 0 here reads `linear_scene` because this pass has its own input list. The built-in header declares `frame.options.grade_amount` from the manifest. The last conversion returns the colour to sRGB for display.

## 5. Check it in a world

1. Open **Options → Video Settings → Shader Pack**. With Sodium, open **Refract → Shader Packs** in video settings. Search for **Daylight** and select it.
2. Look for sunlit stone next to a shadow. Open **Pack Options**, set **Warm highlights** to zero and press **Done**. You should see the original colours, apart from rounding. At one the light side should look warmer and the shadow cooler. The interface retains its colours.
3. Edit the second tint in `grade.frag` to `vec3(0.8, 1.15, 1.0)`. Save and press **F6** in the world. The highlights should shift towards green.
4. Press **F7** and find `decode` and `grade` in the timing overlay. Press **F8** and preview `linear_scene`. It looks darker because this view shows the values before display encoding. Exit preview in F8 to return to the result.

## If something goes wrong

| Symptom | Check |
|---|---|
| No entry in the list | Clear the search field. Put `pack.json` directly in `daylight/` or at the root of `daylight.zip`. Check for a hidden `.txt` suffix. |
| The pack turns off | Read the first file and line in chat or `logs/latest.log`. Fix it, save the file and press F6. JSON uses double quotes and disallows trailing commas. |
| The slider has no effect | Close the screen with Done. Check that the field after `frame.options.` matches the dynamic option ID. |
| The image is too dark | Exit the resource viewer and check that `final` names `display`. Decode once and encode once. |

To share your own pack, zip the manifest and the `shaders` folder together. For translated sliders and an icon, see [pack layout](FORMAT.md#1-location-and-layout) and [options](FORMAT.md#5-options). To move an existing effect, follow the [manual porting guide](PORTING.md).
