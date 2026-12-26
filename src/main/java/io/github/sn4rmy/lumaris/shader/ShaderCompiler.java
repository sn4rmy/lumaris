package io.github.sn4rmy.lumaris.shader;

import io.github.sn4rmy.lumaris.api.LumarisMaterials;

import io.github.sn4rmy.lumaris.pack.PackDefinition;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Option;
import io.github.sn4rmy.lumaris.pack.PackError;
import io.github.sn4rmy.lumaris.pack.PackParser;
import io.github.sn4rmy.lumaris.pack.PackSource;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.shaderc.ShadercIncludeResolve;
import org.lwjgl.util.shaderc.ShadercIncludeResult;
import org.lwjgl.util.shaderc.ShadercIncludeResultRelease;

import static org.lwjgl.util.shaderc.Shaderc.*;

/**
 * Compiles pack GLSL to SPIR-V with shaderc (shipped with the game through LWJGL).
 */
public final class ShaderCompiler {
	private static final String VOXEL_HEADER = """
		#ifndef LUMARIS_VOXELS
		#define LUMARIS_VOXELS
		layout(std430) readonly buffer LumarisWorld {
		    ivec4 origin;
		    ivec4 size;
		    ivec4 previousOrigin;
		    uint data[];
		} world_voxels;
		// the lowest block of the volume, now and in the last frame, and its extent in blocks
		ivec3 worldVoxelOrigin() { return world_voxels.origin.xyz; }
		ivec3 worldVoxelOriginPrevious() { return world_voxels.previousOrigin.xyz; }
		ivec3 worldVoxelSize() { return world_voxels.size.xyz; }
		const uint VOXEL_LOADED = 1u, VOXEL_BLOCK = 2u, VOXEL_OCCLUDER = 4u, VOXEL_FLUID = 8u, VOXEL_TRANSLUCENT = 16u;
		struct WorldVoxel { uint groupId, blockLight, skyLight, emission, flags; };
		// a section's entry in the table: where its blocks start in data, 0 for none, and whether all of them are air
		const uint LUMARIS_SECTION_AIR = 0x80000000u;
		uint lumarisSectionEntry(ivec3 s) {
		    ivec3 n = world_voxels.size.xyz >> 4;
		    return world_voxels.data[s.x + n.x * (s.z + n.z * s.y)];
		}
		uint lumarisVoxelIndex(ivec3 p) {
		    ivec3 q = p & 15;
		    return uint(q.x + 16 * q.z + 256 * q.y);
		}
		// where the block's section starts in data, 0 for none; index: the block's place in the section
		uint lumarisVoxelPage(ivec3 blockPos, out uint index) {
		    ivec3 p = blockPos - world_voxels.origin.xyz;
		    index = 0u;
		    if (any(lessThan(p, ivec3(0))) || any(greaterThanEqual(p, world_voxels.size.xyz))) return 0u;
		    index = lumarisVoxelIndex(p);
		    return lumarisSectionEntry(p >> 4) & ~LUMARIS_SECTION_AIR;
		}
		WorldVoxel lumarisUnpackVoxel(uint v) {
		    // four bits for five flags: a block is always loaded, so there the lowest bit says whether light shines through it
		    uint flags = v >> 28;
		    if ((flags & VOXEL_BLOCK) != 0u) flags = flags | VOXEL_LOADED | (flags & 1u) << 4;
		    return WorldVoxel(v & 65535u, (v >> 16) & 15u, (v >> 20) & 15u, (v >> 24) & 15u, flags);
		}
		WorldVoxel worldVoxel(ivec3 blockPos) {
		    uint index;
		    uint page = lumarisVoxelPage(blockPos, index);
		    return lumarisUnpackVoxel(page != 0u ? world_voxels.data[page + index] : 0u);
		}
		#ifdef LUMARIS_VOXEL_COLOUR
		// The block's average colour in the atlas's encoding (a texel of the block atlas), biome tint included; a: how opaque its faces are
		// on average (leaves about 0.7, glass low). All zero for air and outside the volume.
		vec4 worldVoxelColour(ivec3 blockPos) {
		    uint index;
		    uint page = lumarisVoxelPage(blockPos, index);
		    return unpackUnorm4x8(page != 0u ? world_voxels.data[page + 4096u + index] : 0u);
		}
		#endif
		#if defined(LUMARIS_VOXEL_SHAPE) || defined(LUMARIS_VOXEL_SHAPE_OFF)
		const uint SHAPE_EMPTY = 0u, SHAPE_WHOLE = 1u;
		#endif
		#ifdef LUMARIS_VOXEL_SHAPE
		// The block's shape: SHAPE_EMPTY, SHAPE_WHOLE, or a number for voxelShapeSolid.
		uint worldVoxelShape(ivec3 blockPos) {
		    uint index;
		    uint page = lumarisVoxelPage(blockPos, index);
		    return page != 0u ? (world_voxels.data[page + LUMARIS_VOXEL_SHAPE_PLANE + (index >> 1)] >> (16u * (index & 1u))) & 65535u : SHAPE_EMPTY;
		}
		// 4 x 4 x 4 sixteenths of a shape, those around p (0..15)
		uvec2 lumarisShapeBrick(uint shape, ivec3 p) {
		    ivec3 b = p >> 2;
		    uint at = LUMARIS_VOXEL_SHAPE_TABLE + 128u * shape + 2u * uint(b.x + 4 * b.z + 16 * b.y);
		    return uvec2(world_voxels.data[at], world_voxels.data[at + 1u]);
		}
		bool lumarisBrickSolid(uvec2 brick, ivec3 p) {
		    int bit = (p.x & 3) + 4 * (p.z & 3) + 16 * (p.y & 3);
		    return ((brick[bit >> 5] >> (bit & 31)) & 1u) != 0u;
		}
		// Is this sixteenth of the block solid? p: 0..15 from the block's lowest corner.
		bool voxelShapeSolid(uint shape, ivec3 p) {
		    return shape == SHAPE_WHOLE || (shape != SHAPE_EMPTY && lumarisBrickSolid(lumarisShapeBrick(shape, p), p));
		}
		#elif defined(LUMARIS_VOXEL_SHAPE_OFF)
		// "shape" is off for now: every block fills its cell, as for traceWorld
		uint worldVoxelShape(ivec3 blockPos) { return (worldVoxel(blockPos).flags & VOXEL_BLOCK) != 0u ? SHAPE_WHOLE : SHAPE_EMPTY; }
		bool voxelShapeSolid(uint shape, ivec3 p) { return shape != SHAPE_EMPTY; }
		#else
		// the error for using it names what is missing
		#define worldVoxelShape worldVoxelShape_needs_shape_in_world_voxels
		#endif
		int worldLightCount() { return world_voxels.origin.w; }
		int worldLightTotal() { return world_voxels.size.w; }
		ivec3 worldLightBlock(int index) {
		    ivec3 n = world_voxels.size.xyz >> 4;
		    uint p = world_voxels.data[n.x * n.y * n.z + index];
		    return world_voxels.origin.xyz + ivec3((uvec3(p) >> uvec3(0, 8, 16)) & 255u);
		}
		#endif
		""";

	private static final String WORLD_CHANGES_HEADER = """
		#ifndef LUMARIS_WORLD_CHANGES
		#define LUMARIS_WORLD_CHANGES
		const uint CHANGE_SECTION = 1u, CHANGE_REMOVED = 2u, CHANGE_LIGHT_ADDED = 3u, CHANGE_LIGHT_REMOVED = 4u;
		layout(std430) readonly buffer world_changes {
		    uint worldChangeHead;
		    uint worldChangeFrameStart;
		    uint worldChangeCapacity;
		    uint lumarisChangePadding;
		    ivec4 worldChangeOrigin;
		    uvec4 worldChangeRecords[];
		};
		struct WorldChange {
		    uint kind;
		    // a section kind: section coordinates; a light kind: block coordinates
		    ivec3 position;
		    // a section kind: the changed blocks inside the section, 0..15
		    ivec3 boxMin;
		    ivec3 boxMax;
		    // a light kind
		    uint emission;
		    uint groupId;
		};
		WorldChange worldChange(uint index) {
		    uvec4 r = worldChangeRecords[index & (worldChangeCapacity - 1u)];
		    WorldChange c;
		    c.kind = r.w & 15u;
		    c.position = ivec3(r.xyz);
		    c.boxMin = ivec3((r.w >> 4) & 15u, (r.w >> 8) & 15u, (r.w >> 12) & 15u);
		    c.boxMax = ivec3((r.w >> 16) & 15u, (r.w >> 20) & 15u, (r.w >> 24) & 15u);
		    c.emission = (r.w >> 4) & 15u;
		    c.groupId = r.w >> 8;
		    return c;
		}
		// True when records from 'since' on were overwritten or are from another world: rebuild from world_voxels.
		bool worldChangesLost(uint since) {
		    return worldChangeHead - since > worldChangeCapacity;
		}
		#endif
		""";

	private static final String WORLD_ENTITIES_HEADER = """
		#ifndef LUMARIS_WORLD_ENTITIES
		#define LUMARIS_WORLD_ENTITIES
		const uint ENTITY_CAMERA = 1u, ENTITY_ON_FIRE = 2u, ENTITY_GLOWING = 4u, ENTITY_PLAYER = 8u, ENTITY_ITEM = 16u, ENTITY_LIVING = 32u,
		    ENTITY_IN_WATER = 64u, ENTITY_ON_GROUND = 128u, ENTITY_INVISIBLE = 256u;
		struct WorldEntity {
		    vec3 boundsMin;
		    int id;
		    vec3 boundsMax;
		    uint groupId;
		    vec3 velocity;
		    uint flags;
		    vec3 look;
		    uint light;
		    uint mainHand;
		    uint offHand;
		    float eyeHeight;
		    float age;
		};
		// The light the entity gives (on fire, or the brightest block it holds or is), and that of each hand, 0..15.
		uint entityLight(WorldEntity e) { return e.light & 15u; }
		uint entityMainHandLight(WorldEntity e) { return (e.light >> 4) & 15u; }
		uint entityOffHandLight(WorldEntity e) { return (e.light >> 8) & 15u; }
		layout(std430) readonly buffer world_entities {
		    int worldEntityCount;
		    int worldEntityTotal;
		    ivec2 lumarisEntityPadding;
		    WorldEntity worldEntities[];
		};
		#endif
		""";

