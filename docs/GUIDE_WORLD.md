# A pack that draws the world

In the [first guide](GUIDE.md) your pack changed the finished picture. In this one it draws the world itself: terrain, mobs and the hand, with sunlight, shadows and water.

There are five steps, and the pack runs after each of them. The result is the pack in [`starter/`](../starter), so you can also copy that folder and read along.

Every file below is complete. When a later step changes a file, replace the whole file. Only the last step is different: it is three lines long, and you write them into the `pack.json` you have. After each step, press **F6** in the world.

You can use the code in this guide and in [`starter/`](../starter) in your own packs: copy it, change it and publish it, without credit ([CC0 1.0](https://creativecommons.org/publicdomain/zero/1.0/)).

## How the frame is put together

Once your pack has a pass of type `terrain`, it takes over the solid world. The game still draws what the pack leaves to it, such as particles, text and the glint on enchanted items. You get all of that in one image, `scene_color`. Its alpha says how much of each pixel the game covered.

These are the passes you will write, and what each of them makes:

```text
world   -> albedo, surface_normal, surface_light     what is in each pixel
shadow  -> shadow_depth                              what the sun sees          (step 3)
light   -> lit                                       colour with light on it    (step 2)
water   -> layer, translucent_depth                  water and glass            (step 4)
finish  -> picture                                   everything together
upscale -> screen                                    the picture, as big as the window  (step 5)
```

You do not write this order down. Lumaris works it out from what the passes read and write.

## 1. The world without light

Make a folder `shaderpacks/starter/` with a folder `shaders` in it.

**`pack.json`**

```json
{
	"format_version": 0,
	"name": "Starter",
	"hide": ["entity_shadows"],
	"directional_shade": false,

	"resources": {
		"albedo": "rgba8",
		"surface_normal": "rgba16f",
		"surface_light": "rgba8",
		"picture": "rgba8"
	},

	"passes": {
		"world": {
			"type": "terrain",
			"entities": "shaders/entity.frag",
			"hand": "shaders/entity.frag",
			"outputs": ["albedo", "surface_normal", "surface_light"]
		},
		"finish": {
			"inputs": ["albedo", "sky_color", "scene_color"],
			"outputs": ["picture"]
		}
	},
	"final": "picture"
}
```

- **The fragment shader.** The pass `world` does not say which shader draws the blocks. So Lumaris takes the one that has the name of the pass, `shaders/world.frag`.
- **The vertex shader.** The pass has none, so Lumaris uses its own. That one hands over everything it knows about a vertex, and you take what you need by name.
- **`directional_shade`.** The game darkens some sides of a block by a fixed amount. With `false` that is gone, and `shade` is only the ambient occlusion, the soft darkening in corners.

**`shaders/world.frag`**

```glsl
#version 460
#include <lumaris.glsl>
#include <lumaris_terrain.glsl>

in vec2 uv;
in vec3 tint;     // biome colour of grass, leaves and water
in vec3 normal;
in vec2 light;    // x: from torches and lava, y: from the sky
in float shade;   // ambient occlusion

out vec4 albedo;
out vec4 surface_normal;
out vec4 surface_light;

void main() {
    vec4 color = terrainSampleAtlas(uv);
    if (color.a < terrainAlphaCutout) {
        discard;  // the gaps between leaves
    }
    albedo = vec4(color.rgb * tint, 1.0);  // alpha 1: there is something in this pixel
    surface_normal = vec4(normal, 0.0);
    surface_light = vec4(light, shade, 1.0);
}
```

Mobs, chests, dropped items and your own hand are models. They come with other data than blocks, so they have a shader of their own.

**`shaders/entity.frag`**

```glsl
#version 460
#include <lumaris.glsl>
#include <lumaris_entity.glsl>

in vec2 uv;
in vec4 color;
in vec3 normal;
in vec3 position;
in vec2 light;
flat in ivec2 overlay;  // the red flash of a hurt mob

out vec4 albedo;
out vec4 surface_normal;
out vec4 surface_light;

void main() {
    vec4 c = texture(entityTexture, uv) * color;
    if (c.a < entityAlphaCutout) {
        discard;
    }
    vec4 flash = entityOverlayColor(overlay);
    c.rgb = mix(flash.rgb, c.rgb, flash.a);

    vec3 n = normal;
    if (dot(n, n) == 0.0) {
        // blocks that mobs carry have no normals: take the one of the surface
        n = cross(dFdx(position), dFdy(position));
        n = dot(n, position) > 0.0 ? -n : n;
    } else if (!gl_FrontFacing) {
        n = -n;
    }
    albedo = vec4(c.rgb, 1.0);
    surface_normal = vec4(normalize(n), 0.0);
    surface_light = vec4(light, 1.0, 1.0);
}
```

**`shaders/finish.frag`**

```glsl
#version 460

uniform sampler2D albedo;
uniform sampler2D sky_color;    // the game's sky
uniform sampler2D scene_color;  // what the game drew over our world

out vec4 picture;

void main() {
    ivec2 pixel = ivec2(gl_FragCoord.xy);
    vec4 world = texelFetch(albedo, pixel, 0);
    vec3 color = world.a > 0.0 ? world.rgb : texelFetch(sky_color, pixel, 0).rgb;

    vec4 game = texelFetch(scene_color, pixel, 0);
    picture = vec4(color * (1.0 - game.a) + game.rgb, 1.0);
}
```

Select **Starter** and look around. Every block has the plain colour of its texture, day and night, and caves are as bright as fields. Water looks as usual, because the game draws it.

Press **F8** and look at `surface_normal` and `surface_light`. The next step works with these two images.

## 2. Light

Light only adds up correctly in linear colours, where the numbers are proportional to the amount of light. So the new pass `light` decodes the textures first. Then it lights them and keeps the result in a floating-point image.

`pack.json` gets the pass `light`, the resource `lit` that it writes, and an option for the strength of the sun.

**`pack.json`**

```json
{
	"format_version": 0,
	"name": "Starter",
	"hide": ["entity_shadows"],
	"directional_shade": false,

	"options": {
		// a slider from min to max; dynamic: a change shows at once, the pack does not reload
		"sun_strength": { "default": 2.2, "min": 0.0, "max": 5.0, "dynamic": true }
	},

	"resources": {
		"albedo": "rgba8",
		"surface_normal": "rgba16f",
		"surface_light": "rgba8",
		"lit": "rgba16f",
		"picture": "rgba8"
	},

	"passes": {
		"world": {
			"type": "terrain",
			"entities": "shaders/entity.frag",
			"hand": "shaders/entity.frag",
			"outputs": ["albedo", "surface_normal", "surface_light"]
		},
		"light": {
			"inputs": ["albedo", "surface_normal", "surface_light", "scene_depth", "hand_depth", "sky_color"],
			"outputs": ["lit"]
		},
		"finish": {
			"inputs": ["lit", "scene_color"],
			"outputs": ["picture"]
		}
	},
	"final": "picture"
}
```

Later, two shaders will need the same functions. So these go into files of their own, which a shader can include.

**`shaders/lib.glsl`**

```glsl
// Colours: textures and the screen hold sRGB values, light is computed in linear ones.
vec3 toLinear(vec3 c) {
    return mix(c / 12.92, pow((c + 0.055) / 1.055, vec3(2.4)), greaterThan(c, vec3(0.04045)));
}

vec3 toSrgb(vec3 c) {
    c = clamp(c, 0.0, 1.0);
    return mix(c * 12.92, 1.055 * pow(c, vec3(1.0 / 2.4)) - 0.055, greaterThan(c, vec3(0.0031308)));
}

// Where a pixel is in the world, relative to the camera.
vec3 worldPosition(vec2 screen, float depth) {
    vec4 view = frame.projectionMatrixInverse * vec4(screen * 2.0 - 1.0, depth, 1.0);
    return (frame.viewMatrixInverse * vec4(view.xyz / view.w, 1.0)).xyz;
}

// The hand is drawn with a projection of its own.
vec3 handPosition(vec2 screen, float depth) {
    vec4 view = frame.handProjectionMatrixInverse * vec4(screen * 2.0 - 1.0, depth, 1.0);
    return (frame.viewMatrixInverse * vec4(view.xyz / view.w, 1.0)).xyz;
}

// The game's fog: the edge of the loaded world fades into the sky, and being in water or lava fades everything out.
vec3 applyFog(vec3 color, vec3 position, vec3 sky) {
    float far = max(length(position.xz), abs(position.y));
    color = mix(color, sky, clamp((far - frame.fogRange.x) / max(frame.fogRange.y - frame.fogRange.x, 0.001), 0.0, 1.0));
    float thick = clamp((length(position) - frame.fogRange.z) / max(frame.fogRange.w - frame.fogRange.z, 0.001), 0.0, 1.0);
    return mix(color, toLinear(frame.fogColor.rgb), thick * frame.fogColor.a);
}
```

**`shaders/lighting.glsl`**

```glsl
// How much of the sun reaches a point. No shadows yet: a place that sees the whole sky is in the sun.
float sunlight(vec3 position, vec3 normal, float skyLight) {
    return smoothstep(0.8, 1.0, skyLight);
}

// Light on a surface: sun or moon, sky, and lamps. The last line bends bright values towards 1 instead of cutting them off.
vec3 lightSurface(vec3 base, vec3 position, vec3 normal, vec3 light) {
    vec3 sunColor = mix(vec3(0.05, 0.07, 0.13), vec3(1.0, 0.93, 0.80), frame.dayFactor) * (1.0 - 0.8 * frame.rain);
    vec3 skyColor = mix(vec3(0.02, 0.03, 0.06), vec3(0.38, 0.48, 0.65), frame.dayFactor);
    vec3 lampColor = vec3(1.5, 0.95, 0.5);

    float facing = max(dot(normal, frame.shadowLightDirection.xyz), 0.0);
    vec3 sum = sunColor * frame.options.sun_strength * facing * sunlight(position, normal, light.y);
    sum += (skyColor * light.y * light.y + lampColor * pow(light.x, 3.0) + 0.01) * light.z;
    return 1.0 - exp(-base * sum);
}
```

**`shaders/light.frag`**

```glsl
#version 460
#include <lumaris.glsl>

uniform sampler2D albedo;
uniform sampler2D surface_normal;
uniform sampler2D surface_light;
uniform sampler2D scene_depth;
uniform sampler2D hand_depth;
uniform sampler2D sky_color;

#include "shaders/lib.glsl"
#include "shaders/lighting.glsl"

in vec2 uv;
out vec4 lit;

void main() {
    ivec2 pixel = ivec2(gl_FragCoord.xy);
    vec3 sky = toLinear(texelFetch(sky_color, pixel, 0).rgb);
    vec4 surface = texelFetch(albedo, pixel, 0);
    if (surface.a == 0.0) {
        lit = vec4(sky, 1.0);
        return;
    }
    float hand = texelFetch(hand_depth, pixel, 0).r;
    vec3 position = hand > 0.0 ? handPosition(uv, hand) : worldPosition(uv, texelFetch(scene_depth, pixel, 0).r);
    vec3 normal = normalize(texelFetch(surface_normal, pixel, 0).xyz);
    vec3 light = texelFetch(surface_light, pixel, 0).rgb;

    vec3 color = lightSurface(toLinear(surface.rgb), position, normal, light);
    lit = vec4(applyFog(color, position, sky), 1.0);
}
```

**`shaders/finish.frag`**

```glsl
#version 460
#include <lumaris.glsl>

uniform sampler2D lit;
uniform sampler2D scene_color;  // what the game drew over our world

#include "shaders/lib.glsl"

out vec4 picture;

void main() {
    ivec2 pixel = ivec2(gl_FragCoord.xy);
    vec3 color = toSrgb(texelFetch(lit, pixel, 0).rgb);

    vec4 game = texelFetch(scene_color, pixel, 0);
    picture = vec4(color * (1.0 - game.a) + game.rgb, 1.0);
}
```

Now the sides of hills that face the sun are bright, and the others are blue from the sky. Caves are dark and torches are warm. There are no shadows yet: the ground under a tree is as bright as the field.

**Pack Options** has a slider now, **Sun Strength**. It works without a reload because the option is `dynamic`.

## 3. Shadows

The shadow pass draws the world once more, as the sun sees it. It needs no shader: without one, Lumaris writes the depth and cuts out the gaps between leaves.

**`pack.json`**

```json
{
	"format_version": 0,
	"name": "Starter",
	"hide": ["entity_shadows"],
	"directional_shade": false,

	"options": {
		// [default, smallest, largest]: a slider
		"shadow_resolution": [2048, 512, 8192],
		"shadow_distance": [96.0, 32.0, 256.0],
		"sun_strength": { "default": 2.2, "min": 0.0, "max": 5.0, "dynamic": true }
	},
	"pages": {
		"shadows": "shadow_resolution shadow_distance"
	},

	"resources": {
		"albedo": "rgba8",
		"surface_normal": "rgba16f",
		"surface_light": "rgba8",
		"lit": "rgba16f",
		"picture": "rgba8"
	},

	"passes": {
		"world": {
			"type": "terrain",
			"entities": "shaders/entity.frag",
			"hand": "shaders/entity.frag",
			"outputs": ["albedo", "surface_normal", "surface_light"]
		},
		"shadow": {
			"type": "shadow",
			"entities": true,
			"resolution": "shadow_resolution",
			"distance": "shadow_distance",
			"outputs": ["shadow_depth"]
		},
		"light": {
			"inputs": [
				"albedo", "surface_normal", "surface_light", "scene_depth", "hand_depth", "sky_color",
				{ "resource": "shadow_depth", "compare": true }
			],
			"outputs": ["lit"]
		},
		"finish": {
			"inputs": ["lit", "scene_color"],
			"outputs": ["picture"]
		}
	},
	"final": "picture"
}
```

The pass `light` reads `shadow_depth` with `"compare": true`. This way the shader does not get the depth itself. It asks whether a point is in front of it.

Of the shaders, only `lighting.glsl` changes.

**`shaders/lighting.glsl`**

```glsl
uniform sampler2DShadow shadow_depth;

// How much of the sun reaches a point: 16 lookups next to each other make a soft edge.
float sunlight(vec3 position, vec3 normal, float skyLight) {
    float texel = 2.0 * frame.shadowDistance * frame.shadowMapSize.z;  // blocks
    vec3 p = position + normal * texel * 1.5;  // a little off the surface, or it shades itself in stripes
    vec3 s = (frame.shadowProjectionMatrix * frame.shadowViewMatrix * vec4(p, 1.0)).xyz;
    vec2 at = s.xy * 0.5 + 0.5;
    float sum = 0.0;
    for (int y = 0; y < 4; y++) {
        for (int x = 0; x < 4; x++) {
            sum += texture(shadow_depth, vec3(at + (vec2(x, y) - 1.5) * frame.shadowMapSize.zw, s.z - 0.0005));
        }
    }
    // the map ends at shadow_distance: beyond it, a place that sees the whole sky is in the sun
    float edge = smoothstep(0.85, 0.98, max(abs(s.x), abs(s.y)));
    // just after joining a world the map is still filling: in a cave, without any light of the sky, there is no sun
    return mix(sum / 16.0 * smoothstep(0.0, 0.3, skyLight), smoothstep(0.8, 1.0, skyLight), edge);
}

// Light on a surface: sun or moon, sky, and lamps. The last line bends bright values towards 1 instead of cutting them off.
vec3 lightSurface(vec3 base, vec3 position, vec3 normal, vec3 light) {
    vec3 sunColor = mix(vec3(0.05, 0.07, 0.13), vec3(1.0, 0.93, 0.80), frame.dayFactor) * (1.0 - 0.8 * frame.rain);
    vec3 skyColor = mix(vec3(0.02, 0.03, 0.06), vec3(0.38, 0.48, 0.65), frame.dayFactor);
    vec3 lampColor = vec3(1.5, 0.95, 0.5);

    float facing = max(dot(normal, frame.shadowLightDirection.xyz), 0.0);
    vec3 sum = sunColor * frame.options.sun_strength * facing * sunlight(position, normal, light.y);
    sum += (skyColor * light.y * light.y + lampColor * pow(light.x, 3.0) + 0.01) * light.z;
    return 1.0 - exp(-base * sum);
}
```

Trees, mobs and you cast shadows now. The two new options are on a page of their own, **Shadows**, and **F7** shows what the pass costs.

If you want sharp shadows near the camera and far ones at the same time, read about [cascades](FORMAT.md#cascades).

## 4. Water and glass

A pass of type `translucent` draws what you can see through, sorted and blended. It draws into a layer of its own, and the last pass puts that layer over the lit world.

**`pack.json`**

```json
{
	"format_version": 0,
	"name": "Starter",
	"description": "A small pack to start from: terrain, mobs and the hand with sunlight and shadows, water with reflections.",
	"hide": ["entity_shadows"],
	"directional_shade": false,

	"options": {
		// [default, smallest, largest]: a slider
		"shadow_resolution": [2048, 512, 8192],
		"shadow_distance": [96.0, 32.0, 256.0],
		"sun_strength": { "default": 2.2, "min": 0.0, "max": 5.0, "dynamic": true },
		"water_waves": true
	},
	"pages": {
		"shadows": "shadow_resolution shadow_distance"
	},
	// names for blocks: shaders compare blockId with block_water
	"block_groups": {
		"water": "water"
	},

	"resources": {
		"albedo": "rgba8",
		"surface_normal": "rgba16f",
		"surface_light": "rgba8",
		"lit": "rgba16f",
		"layer": "rgba16f",
		"picture": "rgba8"
	},

	"passes": {
		"world": {
			"type": "terrain",
			"entities": "shaders/entity.frag",
			"hand": "shaders/entity.frag",
			"outputs": ["albedo", "surface_normal", "surface_light"]
		},
		"shadow": {
			"type": "shadow",
			"entities": true,
			"resolution": "shadow_resolution",
			"distance": "shadow_distance",
			"outputs": ["shadow_depth"]
		},
		"light": {
			"inputs": [
				"albedo", "surface_normal", "surface_light", "scene_depth", "hand_depth", "sky_color",
				{ "resource": "shadow_depth", "compare": true }
			],
			"outputs": ["lit"]
		},
		"water": {
			"type": "translucent",
			"inputs": ["lit", "scene_depth", "sky_color", { "resource": "shadow_depth", "compare": true }],
			"outputs": ["layer", "translucent_depth"]
		},
		"finish": {
			"inputs": ["lit", "layer", "scene_color"],
			"outputs": ["picture"]
		}
	},
	"final": "picture"
}
```

**`shaders/water.frag`**

```glsl
#version 460
#include <lumaris.glsl>
#include <lumaris_terrain.glsl>

uniform sampler2D lit;          // the world behind the water
uniform sampler2D scene_depth;
uniform sampler2D sky_color;

#include "shaders/lib.glsl"
#include "shaders/lighting.glsl"

in vec2 uv;
in vec3 tint;
in vec3 normal;
in vec3 position;
in vec2 light;
in float shade;
flat in int blockId;

out vec4 layer;  // colour times alpha, alpha

// Small waves: the slope of a few sines over the world position.
vec3 waves(vec3 n) {
    if (!water_waves || abs(n.y) < 0.9) {
        return n;
    }
    vec2 p = position.xz + frame.cameraPosition.xz;
    vec2 slope = 0.030 * vec2(1.0, 0.3) * cos(dot(p, vec2(1.0, 0.3)) * 1.7 + frame.time * 1.6)
               + 0.020 * vec2(-0.4, 1.0) * cos(dot(p, vec2(-0.4, 1.0)) * 2.3 + frame.time * 2.1)
               + 0.012 * vec2(0.7, -0.8) * cos(dot(p, vec2(0.7, -0.8)) * 4.1 + frame.time * 2.9);
    return normalize(vec3(-slope.x, sign(n.y), -slope.y));
}

void main() {
    vec4 color = terrainSampleAtlas(uv);
    ivec2 pixel = ivec2(gl_FragCoord.xy);
    vec2 screen = gl_FragCoord.xy * frame.screenSize.zw;
    vec3 sky = toLinear(texelFetch(sky_color, pixel, 0).rgb);
    vec3 n = normalize(normal);
    vec3 surface = lightSurface(toLinear(color.rgb * tint), position, n, vec3(light, shade));

    if (blockId != block_water) {  // glass, ice, slime and honey
        layer = vec4(applyFog(surface, position, sky) * color.a, color.a);
        return;
    }

    n = waves(n);
    vec3 view = normalize(position);
    float behind = texelFetch(scene_depth, pixel, 0).r;
    // the more water the light passes, the less of the ground shows; 0 is the sky, so there is nothing behind
    float thickness = behind > 0.0 ? length(worldPosition(screen, behind)) - length(position) : 64.0;
    float clear = exp(-max(thickness, 0.0) * 0.18);

    // water mirrors more at flat angles; under a roof there is no sky to mirror
    float mirror = 0.02 + 0.98 * pow(1.0 - clamp(dot(-view, n), 0.0, 1.0), 5.0);
    vec3 up = reflect(view, n);
    vec3 reflected = mix(toLinear(frame.fogColor.rgb), toLinear(frame.skyColor.rgb), smoothstep(0.0, 0.4, up.y)) * light.y;
    float glint = pow(max(dot(up, frame.shadowLightDirection.xyz), 0.0), 300.0) * sunlight(position, n, light.y);

    float alpha = 1.0 - clear * (1.0 - mirror) * 0.85;
    vec3 water = mix(surface * 0.6, reflected, mirror) + glint * frame.options.sun_strength;
    layer = vec4(applyFog(water, position, sky) * alpha, alpha);
}
```

**`shaders/finish.frag`**

```glsl
#version 460
#include <lumaris.glsl>

uniform sampler2D lit;
uniform sampler2D layer;        // water and glass, colour times alpha
uniform sampler2D scene_color;  // what the game drew over our world

#include "shaders/lib.glsl"

out vec4 picture;

void main() {
    ivec2 pixel = ivec2(gl_FragCoord.xy);
    vec4 over = texelFetch(layer, pixel, 0);
    vec3 color = toSrgb(texelFetch(lit, pixel, 0).rgb * (1.0 - over.a) + over.rgb);

    vec4 game = texelFetch(scene_color, pixel, 0);
    picture = vec4(color * (1.0 - game.a) + game.rgb, 1.0);
}
```

Stand at a shore. Deep water hides the ground, and shallow water shows it. Towards the horizon, the sky appears on the water.

## 5. More frames per second

With one more pass, the player can have the world drawn smaller than the window and then enlarged, either by AMD FSR 3.1 or by a plain stretch.

Add three things to **`pack.json`**: a resource, the pass, and `screen` in place of `picture` as `final`.

```json
"resources": {
	"screen": "rgba8"
},
"passes": {
	"upscale": { "type": "upscale", "inputs": { "color": "picture" }, "outputs": ["screen"] }
},
"final": "screen"
```

The pass has no shader. **Pack Options** has two new buttons: **Upscaling**, which is off until the player turns it on, and next to it **Mode**, which says how much smaller the world is. While upscaling is off, the pass does not run, and `picture` goes to the screen as before. FSR also smooths the edges of blocks.

Do not be surprised if this small pack gets no faster. FSR itself takes about 0.6 ms at 1920×1080 on an RTX 3060, and that is more than there is to save here. It pays off as your pack grows, and on big screens. The plain stretch costs next to nothing.

If you add glow or change colours later, put those passes behind this one. Then they work at the full size of the window. What else a pack can do for FSR, such as keeping rain from leaving trails, is in [§4.18](FORMAT.md#418-upscaling-v1-draft).

## What to try next

| Idea | Where to start |
|---|---|
| Particles, rain and clouds in the light of your pack | `particles`, `weather` and `clouds` of the translucent pass, [§4.9](FORMAT.md#49-the-games-sky-particles-weather-and-clouds) |
| Waving leaves | A `vertex` shader of your own for `world` and `shadow`, [§6.1](FORMAT.md#61-terrain-shaders). With anti-aliasing over time, the leaves need [motion vectors](FORMAT.md#37-motion-vectors-v1-draft) too |
| Lanterns that shine in their own colour | [World voxels](FORMAT.md#35-world-voxels-v1-draft) |
| Shadows from torches and lanterns | [Light sources](FORMAT.md#light-sources), [block shapes](FORMAT.md#block-shapes) and `traceWorldShapes` |
| Exact shadows and reflections on graphics cards that trace rays, with the shadow map for all others | [`world_rays`](FORMAT.md#39-ray-tracing-in-hardware-v1-draft) |
| Anti-aliasing over time | [History](FORMAT.md#31-history), [jitter](FORMAT.md#42-jitter) and [motion vectors](FORMAT.md#37-motion-vectors-v1-draft) |
| Other light in the Nether and the End | [Dimensions](FORMAT.md#411-passes-that-depend-on-options-and-dimensions) |

If a shader does not compile, the message in chat names the file and the line.

If the picture is wrong but there is no message, press **F8** and look at the resources in the order of the diagram at the top. The first one that looks wrong comes from the pass you have to fix.
