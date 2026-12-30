package io.github.sn4rmy.lumaris.shader;

import io.github.sn4rmy.lumaris.pack.PackDefinition.RayVolume;
import java.util.List;
import java.util.Set;

/** GLSL for hardware ray tracing: the extensions packs trace with and the shaders that turn meshes into the scene's geometry. */
public final class RayShaders {
	/** What stays of each quad: the uv of its corners, shade of its corners, block and normal, tint and light. */
	public static final int QUAD_BYTES = 32;
	/** Two triangles of three positions: corners 0, 1, 2 and 2, 3, 0. Only needed while the geometry is built. */
	public static final int POSITION_BYTES = 6 * 12;
	/** Quads one workgroup of {@link #convert} takes. */
	public static final int GROUP = 64;
	/**
	 * Addresses of what is read and of the two outputs, words to the baked quads, how many quads, atlas size. For {@link #split} and
	 * {@link #count} then how many of the quads move, and the addresses of their positions, their quads, their {@link #REST_BYTES} and two counters.
	 */
	public static final int PUSH_BYTES = 80;
	/** What stays of a quad that moves, besides {@link #QUAD_BYTES}: its corners at rest and the light the block gives off. */
	public static final int REST_BYTES = 32;
	/** Of the vertex shader that moves blocks, see lumaris_terrain.glsl. */
	public static final int MOVING_PUSH_BYTES = 48;
	/** For {@link #models}: the same addresses, how many quads, vertex layout, what every quad of the draw has. */
	public static final int MODEL_PUSH_BYTES = 36;

	private RayShaders() {
	}

	/** Before anything else in a shader of a pack with rays: extensions cannot be turned on after a declaration. */
	static String preamble(RayVolume rays) {
		return """
			#extension GL_EXT_ray_query : require
			#extension GL_EXT_buffer_reference : require
			#extension GL_EXT_buffer_reference_uvec2 : require
			#define LUMARIS_RAYS %d
			""".formatted(rays.distance()) + (rays.moving() == null ? "" : "#define LUMARIS_RAY_MOVING %d\n".formatted(rays.moving().distance())) + (rays.entities() == 0 ? "" : """
			#extension GL_EXT_nonuniform_qualifier : require
			#define LUMARIS_RAY_ENTITIES %d
			#define LUMARIS_RAY_TEXTURES %d
			""".formatted(rays.entities(), RayVolume.TEXTURES));
	}

	/** Whether a shader with these words in it needs the extensions of {@link #preamble}. */
	static boolean usedBy(Set<String> words) {
		return words.stream().anyMatch(word -> word.startsWith("rayQuery") || word.startsWith("gl_Ray") || word.startsWith("buffer_reference")
			|| word.equals("accelerationStructureEXT") || word.equals("nonuniformEXT"));
	}

	/** {@code reader}: {@code SectionMeshes.reader()}. */
	public static String convert(String reader) {
		return convert(reader, "", "");
	}

	/** {@link #convert} for a layer in which something moves: the quads of {@code blocks} (ids) go to places of their own. */
	public static String split(String reader, List<Integer> blocks) {
		return convert(reader, "#define SPLIT\n", moves(blocks));
	}

	/** Counts the quads of {@code blocks}: before geometry is built, the CPU has to know how much. */
	public static String count(String reader, List<Integer> blocks) {
		return convert(reader, "#define COUNT\n", moves(blocks));
	}

	private static String moves(List<Integer> blocks) {
		return "bool moves(uint id) { return " + String.join(" || ", blocks.stream().map(id -> "id == " + id + "u").toList()) + "; }\n";
	}