	private static final String WORLD_PARTICLES_HEADER = """
		#ifndef LUMARIS_WORLD_PARTICLES
		#define LUMARIS_WORLD_PARTICLES
		const uint PARTICLE_BLOCK_ATLAS = 1u, PARTICLE_ITEM_ATLAS = 2u;
		// A particle the game has made since the last frame.
		struct WorldParticle {
		    vec3 position;   // relative to the camera
		    float size;      // half the side of the game's quad, in blocks; 0 for a particle without a picture
		    vec3 velocity;   // blocks per tick
		    float lifetime;  // ticks
		    vec4 colour;     // what the game multiplies the picture with
		    vec4 uv;         // the picture in its atlas: min in xy, max in zw
		    uint groupId;    // particle_<name>, 0 if the kind is in no group
		    uint blockId;    // block_<name> of the block it is a piece of, or 0
		    uint flags;
		    uint light;
		};
		// Block and sky light, 0..1.
		vec2 particleLight(WorldParticle p) { return vec2(p.light & 0xffu, (p.light >> 16) & 0xffu) / 240.0; }
		layout(std430) readonly buffer world_particles {
		    int worldParticleCount;
		    int worldParticleTotal;
		    ivec2 lumarisParticlePadding;
		    WorldParticle worldParticles[];
		};
		#endif
		""";

	private static final String TRACE_HEADER = """
		#ifndef LUMARIS_TRACE
		#define LUMARIS_TRACE
		#include <lumaris.glsl>
		#include <lumaris_voxels.glsl>
		struct WorldHit {
		    ivec3 block;
		    vec3 normal;
		    float distance;
		    WorldVoxel voxel;
		};
		// Clips a ray in cells from the volume's corner to its size: the part [t, endT), the cell it starts in and the face it came through.
		bool lumarisEnter(vec3 p, vec3 d, float reach, ivec3 size, out float t, out float endT, out ivec3 cell, out vec3 normal) {
		    vec3 stepDir = sign(d);
		    bvec3 parallel = equal(stepDir, vec3(0));
		    vec3 delta = 1.0 / max(abs(d), vec3(1e-30));
		    vec3 nearT = -p * stepDir * delta;
		    vec3 farT = (vec3(size) - p) * stepDir * delta;
		    vec3 entry = mix(min(nearT, farT), vec3(-1e30), parallel);
		    vec3 exitT = mix(max(nearT, farT), vec3(1e30), parallel);
		    t = max(0.0, max(entry.x, max(entry.y, entry.z)));
		    endT = min(reach, min(exitT.x, min(exitT.y, exitT.z)));
		    vec3 q = p + d * t;
		    cell = clamp(ivec3(mix(floor(q), ceil(q) - 1.0, lessThan(d, vec3(0)))), ivec3(0), size - 1);
		    normal = -stepDir * vec3(equal(entry, vec3(t)));
		    for (int axis = 0; axis < 3; ++axis) {
		        if (parallel[axis] && (p[axis] < 0.0 || p[axis] >= size[axis])) return false;
		    }
		    return t < endT;
		}
		// only air, or not loaded
		bool lumarisNothingIn(uint section, uint mask) {
		    return section == 0u || ((section & LUMARIS_SECTION_AIR) != 0u && (mask & VOXEL_LOADED) == 0u);
		}
		// The ray goes on at once in the first cell behind the section it is in.
		void lumarisSkipSection(vec3 p, vec3 d, ivec3 stepDir, vec3 delta, inout float t, inout ivec3 cell, inout vec3 normal, inout vec3 nextT) {
		    bvec3 parallel = equal(stepDir, ivec3(0));
		    ivec3 low = cell & ~15;
		    vec3 exitT = mix((vec3(low + 16 * max(stepDir, ivec3(0))) - p) * vec3(stepDir) * delta, vec3(1e30), parallel);
		    t = min(exitT.x, min(exitT.y, exitT.z));
		    bvec3 axes = equal(exitT, vec3(t));
		    // along the other axes the ray is still in the section, whatever rounding says
		    ivec3 inside = clamp(ivec3(floor(p + d * t)), low, low + 15);
		    cell = mix(inside, low + mix(ivec3(-1), ivec3(16), greaterThan(stepDir, ivec3(0))), axes);
		    normal = -vec3(stepDir) * vec3(axes);
		    nextT = mix((vec3(cell + max(stepDir, ivec3(0))) - p) * vec3(stepDir) * delta, vec3(1e30), parallel);
		}
		bool traceWorld(vec3 origin, vec3 direction, float reach, uint mask, out WorldHit hit) {
		    if (!(reach > 0.0) || dot(direction, direction) == 0.0) return false;
		    vec3 d = normalize(direction);
		    vec3 p = vec3(frame.cameraBlock.xyz - world_voxels.origin.xyz) + (frame.cameraFract.xyz + origin);
		    ivec3 size = world_voxels.size.xyz;
		    float t, endT;
		    ivec3 cell;
		    vec3 normal;
		    if (!lumarisEnter(p, d, reach, size, t, endT, cell, normal)) return false;
		    ivec3 stepDir = ivec3(sign(d));
		    vec3 delta = 1.0 / max(abs(d), vec3(1e-30));
		    vec3 boundary = vec3(cell) + max(vec3(stepDir), vec3(0));
		    vec3 nextT = mix(abs(boundary - p) * delta, vec3(1e30), equal(stepDir, ivec3(0)));
		    for (int i = 0; i < size.x + size.y + size.z; ++i) {
		        if (t >= endT || any(lessThan(cell, ivec3(0))) || any(greaterThanEqual(cell, size))) break;
		        uint section = lumarisSectionEntry(cell >> 4);
		        if (lumarisNothingIn(section, mask)) {
		            lumarisSkipSection(p, d, stepDir, delta, t, cell, normal, nextT);
		            continue;
		        }
		        ivec3 block = world_voxels.origin.xyz + cell;
		        WorldVoxel v = lumarisUnpackVoxel(world_voxels.data[(section & ~LUMARIS_SECTION_AIR) + lumarisVoxelIndex(cell)]);
		        if ((v.flags & mask) != 0u) {
		            hit = WorldHit(block, normal, t, v);
		            return true;
		        }
		        t = min(nextT.x, min(nextT.y, nextT.z));
		        ivec3 axes = ivec3(equal(nextT, vec3(t)));
		        cell += axes * stepDir;
		        normal = -vec3(axes * stepDir);
		        nextT += vec3(axes) * delta;
		    }
		    return false;
		}
		#ifdef LUMARIS_VOXEL_SHAPE
		// One block of traceWorldShapes. p: the ray's start in sixteenths from the block's corner; t: where the ray is, in blocks, then where
		// it hits; from: the face it came through, then the one it hits; leaving: the ray starts in this block.
		bool lumarisHitShape(uint shape, vec3 p, vec3 d, bool leaving, inout float t, inout vec3 from) {
		    ivec3 stepDir = ivec3(sign(d));
		    bvec3 parallel = equal(stepDir, ivec3(0));
		    vec3 inverse = vec3(stepDir) / max(abs(d), vec3(1e-30));
		    float at = 16.0 * t;
		    vec3 q = p + d * at;
		    ivec3 cell = clamp(ivec3(mix(floor(q), ceil(q) - 1.0, lessThan(d, vec3(0)))), ivec3(0), ivec3(15));
		    vec3 normal = from;
		    for (int i = 0; i < 48; ++i) {
		        // empty bricks of 4 sixteenths are crossed at once
		        uvec2 brick = lumarisShapeBrick(shape, cell);
		        bool some = (brick.x | brick.y) != 0u;
		        bool solid = some && lumarisBrickSolid(brick, cell);
		        // the solid a ray starts in does not count: a surface between two sixteenths must not hit itself
		        leaving = leaving && solid;
		        if (solid && !leaving) {
		            t = at / 16.0;
		            from = normal;
		            return true;
		        }
		        int box = some ? 1 : 4;
		        ivec3 low = cell & ~(box - 1);
		        vec3 nextT = mix((vec3(low + box * max(stepDir, ivec3(0))) - p) * inverse, vec3(1e30), parallel);
		        at = min(nextT.x, min(nextT.y, nextT.z));
		        bvec3 axes = equal(nextT, vec3(at));
		        // along the other axes the ray is still in the box, whatever rounding says
		        ivec3 inside = clamp(ivec3(floor(p + d * at)), low, low + box - 1);
		        cell = mix(inside, low + mix(ivec3(-1), ivec3(box), greaterThan(stepDir, ivec3(0))), axes);
		        normal = -vec3(stepDir) * vec3(axes);
		        if (any(notEqual(cell & 15, cell))) return false;
		    }
		    return false;
		}
		// Like traceWorld, but a block is hit where its shape is solid, to 1/16 block.
		bool traceWorldShapes(vec3 origin, vec3 direction, float reach, uint mask, out WorldHit hit) {
		    if (!(reach > 0.0) || dot(direction, direction) == 0.0) return false;
		    vec3 d = normalize(direction);
		    vec3 p = vec3(frame.cameraBlock.xyz - world_voxels.origin.xyz) + (frame.cameraFract.xyz + origin);
		    ivec3 size = world_voxels.size.xyz;
		    float t, endT;
		    ivec3 cell;
		    vec3 normal;
		    if (!lumarisEnter(p, d, reach, size, t, endT, cell, normal)) return false;
		    ivec3 stepDir = ivec3(sign(d));
		    vec3 delta = 1.0 / max(abs(d), vec3(1e-30));
		    vec3 boundary = vec3(cell) + max(vec3(stepDir), vec3(0));
		    vec3 nextT = mix(abs(boundary - p) * delta, vec3(1e30), equal(stepDir, ivec3(0)));
		    for (int i = 0; i < size.x + size.y + size.z; ++i) {
		        if (t >= endT || any(lessThan(cell, ivec3(0))) || any(greaterThanEqual(cell, size))) break;
		        uint section = lumarisSectionEntry(cell >> 4);
		        if (lumarisNothingIn(section, mask)) {
		            lumarisSkipSection(p, d, stepDir, delta, t, cell, normal, nextT);
		            continue;
		        }
		        ivec3 block = world_voxels.origin.xyz + cell;
		        WorldVoxel v = lumarisUnpackVoxel(world_voxels.data[(section & ~LUMARIS_SECTION_AIR) + lumarisVoxelIndex(cell)]);
		        uint found = v.flags & mask;
		        if (found != 0u) {
		            // fluids and stained glass fill their cell
		            uint shape = (found & (VOXEL_FLUID | VOXEL_TRANSLUCENT)) != 0u ? SHAPE_WHOLE : worldVoxelShape(block);
		            float at = t;
		            vec3 face = normal;
		            if (shape == SHAPE_WHOLE || (shape != SHAPE_EMPTY && lumarisHitShape(shape, 16.0 * (p - vec3(cell)), d, i == 0, at, face))) {
		                if (at >= endT) return false;
		                hit = WorldHit(block, face, at, v);
		                return true;
		            }
		        }
		        t = min(nextT.x, min(nextT.y, nextT.z));
		        ivec3 axes = ivec3(equal(nextT, vec3(t)));
		        cell += axes * stepDir;
		        normal = -vec3(axes * stepDir);
		        nextT += vec3(axes) * delta;
		    }
		    return false;
		}
		#elif defined(LUMARIS_VOXEL_SHAPE_OFF)
		bool traceWorldShapes(vec3 origin, vec3 direction, float reach, uint mask, out WorldHit hit) {
		    return traceWorld(origin, direction, reach, mask, hit);
		}
		#else
		#define traceWorldShapes traceWorldShapes_needs_shape_in_world_voxels
		#endif
		#endif
		""";

