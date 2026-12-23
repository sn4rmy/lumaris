#version 460
#include <lumaris.glsl>
#include "shaders/cloud_field.glsl"
in vec2 uv;
out float cloud_shadow;
void main() {
    vec3 light = frame.shadowLightDirection.xyz;
    vec3 ground = cloudCamera() + vec3(uv.x-0.5,0,uv.y-0.5)*1024.0;
    ground.y = 96.0;
    float tau = 0.0;
    for (int i=0;i<9;i++) {
        float height = mix(floorY,ceilingY,(float(i)+0.5)/9.0);
        tau += densityAt(ground+light*((height-96.0)/max(light.y,0.10)),false,0.0);
    }
    cloud_shadow = exp(-1.18*tau);
}
