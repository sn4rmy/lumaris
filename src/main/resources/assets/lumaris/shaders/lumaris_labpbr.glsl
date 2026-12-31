#ifndef LUMARIS_LABPBR_GLSL
#define LUMARIS_LABPBR_GLSL
// What the normal and specular maps of resource packs say, by LabPBR 1.3 (https://shaderlabs.org/wiki/LabPBR_Material_Standard).
// Read them texel by texel ("filter": "nearest"): green and blue of the specular map are numbers, a mix of two of them is something else.

struct LabMaterial {
    vec3  f0;          // how much it mirrors of what is straight in front of it; of a metal in the metal's colour
    float roughness;   // of the surface: 0 a mirror, 1 dull (the square of what artists call roughness, the "alpha" of GGX)
    bool  metal;       // no light of its own colour, only what it mirrors
    float porosity;    // how much water it soaks up, 0..1
    float scattering;  // how much light goes through and around in it, 0..1
    float emission;    // how much it glows, 0..1
};

// A texel of zeros: the resource pack has no specular map here, or says nothing.
bool labKnown(vec4 specular) {
    return dot(specular, vec4(1.0)) > 0.0;
}

// albedo: the colour of the texture, linear.
LabMaterial labMaterial(vec4 specular, vec3 albedo) {
    const vec3 N[8] = vec3[](vec3(2.9114, 2.9497, 2.5845), vec3(0.18299, 0.42108, 1.3734), vec3(1.3456, 0.96521, 0.61722), vec3(3.1071, 3.1812, 2.3230),
        vec3(0.27105, 0.67693, 1.3164), vec3(1.9100, 1.8300, 1.4400), vec3(2.3757, 2.0847, 1.8453), vec3(0.15943, 0.14512, 0.13547));
    const vec3 K[8] = vec3[](vec3(3.0893, 2.9318, 2.7670), vec3(3.4242, 2.3459, 1.7704), vec3(7.4746, 6.3995, 5.3031), vec3(3.3314, 3.3291, 3.1350),
        vec3(3.6092, 2.6248, 2.2921), vec3(3.5100, 3.4000, 3.1800), vec3(4.2655, 3.7153, 3.1365), vec3(3.9291, 3.1900, 2.3808));
    ivec3 value = ivec3(specular.gba * 255.0 + 0.5);
    LabMaterial m;
    m.metal = value.x >= 230;
    m.f0 = vec3(specular.g);
    if (m.metal) {
        // iron, gold, aluminium, chrome, copper, lead, platinum, silver; above them a metal in the colour of the texture
        m.f0 = albedo;
        if (value.x < 238) {
            vec3 n = N[value.x - 230], k = K[value.x - 230];
            m.f0 = ((n - 1.0) * (n - 1.0) + k * k) / ((n + 1.0) * (n + 1.0) + k * k);
        }
    }
    m.roughness = (1.0 - specular.r) * (1.0 - specular.r);
    m.porosity = value.y < 65 ? float(value.y) / 64.0 : 0.0;
    m.scattering = value.y < 65 ? 0.0 : float(value.y - 65) / 190.0;
    m.emission = value.z == 255 ? 0.0 : float(value.z) / 254.0;
    return m;
}

// The normal in the space of the texture: x along u, y along v (down the texture), z out of the surface. Into the world with
// mat3(t.xyz, cross(t.xyz, n) * t.w, n), t from terrainTangent() or entityTangent(), n the normal of the face.
vec3 labNormal(vec4 normal) {
    vec2 xy = (normal.xy * 255.0 - 128.0) / 127.0;
    float up = 1.0 - dot(xy, xy);
    // steeper than a wall: lies flat along it
    return up > 0.0 ? vec3(xy, sqrt(up)) : vec3(normalize(xy), 0.0);
}

// How open the texel is to light from all sides, 0..1.
float labOcclusion(vec4 normal) {
    return normal.b;
}

// How deep the texel lies below the surface, in widths of the texture (of a block, mostly): 0 to 0.25.
float labDepth(vec4 normal) {
    return 0.25 - 0.25 * normal.a;
}
#endif