	/** In pipeline order. */
	public enum Stage {
		VERTEX(shaderc_vertex_shader),
		TESS_CONTROL(shaderc_tess_control_shader),
		TESS_EVALUATION(shaderc_tess_evaluation_shader),
		GEOMETRY(shaderc_geometry_shader),
		FRAGMENT(shaderc_fragment_shader),
		COMPUTE(shaderc_compute_shader);

		final int kind;

		Stage(int kind) {
			this.kind = kind;
		}

		/** For messages: "tess control", "vertex"... */
		public String text() {
			return this.name().toLowerCase(Locale.ROOT).replace('_', ' ');
		}
	}

	public static final String BUILTIN_HEADER = "lumaris.glsl";
	public static final String BUILTIN_FULLSCREEN_VERTEX = "<lumaris:fullscreen.vert>";
	/** Vertex shaders for programs that have none of their own: every field of the header's vertex struct under its name. */
	public static final String BUILTIN_TERRAIN_VERTEX = "<lumaris:terrain.vert>";
	public static final String BUILTIN_ENTITY_VERTEX = "<lumaris:entity.vert>";
	public static final String BUILTIN_GAME_VERTEX = "<lumaris:game.vert>";
	/** Fragment shaders of a shadow pass without its own: the depth of what is not see-through, no colours. */
	public static final String BUILTIN_TERRAIN_SHADOW = "<lumaris:terrain_shadow.frag>";
	public static final String BUILTIN_ENTITY_SHADOW = "<lumaris:entity_shadow.frag>";
	/** Fragment shader of a shadow pass's generated program without its own: depth only. */
	public static final String BUILTIN_GENERATED_SHADOW = "<lumaris:generated_shadow.frag>";

	static final String FRAME_HEADER = """
		#ifndef LUMARIS_GLSL
		#define LUMARIS_GLSL
		layout(set = 0, binding = 0, std140) uniform LumarisFrame {
		    mat4  viewMatrix;
		    mat4  projectionMatrix;
		    mat4  viewMatrixInverse;
		    mat4  projectionMatrixInverse;
		    mat4  prevViewMatrix;
		    mat4  prevProjectionMatrix;
		    vec4  cameraPosition;
		    vec4  prevCameraPosition;
		    vec4  cameraMotion;
		    vec4  sunDirection;
		    vec4  moonDirection;
		    vec4  screenSize;
		    vec4  jitter;
		    float time;
		    float deltaTime;
		    int   frameIndex;
		    float rain;
		    float dayFactor;
		    float nearPlane;
		    float farPlane;
		    int   historyValid;
		    mat4  shadowViewMatrix;
		    mat4  shadowProjectionMatrix;
		    vec4  shadowLightDirection;
		    vec4  shadowMapSize;
		    float shadowDistance;
		    float thunder;
		    int   moonPhase;
		    float starBrightness;
		    vec4  skyColor;
		    vec4  fogColor;
		    vec4  sunsetColor;
		    vec4  fogRange;
		    mat4  handProjectionMatrix;
		    mat4  handProjectionMatrixInverse;
		    vec4  fogEnd;
		    mat4  shadowCascadeViewProjection[4];
		    vec4  shadowCascadeSize;
		    vec4  shadowCascadeSplit;
		    int   shadowCascadeCount;
		    int   cameraFluid;
		    int   worldDay;
		    float worldTime;
		    ivec4 cameraBlock;
		    vec4  cameraFract;
		    vec4  cameraLight;
		    vec4  climate;
		    vec4  effects;
		    vec4  playerEye;
		    ivec4 worldBounds;
		    ivec4 heldLight;
		    float wetness;
		    float lightningFlash;
		    float gamma;
		    float cloudHeight;
		    vec4  endFlash;
		    vec4  biomeWeights[4];
		    int   dimensionFlags;
		    int   cameraView;
		    vec2  renderScale;
		    vec4  displaySize;
		#ifdef LUMARIS_ENTITY_MOTION
		    vec4  entityMotion[512];
		#endif
		#ifdef LUMARIS_DYNAMIC_OPTIONS
		    LumarisOptions options;
		#endif
		#ifdef LUMARIS_PASS_AGES
		    LumarisAges age;
		#endif
		} frame;

		const int FLUID_NONE = 0;
		const int FLUID_WATER = 1;
		const int FLUID_LAVA = 2;
		const int FLUID_POWDER_SNOW = 3;
		const int DIMENSION_SKY_LIGHT = 1;
		const int DIMENSION_CEILING = 2;
		const int DIMENSION_SUN = 4;
		const int DIMENSION_END_SKY = 8;
		const int DIMENSION_FIXED_TIME = 16;

		// how much of a biome group (biome_<name>) the camera is in, 0..1
		float biomeWeight(int group) {
		    return frame.biomeWeights[group >> 2][group & 3];
		}
		#endif
		""";

	public static final String TERRAIN_HEADER_NAME = "lumaris_terrain.glsl";
	public static final String ENTITY_HEADER_NAME = "lumaris_entity.glsl";
	public static final String GAME_HEADER_NAME = "lumaris_game.glsl";
	public static final String SHADOW_HEADER_NAME = "lumaris_shadow.glsl";

	/** {@code <lumaris_shadow.glsl>}: finding a point in the shadow cascades (docs/FORMAT.md §4, `shadow`, Cascades). Sampling stays with the pack. */
	public static final String SHADOW_HEADER = """
		#ifndef LUMARIS_SHADOW_GLSL
		#define LUMARIS_SHADOW_GLSL
		#include <lumaris.glsl>

		// A camera-relative position in a cascade's map: xy the texture coordinates in its layer, z the depth to compare.
		vec3 shadowCascadeCoord(vec3 relative, int cascade) {
		    vec4 clip = frame.shadowCascadeViewProjection[cascade] * vec4(relative, 1.0);
		    return vec3(clip.xy * 0.5 + 0.5, clip.z);
		}

		// True if the coordinate lies in its map, at least `margin` (texture units) away from the edges.
		bool shadowCascadeContains(vec3 coord, float margin) {
		    return all(greaterThan(coord.xy, vec2(margin))) && all(lessThan(coord.xy, vec2(1.0 - margin))) && coord.z > 0.0 && coord.z < 1.0;
		}

		// The smallest (sharpest) cascade that contains the position, -1 if none does.
		int shadowCascadeFor(vec3 relative, float margin) {
		    for (int i = 0; i < frame.shadowCascadeCount; i++) {
		        if (shadowCascadeContains(shadowCascadeCoord(relative, i), margin)) {
		            return i;
		        }
		    }
		    return -1;
		}

		// 0 inside the cascade, rising to 1 over the last `band` (texture units) before its edge: how much of the next cascade to
		// mix in so the change of sharpness is a fade, not a seam.
		float shadowCascadeFade(vec3 coord, float margin, float band) {
		    vec2 inside = min(coord.xy - margin, 1.0 - margin - coord.xy);
		    return 1.0 - clamp(min(inside.x, inside.y) / band, 0.0, 1.0);
		}

		// Size of one texel of a cascade, in blocks (for normal offsets and filter radii that match the cascade's sharpness).
		float shadowCascadeTexel(int cascade) {
		    return 2.0 * frame.shadowCascadeSize[cascade] * frame.shadowMapSize.z;
		}

		// Depth units per block along the light in a cascade's map (for a depth bias given in blocks).
		float shadowCascadeDepthPerBlock(int cascade) {
		    mat4 m = frame.shadowCascadeViewProjection[cascade];
		    return length(vec3(m[0][2], m[1][2], m[2][2]));
		}
		#endif
		""";

