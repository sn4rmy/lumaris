// The frame's colour out of its layers, for the pass that comes after them: taa.comp, or upscale_input.frag while upscaling.
uniform sampler2D litColor;
uniform sampler2D translucentLayer;
uniform sampler2D sceneColor;      // the game's overlay
uniform sampler2D halos;           // lamp_halos, half resolution

// The overlay is premultiplied in the sRGB-encoded values the game blends; take it to linear colour, still premultiplied.
vec4 overlayLinear(vec4 o) {
    return o.a > 0.0 ? vec4(srgbToLinear(o.rgb / o.a) * o.a, o.a) : vec4(0.0);
}

// The frame's linear colour at a pixel.
vec3 frameColor(ivec2 p) {
    vec3 color = texelFetch(litColor, p, 0).rgb;
    if (debug_view == debug_view_off) {
        vec4 layer = texelFetch(translucentLayer, p, 0);
        color = color * (1.0 - layer.a) + layer.rgb;
        if (local_light) color += textureLod(halos, (vec2(p) + 0.5) * frame.screenSize.zw, 0.0).rgb;
    }
    vec4 overlay = overlayLinear(texelFetch(sceneColor, p, 0));
    return color * (1.0 - overlay.a) + overlay.rgb;
}
