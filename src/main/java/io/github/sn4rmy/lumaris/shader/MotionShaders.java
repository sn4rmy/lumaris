package io.github.sn4rmy.lumaris.shader;

import io.github.sn4rmy.lumaris.pack.PackDefinition;

/** Motion is previous UV minus current UV, excluding the sampling jitter of both frames. */
public final class MotionShaders {
	public static final String ENTITY_VERTEX = "<lumaris:motion.vert>";
	public static final String ENTITY_FRAGMENT = "<lumaris:motion.frag>";
	public static final String HAND_VERTEX = "<lumaris:hand_motion.vert>";
	public static final String HAND_FRAGMENT = "<lumaris:hand_motion.frag>";

	private MotionShaders() {
	}

	private static final String FRAGMENT = """
		#version 460
		#include <lumaris.glsl>
		layout(set=1,binding=0) uniform sampler2D sceneZ;
		layout(set=1,binding=1) uniform sampler2D handZ;
		layout(location=0) out vec2 velocity;
		#ifdef LUMARIS_MODEL
		#include <lumaris_entity.glsl>
		layout(location=0) in vec2 texCoord;
		layout(location=1) flat in vec3 delta;
		#else
		layout(location=0) in vec2 uv;
		const vec3 delta = vec3(0);
		#endif
		void main() {
		    ivec2 p = ivec2(gl_FragCoord.xy);
		    float z = texelFetch(sceneZ, p, 0).r;
		#ifdef LUMARIS_MODEL
		    if (abs(z - gl_FragCoord.z) > max(1e-7, z * 1e-5)) discard;
		    if (texture(entityTexture, texCoord).a < entityAlphaCutout) discard;
		#endif
		    velocity = vec2(0);
		    if (frame.historyValid == 0 || texelFetch(handZ, p, 0).r > 0.0) return;
		    vec2 current = (gl_FragCoord.xy - frame.jitter.xy) * frame.screenSize.zw;
		    vec4 ray = frame.viewMatrixInverse * frame.projectionMatrixInverse * vec4(current * 2.0 - 1.0, z, 1.0);
		    if (z == 0.0) ray.w = 0.0;
		    ray.xyz += (frame.cameraMotion.xyz - delta) * ray.w;
		    vec4 old = frame.prevProjectionMatrix * frame.prevViewMatrix * ray;
		    if (old.w > 1e-6) velocity = clamp(old.xy / old.w * 0.5 + 0.5 - current, -2.0, 2.0);
		}
		""";

	static void install(ShaderCompiler compiler) {
		compiler.internal(PackDefinition.MOTION_PASS, FRAGMENT);
		compiler.internal(ENTITY_FRAGMENT, FRAGMENT.replace("#version 460", "#version 460\n#define LUMARIS_MODEL"));
		compiler.internal(ENTITY_VERTEX, """
			#version 460
			#include <lumaris_entity.glsl>
			layout(location=0) out vec2 texCoord;
			layout(location=1) flat out vec3 delta;
			void main() {
			    EntityVertex v = entityVertex();
			    gl_Position = entityClipPosition(v.position);
			    texCoord = v.uv;
			    int tag = (lumaris_UV1.x >> 4) | ((lumaris_UV1.y >> 4) << 11);
			    delta = (tag & 65536) != 0 ? frame.entityMotion[tag & 511].xyz : vec3(0);
			}
			""");
		// the hand has a projection of its own, and its vertices already have the pose of the frame
		compiler.internal(HAND_VERTEX, """
			#version 460
			#include <lumaris.glsl>
			#include <lumaris_entity.glsl>
			layout(location=6) in vec3 lastPosition;
			layout(location=0) out vec2 texCoord;
			layout(location=1) out vec4 now;
			layout(location=2) out vec4 last;
			void main() {
			    EntityVertex v = entityVertex();
			    gl_Position = entityClipPosition(v.position);
			    texCoord = v.uv;
			    now = frame.handProjectionMatrix * frame.viewMatrix * vec4(v.position, 1.0);
			    last = frame.handProjectionMatrix * frame.prevViewMatrix * vec4(lastPosition, 1.0);
			}
			""");
		compiler.internal(HAND_FRAGMENT, """
			#version 460
			#include <lumaris.glsl>
			#include <lumaris_entity.glsl>
			layout(set=1,binding=0) uniform sampler2D sceneZ;
			layout(set=1,binding=1) uniform sampler2D handZ;
			layout(location=0) in vec2 texCoord;
			layout(location=1) in vec4 now;
			layout(location=2) in vec4 last;
			layout(location=0) out vec2 velocity;
			void main() {
			    float z = texelFetch(handZ, ivec2(gl_FragCoord.xy), 0).r;
			    if (abs(z - gl_FragCoord.z) > max(1e-7, z * 1e-5)) discard;
			    if (texture(entityTexture, texCoord).a < entityAlphaCutout) discard;
			    velocity = vec2(0);
			    if (frame.historyValid != 0 && last.w > 1e-6) velocity = clamp((last.xy / last.w - now.xy / now.w) * 0.5, -2.0, 2.0);
			}
			""");
	}
}