	/**
	 * {@code <lumaris_game.glsl>}: the game's sky, particle, weather and cloud draws (docs/FORMAT.md §6.4). Vertex attributes a draw's
	 * format lacks read zeros from a constant binding; the push constant says which ones are real. Clouds have no vertices: their
	 * faces are decoded from the game's CloudFaces buffer as the game's cloud shader does.
	 */
	public static final String GAME_HEADER = """
		#ifndef LUMARIS_GAME_GLSL
		#define LUMARIS_GAME_GLSL
		layout(set = 2, binding = 0) uniform sampler2D gameTexture;
		layout(set = 2, binding = 1) uniform sampler2D gameLightmap;
		layout(set = 2, binding = 2, std140) uniform LumarisGamePass {
		    mat4 projection;    // the projection the game draws the world with this frame (jitter included)
		    mat4 viewRotation;  // camera rotation
		} gamePass;
		layout(set = 2, binding = 3, std140) uniform LumarisGameDraw {
		    mat4 modelView;      // the game's model-view of this draw (camera rotation, times the sun's or moon's for them)
		    mat4 textureMatrix;
		    vec4 colorModulator; // the draw's colour: the sky colour for the sky disc, star brightness, ...
		    vec3 modelOffset;
		} gameDraw;
		layout(set = 2, binding = 4, std140) uniform LumarisCloudInfo {
		    vec4 color;
		    vec3 offset;
		    vec3 cellSize;
		} lumaris_cloudInfo;
		layout(set = 2, binding = 5) uniform isamplerBuffer lumaris_cloudFaces;
		layout(push_constant) uniform LumarisGameFormat {
		    int flags;    // 1: colour, 2: uv, 4: light, 8: clouds
		    int element;  // GAME_*
		} lumaris_gameFormat;

		// what the game is drawing (gameElement())
		const int GAME_OTHER = 0;
		const int GAME_SKY_DISC = 1;           // the sky colour dome above the horizon
		const int GAME_SUNRISE = 2;            // the sunrise and sunset glow
		const int GAME_CELESTIAL = 3;          // sun, moon and the flash in the End (tell them apart by direction: frame.sunDirection, frame.endFlash)
		const int GAME_STARS = 4;
		const int GAME_END_SKY = 5;
		const int GAME_PARTICLE_OPAQUE = 6;
		const int GAME_PARTICLE_TRANSLUCENT = 7;
		const int GAME_WEATHER = 8;            // rain and snow
		const int GAME_CLOUDS = 9;

		int gameElement() {
		    return lumaris_gameFormat.element;
		}

		// true if the draw's vertices have this attribute: 1 colour, 2 uv (a texture), 4 light
		bool gameHas(int what) {
		    return (lumaris_gameFormat.flags & what) != 0;
		}

		struct GameVertex {
		    vec3 position;  // relative to the camera, world axes, in blocks (the sky: a large dome around the camera)
		    vec4 color;     // vertex colour (1 if the format has none); not multiplied by gameDraw.colorModulator
		    vec2 uv;        // coordinates in gameTexture (0 if the format has none)
		    vec2 light;     // x: block light, y: sky light, 0..1 (particles and weather; 1, 1 for others)
		    vec3 normal;    // clouds: the face's normal; (0, 0, 0) for everything else
		    int particleId; // particles: particle_<name> of the pack's particle_groups, 0 if the kind is in none
		    int blockId;    // particles that are pieces of a block: block_<name> of the pack's block_groups, or 0
		};

		#ifdef LUMARIS_VERTEX_SHADER
		invariant gl_Position;
		layout(location = 0) in vec3 lumaris_Position;
		layout(location = 1) in vec4 lumaris_Color;
		layout(location = 2) in vec2 lumaris_UV0;
		layout(location = 3) in ivec2 lumaris_UV2;

		// how many ids of particles there are, 0 included: the rest of the number in the light's spare bits is the block's
		#ifndef LUMARIS_PARTICLE_IDS
		#define LUMARIS_PARTICLE_IDS 1
		#endif

		vec3 lumaris_worldRelative(vec3 local) {
		    vec3 view = (gameDraw.modelView * vec4(local, 1.0)).xyz;
		    return transpose(mat3(gamePass.viewRotation)) * view;
		}

		GameVertex lumaris_cloudVertex() {
		    const vec3 normals[6] = vec3[](vec3(0, -1, 0), vec3(0, 1, 0), vec3(0, 0, -1), vec3(0, 0, 1), vec3(-1, 0, 0), vec3(1, 0, 0));
		    const float shades[6] = float[](0.7, 1.0, 0.8, 0.8, 0.9, 0.9);
		    int quadVertex = gl_VertexIndex % 4;
		    int index = (gl_VertexIndex / 4) * 3;
		    int cellX = texelFetch(lumaris_cloudFaces, index).r;
		    int cellZ = texelFetch(lumaris_cloudFaces, index + 1).r;
		    int flags = texelFetch(lumaris_cloudFaces, index + 2).r;
		    int direction = flags & 7;
		    bool inside = (flags & 16) != 0;
		    bool topColor = (flags & 32) != 0;
		    cellX = (cellX << 1) | ((flags & 128) >> 7);
		    cellZ = (cellZ << 1) | ((flags & 64) >> 6);
		    int corner = direction * 4 + (inside ? 3 - quadVertex : quadVertex);
		    vec3 faceVertex = vec3((0xF03CC3 >> corner) & 1, (0x6666F0 >> corner) & 1, (0xC3F066 >> corner) & 1);
		    vec3 local = faceVertex * lumaris_cloudInfo.cellSize + vec3(cellX, 0, cellZ) * lumaris_cloudInfo.cellSize + lumaris_cloudInfo.offset;
		    GameVertex v;
		    v.position = lumaris_worldRelative(local);
		    v.color = vec4(vec3(topColor ? 1.0 : shades[direction]), 1.0) * lumaris_cloudInfo.color;
		    v.uv = vec2(0.0);
		    v.light = vec2(1.0);
		    v.normal = normals[direction] * (inside ? -1.0 : 1.0);
		    v.particleId = 0;
		    v.blockId = 0;
		    return v;
		}

		GameVertex gameVertex() {
		    int flags = lumaris_gameFormat.flags;
		    if ((flags & 8) != 0) {
		        return lumaris_cloudVertex();
		    }
		    GameVertex v;
		    v.position = lumaris_worldRelative(lumaris_Position);
		    v.color = (flags & 1) != 0 ? lumaris_Color : vec4(1.0);
		    v.uv = (flags & 2) != 0 ? lumaris_UV0 : vec2(0.0);
		    v.light = (flags & 4) != 0 ? clamp(vec2(lumaris_UV2 & 0xff) / 240.0, 0.0, 1.0) : vec2(1.0);
		    v.normal = vec3(0.0);
		    int id = ((lumaris_UV2.x >> 8) & 0xff) | (lumaris_UV2.y & 0xff00);
		    v.particleId = id % LUMARIS_PARTICLE_IDS;
		    v.blockId = id / LUMARIS_PARTICLE_IDS;
		    return v;
		}
		#endif

		// the game's transform of GameVertex.position, for gl_Position (in the last shader before the fragment shader)
		vec4 gameClipPosition(vec3 position) {
		    return gamePass.projection * gamePass.viewRotation * vec4(position, 1.0);
		}

		// the game's lightmap colour for GameVertex.light, sampled as the game does
		vec3 gameLightmapColor(vec2 light) {
		    return texture(gameLightmap, clamp(light * (240.0 / 255.0) + 0.5 / 16.0, vec2(0.5 / 16.0), vec2(15.5 / 16.0))).rgb;
		}
		#endif
		""";

	/**
	 * {@code <lumaris_entity.glsl>}: the game's entity vertices (its ENTITY layout; formats without a normal or overlay get zeros from a
	 * constant binding) and the textures of the draw. The entity id rides in the overlay coordinates above their low 4 bits.
	 */
	public static final String ENTITY_HEADER = """
		#ifndef LUMARIS_ENTITY_GLSL
		#define LUMARIS_ENTITY_GLSL
		#ifdef LUMARIS_ENTITY_MOTION
		#include <lumaris.glsl>
		#endif
		// 0.0 for solid models, the game's cutout threshold otherwise
		layout(constant_id = 1000) const float entityAlphaCutout = 0.0;

		layout(set = 2, binding = 0) uniform sampler2D entityTexture;
		layout(set = 2, binding = 1) uniform sampler2D entityOverlayTexture;
		layout(set = 2, binding = 2) uniform sampler2D entityLightmap;
		layout(set = 2, binding = 3, std140) uniform LumarisEntityPass {
		    mat4  projection;           // the projection the game draws the world with this frame (jitter included); shadow pass: shadow projection; hand program: the hand's
		    mat4  modelView;            // camera rotation; shadow pass: shadow view
		    ivec4 cameraBlockPosition;  // xyz: floor(camera position); w: 1 when entityClipPosition uses the draw's own model-view
		    vec4  cameraOffset;         // xyz: cameraBlockPosition - camera position
		    ivec4 shadowCascade;        // x: the cascade being drawn in the shadow pass, 0 elsewhere
		} entityPass;
		layout(set = 2, binding = 4, std140) uniform LumarisEntityDraw {
		    mat4 modelView;             // the game's model-view of this draw: the camera rotation, with a small depth offset for decals
		} lumaris_entityDraw;

		struct EntityVertex {
		    vec3  position;   // relative to the camera, world axes, in blocks
		    vec3  normal;     // world space, unit length; (0, 0, 0) for models without normals (blocks carried by entities)
		    vec4  color;      // vertex colour (tint, dyed leather, ...)
		    vec2  uv;         // coordinates in entityTexture
		    vec2  light;      // x: block light, y: sky light, 0..1
		    ivec2 overlay;    // texel of entityOverlayTexture: the red hurt flash and the white flash of a creeper about to explode
		    int   entityId;   // 1 + index into entity_groups, 0 if the entity is in no group
		};

		#ifdef LUMARIS_VERTEX_SHADER
		invariant gl_Position;
		layout(location = 0) in vec3 lumaris_Position;
		layout(location = 1) in vec4 lumaris_Color;
		layout(location = 2) in vec2 lumaris_UV0;
		layout(location = 3) in ivec2 lumaris_UV1;
		layout(location = 4) in ivec2 lumaris_UV2;
		layout(location = 5) in vec4 lumaris_Normal;

		EntityVertex entityVertex() {
		    EntityVertex v;
		    v.position = lumaris_Position;
		    float len = length(lumaris_Normal.xyz);
		    v.normal = len > 0.0 ? lumaris_Normal.xyz / len : vec3(0.0);
		    v.color = lumaris_Color;
		    v.uv = lumaris_UV0;
		    v.light = clamp(vec2(lumaris_UV2) / 240.0, 0.0, 1.0);
		    v.overlay = lumaris_UV1 & 15;
		    v.entityId = (lumaris_UV1.x >> 4) | ((lumaris_UV1.y >> 4) << 11);
		#ifdef LUMARIS_ENTITY_MOTION
		    if ((v.entityId & 65536) != 0) v.entityId = int(frame.entityMotion[v.entityId & 511].w);
		#endif
		    return v;
		}
		#endif

		// The game's transform: use it for gl_Position so entities and terrain share one depth.
		vec4 entityClipPosition(vec3 position) {
		    mat4 modelView = entityPass.cameraBlockPosition.w != 0 ? lumaris_entityDraw.modelView : entityPass.modelView;
		    return entityPass.projection * modelView * vec4(position, 1.0);
		}

		// The overlay colour for EntityVertex.overlay: mix(overlay.rgb, albedo, overlay.a) as the game does.
		vec4 entityOverlayColor(ivec2 overlay) {
		    return texelFetch(entityOverlayTexture, overlay, 0);
		}

		// The game's lightmap colour for a light value (x: block, y: sky).
		vec3 entityLightmapColor(vec2 light) {
		    return texture(entityLightmap, (light * 15.0 + 0.5) / 16.0).rgb;
		}
		#endif
		""";