	private static String convert(String reader, String define, String functions) {
		return "#version 460\n" + define + """
			#extension GL_EXT_buffer_reference : require
			#extension GL_EXT_buffer_reference_uvec2 : require
			layout(local_size_x = 64) in;
			layout(buffer_reference, std430, buffer_reference_align = 4) readonly buffer Source { uint words[]; };
			layout(buffer_reference, std430, buffer_reference_align = 4) writeonly buffer Positions { float at[]; };
			layout(buffer_reference, std430, buffer_reference_align = 16) writeonly buffer Quads { uvec4 data[]; };
			layout(buffer_reference, std430, buffer_reference_align = 4) buffer Counters { uint next[]; };
			layout(push_constant) uniform Args {
			    uvec2 sourceAddress;
			    uvec2 positions;
			    uvec2 quads;
			    uint  baked;
			    uint  count;
			    ivec2 atlas;
			    uint  moving;
			    uint  unused;
			    uvec2 movingPositions;
			    uvec2 movingQuads;
			    uvec2 rest;
			    uvec2 counters;
			} args;
			#define source Source(args.sourceAddress)
			struct MeshQuad {
			    vec3 position[4];
			    vec2 uv[4];
			    float shade[4];
			    vec2 light[4];
			    vec3 tint;
			    uint blockId;
			    uint glow;  // light the block gives off, 0 to 15
			};
			""" + reader + functions + """
			void main() {
			    uint i = gl_GlobalInvocationID.x;
			    if (i >= args.count) return;
			    MeshQuad q = readQuad(i);
			#ifdef COUNT
			    if (moves(q.blockId & 0xFFFFu)) atomicAdd(Counters(args.counters).next[0], 1u);
			#else
			    uvec2 positionsAt = args.positions, quadsAt = args.quads;
			#ifdef SPLIT
			    bool split = moves(q.blockId & 0xFFFFu);
			    i = atomicAdd(Counters(args.counters).next[split ? 1 : 0], 1u);
			    // the mesh is the one that was counted, but nothing may ever be written past the end
			    if (i >= (split ? args.moving : args.count - args.moving)) return;
			    if (split) {
			        positionsAt = args.movingPositions;
			        quadsAt = args.movingQuads;
			        uvec4 rest[2] = uvec4[2](uvec4(0u), uvec4(0u, 0u, q.glow, 0u));
			        for (uint k = 0u; k < 12u; k++) {
			            uint value = uint(clamp(round((q.position[k / 3u][k % 3u] + 8.0) * 2048.0), 0.0, 65535.0));
			            rest[k >> 3u][k >> 1u & 3u] |= value << 16u * (k & 1u);
			        }
			        Quads(args.rest).data[i * 2u] = rest[0];
			        Quads(args.rest).data[i * 2u + 1u] = rest[1];
			    }
			#endif
			    const uint order[6] = uint[6](0u, 1u, 2u, 2u, 3u, 0u);
			    Positions positions = Positions(positionsAt);
			    for (uint v = 0u; v < 6u; v++) {
			        vec3 p = q.position[order[v]];
			        uint at = (i * 6u + v) * 3u;
			        positions.at[at] = p.x;
			        positions.at[at + 1u] = p.y;
			        positions.at[at + 2u] = p.z;
			    }
			    vec3 n = cross(q.position[2] - q.position[0], q.position[3] - q.position[1]);
			    n = dot(n, n) > 0.0 ? normalize(n) : vec3(0.0, 1.0, 0.0);
			    n /= abs(n.x) + abs(n.y) + abs(n.z);
			    float fold = max(-n.z, 0.0);
			    vec2 octahedral = n.xy + vec2(n.x < 0.0 ? -fold : fold, n.y < 0.0 ? -fold : fold);
			    uint low = 0u, high = 0u;
			    for (uint k = 0u; k < 8u; k++) {
			        uint value = uint(round(q.light[k >> 1u][k & 1u] * 30.0));
			        uint bit = k * 5u;
			        if (bit < 32u) low |= value << bit;
			        if (bit > 27u) high |= bit < 32u ? value >> (32u - bit) : value << (bit - 32u);
			    }
			    Quads quads = Quads(quadsAt);
			    quads.data[i * 2u] = uvec4(packUnorm2x16(q.uv[0]), packUnorm2x16(q.uv[1]), packUnorm2x16(q.uv[2]), packUnorm2x16(q.uv[3]));
			    quads.data[i * 2u + 1u] = uvec4(packUnorm4x8(vec4(q.shade[0], q.shade[1], q.shade[2], q.shade[3])),
			        (q.blockId & 0xFFFFu) | packSnorm4x8(vec4(0.0, 0.0, octahedral)) & 0xFFFF0000u,
			        packUnorm4x8(vec4(q.tint, 0.0)) & 0xFFFFFFu | low << 24u, low >> 8u | high << 24u);
			#endif
			}
			""";
	}

