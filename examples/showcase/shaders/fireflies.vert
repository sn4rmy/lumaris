#version 460
#include <lumaris.glsl>
#include "shaders/sparks.glsl"
// One camera-facing quad per ember or spark, drawn out along its flight; embers.comp and sparks.comp packed them at the front of `sparks`
// and wrote how many there are.
buffer sparks { Spark points[]; };
out vec2 disk;             // in radii, y along the streak
flat out float halfLength; // of the streak without its round ends, in radii
flat out vec4 tint;
flat out float flying;
void main() {
    const vec2 corners[] = vec2[](vec2(-1, -1), vec2(1, -1), vec2(-1, 1), vec2(-1, 1), vec2(1, -1), vec2(1, 1));
    Spark s = points[gl_InstanceIndex];
    vec4 view = frame.viewMatrix * vec4(s.position.xyz, 1.0);
    vec2 along = (mat3(frame.viewMatrix) * s.streak.xyz).xy;
    float streak = length(along);
    along = streak > 1e-5 ? along / streak : vec2(0.0, 1.0);
    halfLength = streak / s.position.w;
    disk = corners[gl_VertexIndex] * vec2(1.0, 1.0 + halfLength);
    tint = s.tint;
    flying = s.streak.w;
    view.xy += (vec2(along.y, -along.x) * disk.x + along * disk.y) * s.position.w;
    gl_Position = frame.projectionMatrix * view;
    gl_Position.xy += 2.0 * frame.jitter.xy * frame.screenSize.zw * gl_Position.w;
}