	/**
	 * Decoding of the game's terrain vertex data. The game draws terrain by vertex pulling: per quad ("face") a few packed words in a
	 * texel buffer, plus the model's quad corners ("baked quads") shared by all faces of a section. The layout is the game's
	 * (SectionBufferBuilder, TerrainRenderPipelineVariant); this header keeps packs independent of it.
	 */
	public static String terrainHeader(int faceTexels, int bakedFaceTexels, int bakedCornerTexels) {
		return terrainHeader("""
			#define LUMARIS_FACE_TEXELS %d
			#define LUMARIS_BAKED_FACE_TEXELS %d
			#define LUMARIS_BAKED_CORNER_TEXELS %d
			""".formatted(faceTexels, bakedFaceTexels, bakedCornerTexels), """
			layout(set = 2, binding = 0) uniform usamplerBuffer lumaris_terrainData;
			layout(location = 0) in ivec3 lumaris_chunkPosition;
			layout(location = 1) in float lumaris_chunkVisibility;
			layout(location = 2) in ivec2 lumaris_bufferOffsets;

			vec3 lumaris_cornerPosition(int bakedIndex, int corner) {
			    return uintBitsToFloat(texelFetch(lumaris_terrainData, bakedIndex + corner * LUMARIS_BAKED_CORNER_TEXELS).xyz);
			}

			vec2 lumaris_cornerUv(int bakedIndex, int corner) {
			    int texel = bakedIndex + corner * LUMARIS_BAKED_CORNER_TEXELS;
			    return uintBitsToFloat(uvec2(texelFetch(lumaris_terrainData, texel).w, texelFetch(lumaris_terrainData, texel + 1).x));
			}

			TerrainVertex terrainVertex() {
			    int face = gl_VertexIndex >> 2;
			    int corner = gl_VertexIndex & 3;
			    int faceStart = lumaris_bufferOffsets.x + face * LUMARIS_FACE_TEXELS;
			    uvec4 word0 = texelFetch(lumaris_terrainData, faceStart);
			    uvec4 word1 = texelFetch(lumaris_terrainData, faceStart + 1);

			    vec3 cellOffset = vec3(ivec3(word0.x & 0xFFu, (word0.x >> 8) & 0xFFu, (word0.x >> 16) & 0xFFu) - 7) / 15.0;
			    int bakedIndex = lumaris_bufferOffsets.y + int(word1.y) * LUMARIS_BAKED_FACE_TEXELS;
			    uvec4 cornerData = texelFetch(lumaris_terrainData, bakedIndex + corner * LUMARIS_BAKED_CORNER_TEXELS);
			    uint v = texelFetch(lumaris_terrainData, bakedIndex + corner * LUMARIS_BAKED_CORNER_TEXELS + 1).x;

			    TerrainVertex vertex;
			    vec3 local = cellOffset + uintBitsToFloat(cornerData.xyz);
			    vertex.position = local + vec3(lumaris_chunkPosition - terrain.cameraBlockPosition.xyz) + terrain.cameraOffset.xyz;

			    // from the diagonals, as in the meshes for Sodium: flowing water is not flat
			    vec3 n = cross(lumaris_cornerPosition(bakedIndex, 2) - lumaris_cornerPosition(bakedIndex, 0),
			        lumaris_cornerPosition(bakedIndex, 3) - lumaris_cornerPosition(bakedIndex, 1));
			    vertex.normal = dot(n, n) > 0.0 ? normalize(n) : vec3(0.0, 1.0, 0.0);

			    vertex.tint = vec3((word0.y >> 8) & 0xFFu, (word0.y >> 16) & 0xFFu, (word0.y >> 24) & 0xFFu) / 255.0;
			    vertex.shade = float((word0.z >> (8u * uint(corner))) & 0xFFu) / 255.0;
			    vertex.uv = vec2(uintBitsToFloat(cornerData.w), uintBitsToFloat(v));
			    vertex.midUv = (lumaris_cornerUv(bakedIndex, 0) + lumaris_cornerUv(bakedIndex, 1) + lumaris_cornerUv(bakedIndex, 2)
			        + lumaris_cornerUv(bakedIndex, 3)) * 0.25;
			    uint lightPair = corner < 2 ? word0.w : word1.x;
			    uint light = (lightPair >> (16u * uint(corner & 1))) & 0xFFFFu;
			    vertex.light = clamp(vec2(light & 0xFFu, light >> 8) / 240.0, 0.0, 1.0);
			    vertex.blockId = int(word1.z);
			    vertex.visibility = lumaris_chunkVisibility;
			    return vertex;
			}
			""");
	}

	/**
	 * The parts of {@code <lumaris_terrain.glsl>} every terrain renderer shares: bindings 1..3 of set 2, {@code TerrainVertex}, the clip
	 * transform and the atlas and lightmap helpers. {@code vertexPart} declares the renderer's vertex inputs and {@code terrainVertex()}.
	 */
	public static String terrainHeader(String defines, String vertexPart) {
		return """
			#ifndef LUMARIS_TERRAIN_GLSL
			#define LUMARIS_TERRAIN_GLSL
			%s
			// 0.0 for the solid layer, the game's cutout threshold for the cutout layer
			layout(constant_id = 1000) const float terrainAlphaCutout = 0.0;

			layout(set = 2, binding = 1) uniform sampler2D terrainAtlas;
			layout(set = 2, binding = 2) uniform sampler2D terrainLightmap;
			layout(set = 2, binding = 3, std140) uniform LumarisTerrain {
			    mat4  projection;           // the projection the game draws the world with this frame (jitter included)
			    mat4  modelView;            // the game's terrain model-view (camera rotation)
			    ivec4 cameraBlockPosition;  // xyz: floor(camera position)
			    vec4  cameraOffset;         // xyz: cameraBlockPosition - camera position
			    ivec4 shadowCascade;        // x: the cascade being drawn in the shadow pass, 0 elsewhere
			} terrain;

			struct TerrainVertex {
			    vec3  position;    // relative to the camera, world axes, in blocks
			    vec3  normal;      // world space, unit length, from the quad's corners
			    vec3  tint;        // biome / block colour
			    float shade;       // the game's directional shading times ambient occlusion
			    vec2  uv;          // block atlas coordinates
			    vec2  midUv;       // middle of the face in the atlas: uv.y < midUv.y at the upper corners of a plant
			    vec2  light;       // x: block light, y: sky light, 0..1
			    int   blockId;     // 1 + index into block_groups, 0 if the block is in no group
			    float visibility;  // < 1 while a freshly loaded chunk fades in
			};

			#ifdef LUMARIS_VERTEX_SHADER
			invariant gl_Position;
			#ifndef LUMARIS_GENERATED
			%s
			#endif
			#endif

			// The game's transform: use it for gl_Position so the depth matches the game's depth buffer.
			vec4 terrainClipPosition(vec3 position) {
			    return terrain.projection * terrain.modelView * vec4(position, 1.0);
			}

			#ifdef LUMARIS_FRAGMENT_SHADER
			// The block atlas as the game shows it: each texel flat, only the border between two texels blended over about one
			// screen pixel, mipmaps when minified. Without Sodium the atlas sampler filters linearly, so plain texture() blurs magnified
			// blocks (Sodium reads it with its own filter, nearest by default).
			vec4 terrainSampleAtlas(vec2 uv) {
			    vec2 texel = uv * vec2(textureSize(terrainAtlas, 0));
			    vec2 texelsPerPixel = min(fwidth(texel), vec2(1.0));
			    vec2 border = floor(texel + 0.5);
			    vec2 sharp = border + clamp((texel - border) / max(texelsPerPixel, vec2(1e-4)), -0.5, 0.5);
			    return textureGrad(terrainAtlas, sharp / vec2(textureSize(terrainAtlas, 0)), dFdx(uv), dFdy(uv));
			}
			#endif

			// The game's lightmap colour for a light value (x: block, y: sky).
			vec3 terrainLightmapColor(vec2 light) {
			    return texture(terrainLightmap, (light * 15.0 + 0.5) / 16.0).rgb;
			}
			#endif
			""".formatted(defines, vertexPart);
	}

	public static final String FULLSCREEN_VERTEX = """
		#version 460
		layout(location = 0) out vec2 uv;
		void main() {
		    vec2 position = vec2(float((gl_VertexIndex << 1) & 2), float(gl_VertexIndex & 2)) * 2.0 - 1.0;
		    gl_Position = vec4(position, 0.0, 1.0);
		    uv = position * 0.5 + 0.5;
		}
		""";

	private static final Map<String, String> BUILTIN = Map.of(
		BUILTIN_FULLSCREEN_VERTEX, FULLSCREEN_VERTEX,
		BUILTIN_GENERATED_SHADOW, """
			#version 460
			void main() {
			}
			""",
		BUILTIN_TERRAIN_VERTEX, """
			#version 460
			#include <lumaris.glsl>
			#include <lumaris_terrain.glsl>
			out vec3 position;
			out vec3 normal;
			out vec3 tint;
			out float shade;
			out vec2 uv;
			out vec2 midUv;
			out vec2 light;
			flat out int blockId;
			out float visibility;
			void main() {
			    TerrainVertex v = terrainVertex();
			    gl_Position = terrainClipPosition(v.position);
			    position = v.position;
			    normal = v.normal;
			    tint = v.tint;
			    shade = v.shade;
			    uv = v.uv;
			    midUv = v.midUv;
			    light = v.light;
			    blockId = v.blockId;
			    visibility = v.visibility;
			}
			""",
		BUILTIN_ENTITY_VERTEX, """
			#version 460
			#include <lumaris.glsl>
			#include <lumaris_entity.glsl>
			out vec3 position;
			out vec3 normal;
			out vec4 color;
			out vec2 uv;
			out vec2 light;
			flat out ivec2 overlay;
			flat out int entityId;
			void main() {
			    EntityVertex v = entityVertex();
			    gl_Position = entityClipPosition(v.position);
			    position = v.position;
			    normal = v.normal;
			    color = v.color;
			    uv = v.uv;
			    light = v.light;
			    overlay = v.overlay;
			    entityId = v.entityId;
			}
			""",
		BUILTIN_GAME_VERTEX, """
			#version 460
			#include <lumaris.glsl>
			#include <lumaris_game.glsl>
			out vec3 position;
			out vec4 color;
			out vec2 uv;
			out vec2 light;
			out vec3 normal;
			flat out int particleId;
			flat out int blockId;
			void main() {
			    GameVertex v = gameVertex();
			    gl_Position = gameClipPosition(v.position);
			    position = v.position;
			    color = v.color * gameDraw.colorModulator;
			    uv = v.uv;
			    light = v.light;
			    normal = v.normal;
			    particleId = v.particleId;
			    blockId = v.blockId;
			}
			""",
		BUILTIN_TERRAIN_SHADOW, """
			#version 460
			#include <lumaris.glsl>
			#include <lumaris_terrain.glsl>
			in vec2 uv;
			void main() {
			    if (terrainAlphaCutout > 0.0 && textureLod(terrainAtlas, uv, 0.0).a < terrainAlphaCutout) {
			        discard;
			    }
			}
			""",
		BUILTIN_ENTITY_SHADOW, """
			#version 460
			#include <lumaris.glsl>
			#include <lumaris_entity.glsl>
			in vec4 color;
			in vec2 uv;
			void main() {
			    if (entityAlphaCutout > 0.0 && textureLod(entityTexture, uv, 0.0).a * color.a < entityAlphaCutout) {
			        discard;
			    }
			}
			""");

