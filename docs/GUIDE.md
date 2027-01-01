# Your first Lumaris pack

In this guide you write a small shader pack from scratch. It is a colour filter: it warms the bright parts of the picture and cools the shadows. A slider fades between the original and the filtered picture, without reloading the pack.

The pack has two passes, which are two steps that run one after the other. The first converts the game's image to linear light. The second changes the colours.

You need Minecraft Java Edition 26.4 or 26.4.1 with Fabric, Fabric API and Lumaris, and Vulkan selected in the video settings. Close the game before you add or remove mods. Lumaris and Iris cannot be installed together.

You can use the code in this guide in your own packs, without credit ([CC0 1.0](https://creativecommons.org/publicdomain/zero/1.0/)).

## 1. Make a folder

Create the folder `shaderpacks/daylight/` in your game directory. The next steps fill it with three files:

```text
shaderpacks/
  daylight/
    pack.json
    shaders/
      decode.frag
      grade.frag
```

Save them as UTF-8 text, and write the names exactly like this. Capital and small letters count.

The folder name `daylight` is the pack's ID, which Lumaris uses in its config. The name that players see comes from `pack.json`.

## 2. Describe the two passes

`pack.json` tells Lumaris what your pack consists of. Save this as **`pack.json`**.

```json
{
  "format_version": 0,
  "name": "Daylight",
  "options": {
    // a slider from 0 to 1; "dynamic" options change the picture while you drag
    "grade_amount": { "name": "Warm highlights", "default": 0.75, "min": 0.0, "max": 1.0, "dynamic": true }
  },
  "resources": {
    "linear_scene": "rgba16f",
    "display": "rgba8"
  },
  "passes": {
    "decode": { "inputs": ["scene_color"], "outputs": ["linear_scene"] },
    "grade": { "inputs": ["linear_scene"], "outputs": ["display"] }
  },
  "final": "display"
}
```

Read it as a chain:

1. The game supplies `scene_color`, its finished image.
2. The pass `decode` reads it and writes `linear_scene`.
3. The pass `grade` reads `linear_scene` and writes `display`.
4. `final` names the image that goes on the screen.

You never say which pass comes first. Lumaris sees that `grade` reads what `decode` writes, and runs `decode` before it.

Each pass runs the fragment shader that has its name: `shaders/decode.frag` and `shaders/grade.frag`. Neither needs a vertex shader, because Lumaris supplies a triangle that covers the whole screen.

`format_version` has to be 0. The pack format is still a draft of version 1, and this guide uses features of that draft.

## 3. Convert the game image

The numbers in the game's image are sRGB-encoded, which means made for a screen. Mixing colours works better with linear numbers, which are proportional to the amount of light. This pass converts one into the other. Save it as **`shaders/decode.frag`**.

```glsl
#version 460

uniform sampler2D scene_color;
in vec2 uv;
out vec4 linear_scene;

void main() {
    vec3 c = texture(scene_color, uv).rgb;
    vec3 linear = mix(c / 12.92, pow((c + 0.055) / 1.055, vec3(2.4)),
                      greaterThan(c, vec3(0.04045)));
    linear_scene = vec4(linear, 1.0);
}
```

- Inputs and outputs have the names from `pack.json`. `scene_color` is the game's image, `linear_scene` is the image this pass writes.
- `uv` is the position on the screen. It comes from the built-in vertex shader.
- `linear_scene` holds floating-point numbers (`rgba16f`), so dark shades stay precise through the conversion. Highlights that the game has already clipped cannot be brought back.

## 4. Grade and encode the result

This pass reads what the first one wrote, tints it and converts it back to sRGB for the screen. Save it as **`shaders/grade.frag`**.

```glsl
#version 460
#include <lumaris.glsl>

uniform sampler2D linear_scene;
in vec2 uv;
out vec4 display;

void main() {
    vec3 c = texture(linear_scene, uv).rgb;
    float light = dot(c, vec3(0.2126, 0.7152, 0.0722));
    vec3 tint = mix(vec3(0.78, 0.93, 1.18), vec3(1.18, 1.02, 0.73),
                    smoothstep(0.04, 0.65, light));
    c = clamp(mix(c, c * tint, frame.options.grade_amount), 0.0, 1.0);
    vec3 srgb = mix(12.92 * c, 1.055 * pow(c, vec3(1.0 / 2.4)) - 0.055,
                    greaterThan(c, vec3(0.0031308)));
    display = vec4(srgb, 1.0);
}
```

`tint` is bluish for dark pixels and yellowish for bright ones. `frame.options.grade_amount` is the value of the slider from `pack.json`, and the built-in header `<lumaris.glsl>` declares it for you.

## 5. Check it in a world

1. Open **Options → Video Settings → Shader Pack**. With Sodium, open **Lumaris → Shader Packs** in the video settings. Search for **Daylight** and select it.
2. Find some sunlit stone next to a shadow. Open **Pack Options**, set **Warm highlights** to 0 and press **Done**. You should see the original colours, apart from rounding. At 1 the sunny side should look warmer and the shadow cooler. The interface keeps its colours.
3. In `grade.frag`, change the second tint to `vec3(0.8, 1.15, 1.0)`. Save the file and press **F6** in the world. The highlights should turn greenish.
4. Press **F7** and find `decode` and `grade` in the list of times. Then press **F8** and look at `linear_scene`. It is darker than the picture, because you see its numbers before they are converted for the screen. Leave the preview in F8 to get back to the result.

## If something goes wrong

| Symptom | What to check |
|---|---|
| The pack is not in the list | Clear the search field. `pack.json` has to be directly in `daylight/` or at the root of `daylight.zip`. One folder in between also works, two do not. Look for a hidden `.txt` at the end of a file name. |
| The pack turns off | Read the first file and line in the chat or in `logs/latest.log`. Fix it, save the file and press F6. JSON needs double quotes, and a comma between entries. |
| The slider does nothing | Close the screen with Done. The name after `frame.options.` has to be the ID of the option in `pack.json`, and the option has to be `dynamic`. |
| The image is too dark | Leave the preview in F8. Check that `final` names `display`. Decode only once and encode only once. |

## What next

- [Draw the world yourself](GUIDE_WORLD.md): blocks, sunlight, shadows and water.
- To share your pack, zip `pack.json` and the `shaders` folder together.
- To add an icon or translate your slider, see [pack layout](FORMAT.md#1-location-and-layout) and [options](FORMAT.md#5-options).
- To move an effect over from an OptiFine pack, follow the [porting guide](PORTING.md).