	/**
	 * Turns the game's vertices of models, four for each quad, into positions and 32 bytes per quad: the uv of the corners, then texture, overlay
	 * and the alpha that counts, group and normal, colour, light. Unlike blocks a model has one light and one colour per quad, the colour being
	 * the average of its corners. Where a texture repeats, the uv are half floats instead of 16 bits of 0..1, which are finer.
	 */
	public static String models() {
		return """
			#version 460
			#extension GL_EXT_buffer_reference : require
			#extension GL_EXT_buffer_reference_uvec2 : require
			layout(local_size_x = 64) in;
			layout(buffer_reference, std430, buffer_reference_align = 4) readonly buffer Source { uint words[]; };
			layout(buffer_reference, std430, buffer_reference_align = 4) writeonly buffer Positions { float at[]; };
			layout(buffer_reference, std430, buffer_reference_align = 16) writeonly buffer Quads { uvec4 data[]; };
			layout(push_constant) uniform Args {
			    uvec2 source;
			    uvec2 positions;
			    uvec2 quads;
			    uint  count;
			    uint  layout_;  // words of a vertex, then where colour, uv, overlay (0: none) and light are, four bits each
			    uint  look;     // texture, and from bit 16 the alpha from which a texel counts
			} args;

			uint part(uint i) { return args.layout_ >> (4u * i) & 15u; }

			void main() {
			    uint i = gl_GlobalInvocationID.x;
			    if (i >= args.count) return;
			    Source source = Source(args.source);
			    vec3 corner[4];
			    vec2 uv[4];
			    vec4 color = vec4(0.0);
			    for (uint k = 0u; k < 4u; k++) {
			        uint at = (i * 4u + k) * part(0u);
			        corner[k] = uintBitsToFloat(uvec3(source.words[at], source.words[at + 1u], source.words[at + 2u]));
			        uv[k] = uintBitsToFloat(uvec2(source.words[at + part(2u)], source.words[at + part(2u) + 1u]));
			        color += unpackUnorm4x8(source.words[at + part(1u)]) * 0.25;
			    }
			    vec2 least = min(min(uv[0], uv[1]), min(uv[2], uv[3])), most = max(max(uv[0], uv[1]), max(uv[2], uv[3]));
			    bool repeats = any(lessThan(least, vec2(0.0))) || any(greaterThan(most, vec2(1.0)));
			    uvec4 corners;
			    for (uint k = 0u; k < 4u; k++) {
			        // whole repeats do not matter, and near zero half floats are finer
			        corners[k] = repeats ? packHalf2x16(uv[k] - floor(least)) : packUnorm2x16(uv[k]);
			    }
			    const uint order[6] = uint[6](0u, 1u, 2u, 2u, 3u, 0u);
			    Positions positions = Positions(args.positions);
			    for (uint v = 0u; v < 6u; v++) {
			        uint at = (i * 6u + v) * 3u;
			        positions.at[at] = corner[order[v]].x;
			        positions.at[at + 1u] = corner[order[v]].y;
			        positions.at[at + 2u] = corner[order[v]].z;
			    }
			    vec3 n = cross(corner[1] - corner[0], corner[2] - corner[0]);
			    if (dot(n, n) < 1e-14) n = cross(corner[2] - corner[0], corner[3] - corner[0]);
			    n = dot(n, n) > 0.0 ? normalize(n) : vec3(0.0, 1.0, 0.0);
			    n /= abs(n.x) + abs(n.y) + abs(n.z);
			    float fold = max(-n.z, 0.0);
			    vec2 octahedral = n.xy + vec2(n.x < 0.0 ? -fold : fold, n.y < 0.0 ? -fold : fold);

			    uint first = i * 4u * part(0u);
			    uint overlay = part(3u) != 0u ? source.words[first + part(3u)] : 10u << 16;
			    // the bits above the overlay hold the entity's group, or with bit 16 where it is among the moving ones (EntityTags)
			    uint group = (overlay >> 4 & 0x7FFu) | (overlay >> 20 & 0x7FFu) << 11;
			    uint light = source.words[first + part(4u)];
			    vec2 lit = clamp(vec2(light & 0xFFFFu, light >> 16) / 240.0, 0.0, 1.0);
			    Quads quads = Quads(args.quads);
			    quads.data[i * 2u] = corners;
			    quads.data[i * 2u + 1u] = uvec4(args.look | (repeats ? 128u : 0u) | (overlay & 15u) << 8 | (overlay >> 16 & 15u) << 12 | (group >> 16 & 1u) << 24,
			        (group & 0xFFFFu) | packSnorm4x8(vec4(0.0, 0.0, octahedral)) & 0xFFFF0000u,
			        packUnorm4x8(color), packUnorm4x8(vec4(lit, 0.0, 0.0)));
			}
			""";
	}
}