	/** The end of {@link #injectPreamble}'s part in preprocessed text: the first '#line' that names no file. */
	private static final Pattern PREAMBLE_END = Pattern.compile("(?m)^#line \\d+$");
	private static final Pattern PREAMBLE_CONSTANT = Pattern.compile("(?:layout\\(constant_id = \\d+\\) )?const \\w+ (\\w+) = .*;");
	private static final Pattern WORD = Pattern.compile("[A-Za-z_]\\w*");

	private static final int MAX_INCLUDE_DEPTH = 32;
	private static final int MAX_INCLUDES = 4096;
	private static final long MAX_INCLUDED_CHARACTERS = 16L << 20;

	/** What the SPIR-V of a shader depends on, apart from the files it includes. Options are specialization constants: not in the text. */
	private record CacheKey(String name, Stage stage, String text, String terrainHeader, boolean preprocess) {}

	private static final class CacheEntry {
		/** SPIR-V, or the preprocessed text. */
		final byte[] result;
		/** The pack files the shader included, with the text they had. */
		final Map<String, String> includes;
		/** The load that last used it. */
		int load;

		CacheEntry(byte[] result, Map<String, String> includes, int load) {
			this.result = result;
			this.includes = includes;
			this.load = load;
		}
	}

	/**
	 * SPIR-V of earlier loads, so that a reload (F6, an option, a profile) compiles only shaders whose text or included files changed.
	 * Entries that none of the last {@link #CACHED_LOADS} loads used are dropped: a pack with shaders of its own for some dimensions is
	 * loaded again at every portal.
	 */
	private static final int CACHED_LOADS = 6;
	private static final Map<CacheKey, CacheEntry> CACHE = new HashMap<>();
	private static int loads;

	private final @Nullable PackSource source;
	private final String optionPreamble;
	private final String terrainHeader;
	private Map<Integer, Integer> storageFormats = Map.of();

	/** The pack's files; null only for the built-in shaders. */
	public @Nullable PackSource source() {
		return this.source;
	}

	/**
	 * One compiler per pack load. {@code features}: ids of the optional GPU features the device has turned on; {@code optionValues}: the
	 * configured value of each option, for those the preprocessor sees.
	 */
	public ShaderCompiler(PackSource source, PackDefinition pack, String terrainHeader, Collection<String> features, List<Object> optionValues) {
		this.source = source;
		this.optionPreamble = (pack.rays() != null ? RayShaders.preamble(pack.rays()) : "") + buildFeaturePreamble(features) + buildOptionPreamble(pack.options(), optionValues) + buildBlockGroupPreamble(pack.blockGroups())
			+ buildEntityGroupPreamble(pack.entityGroups()) + buildParticleGroupPreamble(pack.particleGroups()) + buildBiomeGroupPreamble(pack.biomeGroups()) + buildDimensionPreamble(pack) + materialPreamble(pack)
			+ (pack.reads(PackDefinition.MOTION) && pack.drawsEntities() ? "#define LUMARIS_ENTITY_MOTION 1\n" : "")
			+ (pack.upscaler() != null ? "#define LUMARIS_UPSCALING 1\n" : "")
			+ (pack.upscaler() != null && pack.upscaler().temporal ? "#define LUMARIS_TEMPORAL_UPSCALING 1\n" : "") + buildAgePreamble(pack.agedPasses())
			+ voxelPreamble(pack.voxels());
		if (pack.reads(PackDefinition.MOTION)) {
			MotionShaders.install(this);
		}
		this.terrainHeader = terrainHeader;
		synchronized (CACHE) {
			int load = ++loads;
			CACHE.values().removeIf(entry -> entry.load <= load - CACHED_LOADS);
		}
	}

	/**
	 * Format qualifiers of storage images to change in what {@link #compile} returns (SPIR-V image formats, old to new): the formats this GPU
	 * uses instead of the pack's (docs/FORMAT.md §3), for the pass whose shaders are being compiled.
	 */
	public void storageFormats(Map<Integer, Integer> changes) {
		this.storageFormats = changes;
	}

	private final Map<String, String> internal = new HashMap<>();

	public void internal(String path, String source) {
		this.internal.put(path, source);
	}

	private String shaderText(String path) throws PackError {
		if (BUILTIN.containsKey(path)) {
			return BUILTIN.get(path);
		}
		return this.internal.containsKey(path) ? this.internal.get(path) : read(path);
	}

	/** What {@link #read} has read: many shaders include the same files. */
	private final Map<String, String> files = new HashMap<>();

	/** A text file of the pack, as it was when this load first asked for it. */
	private String read(String path) throws PackError {
		String text = this.files.get(path);
		if (text == null) {
			text = this.source.read(path);
			this.files.put(path, text);
		}
		return text;
	}

	/** The text shaders are compiled from: preprocessed, declarations by name with their numbers. For {@link #declarations}. */
	private final Map<String, String> resolved = new HashMap<>();

	/**
	 * Compiles a shader of the pack. {@code names}: what it may declare without numbers. The returned buffer is allocated with MemoryUtil
	 * and must be freed by the caller.
	 */
	public ByteBuffer compile(String path, Stage stage, ShaderNames names) throws PackError {
		String text = text(path, stage, names);
		this.resolved.put(stage + path, text);
		ByteBuffer spirv = compileSource(path, text, stage);
		if (!this.storageFormats.isEmpty()) {
			SpirvInfo.patchStorageFormats(spirv, this.storageFormats);
		}
		return spirv;
	}

	/** What {@link #compile} gives to the compiler: macros and includes expanded, declarations by name with their numbers. */
	private String text(String path, Stage stage, ShaderNames names) throws PackError {
		String whole = injectPreamble(path, shaderText(path), stage, names.repeated, names.generated);
		return names.resolve(stage, path, new String(cached(path, whole, stage, true), StandardCharsets.UTF_8));
	}

	/** Shaders that other threads compile for {@link #compile}. */
	private final Map<CacheKey, Future<byte[]>> ahead = new HashMap<>();

	/**
	 * Starts compiling all shaders of the pack on {@code threads}; {@link #compile} then waits for the one it is asked for. Only the
	 * compiler proper runs there: shaderc calls Java for every include, and such calls from other threads have crashed the JVM in the game.
	 */
	public void compileAhead(PackDefinition pack, ExecutorService threads) {
		for (PackDefinition.Pass pass : pack.schedule()) {
			if (pass.type() == PackDefinition.PassType.UPSCALE) {
				// no shaders of the pack
				continue;
			}
			ShaderNames names = new ShaderNames(pack, pass);
			if (pass.compute() != null) {
				names.program(null);
				compileAhead(pass.compute(), Stage.COMPUTE, names, threads);
			}
			for (PackDefinition.PassProgram used : pass.programs()) {
				names.program(used.program()).generated(pass.generated() != null && used.program() == pass.generated().program());
				for (Stage stage : Stage.values()) {
					String path = used.program().shader(stage);
					if (path != null) {
						compileAhead(path, stage, names, threads);
					}
				}
			}
		}
	}

	private void compileAhead(String path, Stage stage, ShaderNames names, ExecutorService threads) {
		String text;
		try {
			text = text(path, stage, names);
		} catch (PackError e) {
			// compile() comes across it again when it is this shader's turn
			return;
		}
		CacheKey key = new CacheKey(path, stage, digest(text), this.terrainHeader, false);
		synchronized (CACHE) {
			if (CACHE.containsKey(key)) {
				return;
			}
		}
		this.ahead.computeIfAbsent(key, k -> threads.submit(() -> build(k, text, null)));
	}

	/** The result of work on another thread, or what went wrong there. */
	public static <T> T await(Future<T> work) throws PackError {
		try {
			return work.get();
		} catch (ExecutionException e) {
			switch (e.getCause()) {
				case PackError error -> throw error;
				case RuntimeException error -> throw error;
				case Error error -> throw error;
				default -> throw new IllegalStateException(e.getCause());
			}
		} catch (InterruptedException e) {
			throw new IllegalStateException("interrupted while loading a pack", e);
		}
	}

	/** Compiles one of Lumaris's own shaders: no pack options or includes. Free the result with MemoryUtil. */
	public static ByteBuffer compileInternal(String name, String text, Stage stage) throws PackError {
		return new ShaderCompiler(null, "", "").compileSource(name, text, stage);
	}

	private ShaderCompiler(@Nullable PackSource source, String optionPreamble, String terrainHeader) {
		this.source = source;
		this.optionPreamble = optionPreamble;
		this.terrainHeader = terrainHeader;
	}

	private String injectPreamble(String path, String text, Stage stage, boolean repeated, boolean generated) throws PackError {
		int start = firstStatement(text);
		if (start == text.length()) {
			throw new PackError(path, 1, "empty shader, expected '#version 460'");
		}
		int line = 1 + (int) text.substring(0, start).chars().filter(c -> c == '\n').count();
		if (!text.startsWith("#version", start)) {
			throw new PackError(path, line, "the first statement must be '#version 460'");
		}
		int newline = text.indexOf('\n', start);
		int end = newline < 0 ? text.length() : newline;
		StringBuilder out = new StringBuilder();
		out.append(text, 0, end).append('\n');
		out.append("#define LUMARIS_").append(stage.name()).append("_SHADER\n");
		if (generated) {
			out.append("#define LUMARIS_GENERATED 1\n");
		}
		out.append(this.optionPreamble);
		if (repeated) {
			out.append("layout(push_constant) uniform LumarisRepeat { int lumaris_iteration; int lumaris_repeat; };\n");
		}
		out.append("#line ").append(line + 1).append('\n');
		out.append(text, Math.min(end + 1, text.length()), text.length());
		return out.toString();
	}

