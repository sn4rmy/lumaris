#version 460
#include <lumaris.glsl>
#include "shaders/smoke.glsl"
// One quad per puff, facing the camera, from back to front.
layout(std430) readonly buffer puff_order { uint puffKeys[]; };
layout(std430) readonly buffer puff_look { PuffLook looks[]; };
out vec2 disk;
flat out PuffLook puff;
void main() {
    const vec2 corners[] = vec2[](vec2(-1, -1), vec2(1, -1), vec2(-1, 1), vec2(-1, 1), vec2(1, -1), vec2(1, 1));
    uint slot = puffKeys[gl_InstanceIndex] & uint(PUFF_SLOTS - 1);
    puff = looks[slot];
    disk = corners[gl_VertexIndex];
    vec4 view = frame.viewMatrix * vec4(puff.at.xyz, 1.0);
    puff.sunSides.w = -view.z;
    puff.air.a = float(slot) + 0.999 * puff.air.a;
    view.xy += disk * puff.at.w;
    gl_Position = frame.projectionMatrix * view;
    gl_Position.xy += 2.0 * frame.jitter.xy * frame.screenSize.zw * gl_Position.w;
}
