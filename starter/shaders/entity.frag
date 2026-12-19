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