	/** Where the first thing that is not a space or a comment starts; the length of the text if there is none. */
	private static int firstStatement(String text) {
		int i = 0;
		while (i < text.length()) {
			if (text.charAt(i) <= ' ') {
				i++;
				continue;
			}
			String close = text.startsWith("//", i) ? "\n" : text.startsWith("/*", i) ? "*/" : null;
			if (close == null) {
				return i;
			}
			int closed = text.indexOf(close, i + 2);
			i = closed < 0 ? text.length() : closed + close.length();
		}
		return i;
	}

	/**
	 * A preprocessed shader without what it does not use of its preamble, which is the same for the whole pack. Left in, a constant like the
	 * dimension or the extensions for rays would make every shader a new one for the caches here and in the driver, not only those that look at it.
	 * Lumaris's own shaders look at none of the pack's constants, but may have a variable that is called like one.
	 */
	private static String trimPreamble(String path, String text) {
		boolean own = path.startsWith("<lumaris:");
		Matcher end = PREAMBLE_END.matcher(text);
		if (!end.find()) {
			return text;
		}
		Set<String> words = new HashSet<>();
		Matcher word = WORD.matcher(text).region(end.end(), text.length());
		while (word.find()) {
			words.add(word.group());
		}
		StringBuilder out = new StringBuilder(text.length());
		for (String line : text.substring(0, end.start()).split("\n")) {
			Matcher constant = PREAMBLE_CONSTANT.matcher(line);
			boolean used = constant.matches() ? !own && words.contains(constant.group(1)) : line.startsWith("#extension GL_EXT_") ? RayShaders.usedBy(words) : !line.isBlank();
			if (used) {
				out.append(line).append('\n');
			}
		}
		return out.append(text, end.start(), text.length()).toString();
	}

	/** The declarations of a shader that compiled, to say where a problem found later is. */
	Declarations declarations(String path, Stage stage) {
		return new Declarations(path, this.resolved.get(stage + path));
	}

	private ByteBuffer compileSource(String name, String text, Stage stage) throws PackError {
		byte[] spirv = cached(name, text, stage, false);
		return MemoryUtil.memAlloc(spirv.length).put(0, spirv);
	}

	private byte[] cached(String name, String text, Stage stage, boolean preprocess) throws PackError {
		CacheKey key = new CacheKey(name, stage, digest(text), this.terrainHeader, preprocess);
		CacheEntry entry;
		synchronized (CACHE) {
			entry = CACHE.get(key);
		}
		if (entry != null && unchanged(entry.includes)) {
			synchronized (CACHE) {
				entry.load = loads;
			}
			return entry.result;
		}
		Future<byte[]> started = this.ahead.remove(key);
		return started != null ? await(started) : build(key, text, preprocess || text.contains("#include") ? new Includes() : null);
	}

	/** Fills in what the cache lacks. {@code includes} is null for a text without any, the only kind for other threads than the game's. */
	private byte[] build(CacheKey key, String text, @Nullable Includes includes) throws PackError {
		ByteBuffer result = run(key.name, text, key.stage, key.preprocess, includes);
		byte[] bytes = new byte[result.remaining()];
		result.get(0, bytes);
		MemoryUtil.memFree(result);
		if (key.preprocess) {
			bytes = trimPreamble(key.name, new String(bytes, StandardCharsets.UTF_8)).getBytes(StandardCharsets.UTF_8);
		}
		synchronized (CACHE) {
			CACHE.put(key, new CacheEntry(bytes, includes == null ? Map.of() : Map.copyOf(includes.read), loads));
		}
		return bytes;
	}

	/** Preprocessed shaders are long: the cache keeps only this of them. */
	private static String digest(String text) {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

	/** The included files still have the text they had when the shader was compiled. */
	private boolean unchanged(Map<String, String> includes) {
		for (Map.Entry<String, String> include : includes.entrySet()) {
			try {
				if (!read(include.getKey()).equals(include.getValue())) {
					return false;
				}
			} catch (PackError e) {
				return false;
			}
		}
		return true;
	}

	/** Compiles to SPIR-V, or only expands macros and includes ({@code preprocess}: the result is text). */
	private ByteBuffer run(String name, String text, Stage stage, boolean preprocess, @Nullable Includes includes) throws PackError {
		long compiler = shaderc_compiler_initialize();
		long options = shaderc_compile_options_initialize();
		if (compiler == 0L || options == 0L) {
			throw new PackError(name, "cannot initialize shaderc");
		}
		ShadercIncludeResultRelease release = includes == null ? null : ShadercIncludeResultRelease.create((userData, resultPtr) -> {
			// by address: LWJGL's getters look for a terminating zero, and these strings have none (shaderc takes their lengths)
			MemoryUtil.nmemFree(MemoryUtil.memGetAddress(resultPtr + ShadercIncludeResult.SOURCE_NAME));
			MemoryUtil.nmemFree(MemoryUtil.memGetAddress(resultPtr + ShadercIncludeResult.CONTENT));
			MemoryUtil.nmemFree(resultPtr);
		});
		ShadercIncludeResolve resolve = includes == null ? null : ShadercIncludeResolve.create((userData, requestedSource, type, requestingSource, includeDepth) -> {
			String resolvedName;
			String content;
			try {
				String[] include = includes.resolve(MemoryUtil.memUTF8(requestedSource), (int) includeDepth);
				resolvedName = include[0];
				content = include[1];
			} catch (Throwable e) {
				// native code calls this: nothing may be thrown through it. An empty source name signals an error, the content is the message
				resolvedName = "";
				content = e instanceof PackError error ? error.detail() : e.toString();
			}
			ShadercIncludeResult result = ShadercIncludeResult.calloc();
			result.source_name(MemoryUtil.memUTF8(resolvedName, false));
			result.content(MemoryUtil.memUTF8(content, false));
			return result.address();
		});
		ByteBuffer sourceBuffer = MemoryUtil.memUTF8(text, false);
		ByteBuffer nameBuffer = MemoryUtil.memUTF8(name);
		ByteBuffer entryBuffer = MemoryUtil.memUTF8("main");
		long result = 0L;
		try {
			shaderc_compile_options_set_target_env(options, shaderc_target_env_vulkan, shaderc_env_version_vulkan_1_2);
			shaderc_compile_options_set_optimization_level(options, shaderc_optimization_level_performance);
			if (includes != null) {
				shaderc_compile_options_set_include_callbacks(options, resolve, release, 0L);
			}
			result = preprocess ? shaderc_compile_into_preprocessed_text(compiler, sourceBuffer, stage.kind, nameBuffer, entryBuffer, options)
				: shaderc_compile_into_spv(compiler, sourceBuffer, stage.kind, nameBuffer, entryBuffer, options);
			if (result == 0L) {
				throw new PackError(name, "shaderc returned no result");
			}
			if (shaderc_result_get_compilation_status(result) != shaderc_compilation_status_success) {
				String message = shaderc_result_get_error_message(result);
				throw firstError(name, message == null ? "unknown compile error" : message);
			}
			ByteBuffer spirv = shaderc_result_get_bytes(result);
			if (spirv == null) {
				throw new PackError(name, "shaderc produced no SPIR-V");
			}
			ByteBuffer copy = MemoryUtil.memAlloc(spirv.remaining());
			MemoryUtil.memCopy(spirv, copy);
			return copy;
		} finally {
			if (result != 0L) {
				shaderc_result_release(result);
			}
			shaderc_compile_options_release(options);
			shaderc_compiler_release(compiler);
			if (includes != null) {
				resolve.free();
				release.free();
			}
			MemoryUtil.memFree(sourceBuffer);
			MemoryUtil.memFree(nameBuffer);
			MemoryUtil.memFree(entryBuffer);
		}
	}

	/** Resolves the includes of one shader, within limits: a file that includes itself would otherwise never end. */
	private final class Includes {
		private final List<String> chain = new ArrayList<>();
		private int count;
		private long characters;
		/** After the first error nothing more is included: the compile fails anyway, and a cycle would go on at every level. */
		private @Nullable PackError error;
		private String failedRequest = "";
		/** The pack files read, with their text. */
		final Map<String, String> read = new LinkedHashMap<>();

		/** Returns the name shaderc reports errors with and the text. {@code depth} is 1 for an include in the shader itself. */
		String[] resolve(String requested, int depth) throws PackError {
			if (this.error != null) {
				// shaderc asks twice for a file it did not get (as "local", then as <system>) and shows the second answer
				throw requested.equals(this.failedRequest) ? this.error : new PackError(null, "skipped after an earlier error");
			}
			try {
				return find(requested, depth);
			} catch (PackError e) {
				this.error = e;
				this.failedRequest = requested;
				throw e;
			}
		}

		private String[] find(String requested, int depth) throws PackError {
			String name;
			String text;
			switch (requested) {
				case BUILTIN_HEADER -> {
					name = "<" + requested + ">";
					text = FRAME_HEADER;
				}
				case "lumaris_voxels.glsl" -> {
					name = "<" + requested + ">";
					text = VOXEL_HEADER;
				}
				case "lumaris_trace.glsl" -> {
					name = "<" + requested + ">";
					text = TRACE_HEADER;
				}
				case RayShaders.HEADER_NAME -> {
					name = "<" + requested + ">";
					text = RayShaders.HEADER;
				}
				case "lumaris_entities.glsl" -> {
					name = "<" + requested + ">";
					text = WORLD_ENTITIES_HEADER;
				}
				case "lumaris_particles.glsl" -> {
					name = "<" + requested + ">";
					text = WORLD_PARTICLES_HEADER;
				}
				case "lumaris_changes.glsl" -> {
					name = "<" + requested + ">";
					text = WORLD_CHANGES_HEADER;
				}
				case TERRAIN_HEADER_NAME -> {
					name = "<" + requested + ">";
					text = ShaderCompiler.this.terrainHeader;
				}
				case ENTITY_HEADER_NAME -> {
					name = "<" + requested + ">";
					text = ENTITY_HEADER;
				}
				case SHADOW_HEADER_NAME -> {
					name = "<" + requested + ">";
					text = SHADOW_HEADER;
				}
				case GAME_HEADER_NAME -> {
					name = "<" + requested + ">";
					text = GAME_HEADER;
				}
				default -> {
					if (PackParser.reservedForLumaris(requested)) {
						throw new PackError(null, "cannot include '" + requested + "': this Lumaris has no such header, and files of a pack cannot "
							+ "have names that start with 'lumaris' (if the header is new, set min_lumaris to the version that has it)");
					}
					try {
						name = PackSource.normalize(requested);
						text = ShaderCompiler.this.read(name);
						this.read.put(name, text);
					} catch (PackError e) {
						throw new PackError(null, "cannot include '" + requested + "': " + e.detail());
					}
				}
			}
			while (this.chain.size() >= Math.max(depth, 1)) {
				this.chain.removeLast();
			}
			int previous = this.chain.lastIndexOf(name);
			this.chain.add(name);
			if (depth > MAX_INCLUDE_DEPTH) {
				throw new PackError(null, previous < 0 ? "includes are nested more than " + MAX_INCLUDE_DEPTH + " deep"
					: "files include each other in a cycle: " + String.join(" -> ", this.chain.subList(previous, this.chain.size()))
						+ " (remove one of the includes, or guard the file with #ifndef / #define / #endif)");
			}
			this.count++;
			this.characters += text.length();
			if (this.count > MAX_INCLUDES || this.characters > MAX_INCLUDED_CHARACTERS) {
				throw new PackError(null, "one shader may include at most " + MAX_INCLUDES + " files and " + (MAX_INCLUDED_CHARACTERS >> 20)
					+ " MB of text in total, counting repeated includes");
			}
			return new String[] {name, text};
		}
	}

	/**
	 * Turns shaderc output ("file:line: error: ...", possibly several lines) into an error pointing at the first problem.
	 * The full message is kept as detail so the log shows every error.
	 */
	static PackError firstError(String fallbackFile, String message) {
		String trimmed = message.strip();
		for (String line : trimmed.split("\n")) {
			int colon = findLineSeparator(line);
			if (colon > 0) {
				String file = line.substring(0, colon);
				int end = line.indexOf(':', colon + 1);
				if (end > colon) {
					try {
						int lineNumber = Integer.parseInt(line.substring(colon + 1, end).trim());
						String text = line.substring(end + 1).strip();
						String rest = trimmed.equals(line.strip()) ? "" : "\n" + trimmed;
						return new PackError(file, lineNumber, text + rest);
					} catch (NumberFormatException ignored) {
						// not a file:line: prefix, keep looking
					}
				}
			}
		}
		if (trimmed.contains("Missing entry point")) {
			return new PackError(fallbackFile, "the shader has no 'void main()'");
		}
		String prefix = fallbackFile + ": ";
		return new PackError(fallbackFile, trimmed.startsWith(prefix) ? trimmed.substring(prefix.length()) : trimmed);
	}

	private static int findLineSeparator(String line) {
		// file names never contain ':' (absolute paths are rejected), so the first ':' ends the file name
		int colon = line.indexOf(':');
		if (colon <= 0 || colon + 1 >= line.length() || !Character.isDigit(line.charAt(colon + 1))) {
			return -1;
		}
		return colon;
	}

	/** Frames since each pass with {@code update} last ran, after the dynamic options at the end of the frame block. */
	static String buildAgePreamble(List<String> passes) {
		if (passes.isEmpty()) {
			return "";
		}
		StringBuilder sb = new StringBuilder("#define LUMARIS_PASS_AGES 1\nstruct LumarisAges {\n");
		for (String pass : passes) {
			sb.append("    int ").append(pass).append(";\n");
		}
		return sb.append("};\n").toString();
	}

	static String buildFeaturePreamble(Collection<String> features) {
		StringBuilder sb = new StringBuilder();
		for (String feature : features) {
			sb.append("#define LUMARIS_FEATURE_").append(feature.toUpperCase(Locale.ROOT)).append('\n');
		}
		return sb.toString();
	}

	static String buildBiomeGroupPreamble(List<PackDefinition.BiomeGroup> groups) {
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < groups.size(); i++) {
			sb.append("const int biome_").append(groups.get(i).name()).append(" = ").append(i).append(";\n");
		}
		return sb.toString();
	}

