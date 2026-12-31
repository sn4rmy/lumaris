// The frame's colour out of its layers, for the pass that comes after them: taa.comp, or upscale_input.frag while upscaling.
uniform sampler2D litColor;
uniform sampler2D translucentLayer;
uniform sampler2D sceneColor;      // the game's overlay
uniform sampler2D halos;           // lamp_halos, half resolution

// The overlay is premultiplied in the sRGB-encoded values the game blends; take it to linear colour, still premultiplied.
vec4 overlayLinear(vec4 o) {
    return o.a > 0.0 ? vec4(srgbToLinear(o.rgb / o.a) * o.a, o.a) : vec4(0.0);
}

// The frame's linear colour at a pixel. opaque, nearest: scene_depth, which has the overlay in it, and translucent_depth.
vec3 frameColor(ivec2 p, sampler2D opaque, sampler2D nearest) {
    vec3 color = texelFetch(litColor, p, 0).rgb;
    vec4 overlay = overlayLinear(texelFetch(sceneColor, p, 0));
    if (debug_view == debug_view_off) {
        vec4 layer = texelFetch(translucentLayer, p, 0);
        // Maps, text and enchanted armour behind glass or water belong under it. What the game draws half transparent (the outline of a block,
        // the world border) may have left no depth to tell by, and stays on top.
        if (overlay.a > 0.95 && layer.a > 0.0 && texelFetch(nearest, p, 0).r > texelFetch(opaque, p, 0).r) {
            color = color * (1.0 - overlay.a) + overlay.rgb;
            overlay = vec4(0.0);
        }
        color = max(color * (1.0 - layer.a) + layer.rgb, vec3(0.0));
        if (local_light) color += textureLod(halos, (vec2(p) + 0.5) * frame.screenSize.zw, 0.0).rgb;
    }
    return color * (1.0 - overlay.a) + overlay.rgb;
}
