#version 460
#include <lumaris.glsl>
// One camera-facing quad per visible ember; embers.comp packed them at the front of `sparks` and wrote how many there are.
struct Spark { vec4 position; vec4 tint; };
buffer sparks { Spark points[]; };
out vec2 disk;
flat out vec4 tint;
void main() {
    const vec2 corners[] = vec2[](vec2(-1, -1), vec2(1, -1), vec2(-1, 1), vec2(-1, 1), vec2(1, -1), vec2(1, 1));
    Spark s = points[gl_InstanceIndex];
    disk = corners[gl_VertexIndex];
    tint = s.tint;
    vec4 view = frame.viewMatrix * vec4(s.position.xyz, 1.0);
    view.xy += disk * s.position.w;
    gl_Position = frame.projectionMatrix * view;
    gl_Position.xy += 2.0 * frame.jitter.xy * frame.screenSize.zw * gl_Position.w;
}