	/** The current dimension group as a constant (with one per group to compare with) and as a macro, if the pack names groups. */
	static String buildDimensionPreamble(PackDefinition pack) {
		if (pack.dimensions().isEmpty()) {
			return "";
		}
		List<String> names = new ArrayList<>(List.of(PackDefinition.DEFAULT_DIMENSION));
		pack.dimensions().forEach(group -> names.add(group.name()));
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < names.size(); i++) {
			sb.append("const int dimension_").append(names.get(i)).append(" = ").append(i).append(";\n");
		}
		sb.append("const int dimension = ").append(names.indexOf(pack.dimension())).append(";\n");
		sb.append("#define LUMARIS_DIMENSION_").append(pack.dimension().toUpperCase(Locale.ROOT)).append(" 1\n");
		return sb.toString();
	}

	/** What world_voxels carries besides the voxels, and where. */
	private static String voxelPreamble(PackDefinition.@Nullable VoxelVolume voxels) {
		if (voxels == null) {
			return "";
		}
		StringBuilder sb = new StringBuilder();
		if (voxels.colour()) {
			sb.append("#define LUMARIS_VOXEL_COLOUR 1\n");
		}
		if (voxels.shapes()) {
			sb.append("#define LUMARIS_VOXEL_SHAPE 1\n");
			sb.append("#define LUMARIS_VOXEL_SHAPE_PLANE ").append(voxels.shapePlane()).append("u\n");
			sb.append("#define LUMARIS_VOXEL_SHAPE_TABLE ").append(voxels.shapeTable()).append("u\n");
		} else if (voxels.shape() != null) {
			sb.append("#define LUMARIS_VOXEL_SHAPE_OFF 1\n");
		}
		return sb.toString();
	}

	private static String materialPreamble(PackDefinition pack) {
		if (!pack.modMaterials()) {
			return "";
		}
		StringBuilder sb = new StringBuilder("struct LumarisMaterial { int group; float emission; float reflectivity; };\n");
		for (var group : LumarisMaterials.Group.values()) {
			sb.append("const int MATERIAL_").append(group.name()).append(" = ").append(group.ordinal()).append(";\n");
		}
		materials(sb, "blockMaterial", pack.blockGroups().stream().map(PackDefinition.BlockGroup::material).toList());
		materials(sb, "entityMaterial", pack.entityGroups().stream().map(PackDefinition.EntityGroup::material).toList());
		return sb.toString();
	}

	private static void materials(StringBuilder sb, String name, List<LumarisMaterials.Material> entries) {
		sb.append("LumarisMaterial ").append(name).append("(int id) {\n");
		for (int i = 0; i < entries.size(); i++) {
			var material = entries.get(i);
			if (material != null) {
				sb.append("if (id == ").append(i + 1).append(") return LumarisMaterial(").append(material.group().ordinal()).append(", ")
					.append(material.emission()).append(", ").append(material.reflectivity()).append(");\n");
			}
		}
		sb.append("return LumarisMaterial(0, 0.0, 0.0); }\n");
	}

	static String buildBlockGroupPreamble(List<PackDefinition.BlockGroup> groups) {
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < groups.size(); i++) {
			if (groups.get(i).material() != null) {
				continue;
			}
			sb.append("const int block_").append(groups.get(i).name()).append(" = ").append(i + 1).append(";\n");
		}
		return sb.toString();
	}

	static String buildEntityGroupPreamble(List<PackDefinition.EntityGroup> groups) {
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < groups.size(); i++) {
			if (groups.get(i).material() != null) {
				continue;
			}
			sb.append("const int entity_").append(groups.get(i).name()).append(" = ").append(i + 1).append(";\n");
		}
		return sb.toString();
	}

	static String buildParticleGroupPreamble(List<PackDefinition.ParticleGroup> groups) {
		if (groups.isEmpty()) {
			return "";
		}
		StringBuilder sb = new StringBuilder("#define LUMARIS_PARTICLE_IDS ").append(groups.size() + 1).append('\n');
		for (int i = 0; i < groups.size(); i++) {
			sb.append("const int particle_").append(groups.get(i).name()).append(" = ").append(i + 1).append(";\n");
		}
		return sb.toString();
	}

	/**
	 * Dynamic options are scalar members at the end of the frame block. Other options are specialization constants,
	 * and options with {@code "preprocessor": true} also appear as macros with their configured value:
	 * a true bool as 1 (a false one is not defined), an enum as its index with a macro per value.
	 */
	static String buildOptionPreamble(List<Option> options, List<Object> values) {
		StringBuilder sb = new StringBuilder();
		StringBuilder fields = new StringBuilder();
		for (int i = 0; i < options.size(); i++) {
			Option option = options.get(i);
			if (option.dynamic()) {
				String type = switch (option.type()) {
					case BOOL -> "bool";
					case INT, ENUM -> "int";
					case FLOAT -> "float";
				};
				fields.append("    ").append(type).append(' ').append(option.id()).append(";\n");
			}
			if (option.preprocessor()) {
				String macro = option.id().toUpperCase(Locale.ROOT);
				Object value = values.get(i);
				switch (option.type()) {
					case BOOL -> {
						if (Boolean.TRUE.equals(value)) {
							sb.append("#define ").append(macro).append(" 1\n");
						}
					}
					case INT -> sb.append("#define ").append(macro).append(' ').append(value).append('\n');
					case FLOAT -> sb.append("#define ").append(macro).append(' ').append(String.format(Locale.ROOT, "%.9g", (Float) value)).append('\n');
					case ENUM -> {
						sb.append("#define ").append(macro).append(' ').append(value).append('\n');
						for (int v = 0; v < option.values().size(); v++) {
							sb.append("#define ").append(macro).append('_').append(option.values().get(v).toUpperCase(Locale.ROOT)).append(' ').append(v).append('\n');
						}
					}
				}
			}
			if (!option.dynamic()) {
				String head = "layout(constant_id = " + i + ") const ";
				switch (option.type()) {
					case BOOL -> sb.append(head).append("bool ").append(option.id()).append(" = ").append(option.defaultValue()).append(";\n");
					case INT, ENUM -> sb.append(head).append("int ").append(option.id()).append(" = ").append(option.defaultValue()).append(";\n");
					case FLOAT -> sb.append(head).append("float ").append(option.id()).append(" = ")
						.append(String.format(Locale.ROOT, "%.9g", (Float) option.defaultValue())).append(";\n");
				}
			}
			for (int v = 0; v < option.values().size(); v++) {
				sb.append("const int ").append(option.id()).append('_').append(option.values().get(v)).append(" = ").append(v).append(";\n");
			}
		}
		if (!fields.isEmpty()) {
			sb.append("#define LUMARIS_DYNAMIC_OPTIONS 1\nstruct LumarisOptions {\n").append(fields).append("};\n");
		}
		return sb.toString();
	}
}
