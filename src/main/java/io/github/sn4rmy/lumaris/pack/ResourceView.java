package io.github.sn4rmy.lumaris.pack;

import io.github.sn4rmy.lumaris.shader.ShaderCompiler;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static io.github.sn4rmy.lumaris.pack.PackDefinition.*;

/** A transient final pass. Resource names are descriptor keys, never interpolated into shader code. */
public record ResourceView(String resource, Channel channel, float gain, int zoom, int slice) {
	public enum Channel {
		RGB("rgb"), R("rrr"), G("ggg"), B("bbb"), A("aaa");

		final String swizzle;

		Channel(String swizzle) {
			this.swizzle = swizzle;
		}
	}

	public static final ResourceView OFF = new ResourceView("", Channel.RGB, 1, 1, 50);
	private static final String OUTPUT = "<lumaris:preview>";
	private static final String FRAGMENT = "<lumaris:preview.frag>";

	/** What can be shown, by name; last frame's image of a resource comes right after it. */
	public static List<String> choices(PackDefinition pack) {
		Set<String> names = new HashSet<>(List.of(SCENE_COLOR, SCENE_DEPTH, HAND_DEPTH, SKY_COLOR));
		for (Pass pass : pack.schedule()) {
			if (!pass.name().equals(OUTPUT)) {
				names.addAll(pass.writes());
				pass.reads().forEach(input -> names.add(input.resource()));
			}
		}
		for (Resource image : pack.resources()) {
			if (image.file() != null || pack.unwritten().contains(image.name())) {
				names.add(image.name());
			}
			if (image.history() && names.contains(image.name())) {
				names.add(PREV_PREFIX + image.name());
			}
		}
		pack.buffers().forEach(b -> names.add(b.name()));
		return names.stream().sorted(Comparator.comparing((String name) -> name.startsWith(PREV_PREFIX) ? name.substring(PREV_PREFIX.length()) : name)
			.thenComparing(name -> name.startsWith(PREV_PREFIX))).toList();
	}

	public PackDefinition apply(PackDefinition pack, ShaderCompiler compiler) {
		if (resource.isEmpty() || !choices(pack).contains(resource)) {
			return pack;
		}
		boolean buffer = pack.buffer(resource) != null;
		Input input = new Input(resource, true, false, Wrap.CLAMP);
		Resource image = pack.resource(input.baseName());
		Pass shadow = pack.scheduled(PassType.SHADOW);
		if (shadow == null) {
			shadow = pack.disabledShadow();
		}
		boolean layered = shadow != null && shadow.shadow().layered()
			&& (image != null ? image.shadowSize() : resource.equals(SHADOW_DEPTH) || resource.equals(SHADOW_DEPTH_TRANSLUCENT));
		String prefix = image != null ? image.format().numbers().prefix : "";
		String dims = layered ? "2DArray" : image != null && image.volume() ? "3D" : "2D";
		String declaration;
		String sample;
		if (resource.equals(WORLD_VOXELS)) {
			declaration = "#include <lumaris_voxels.glsl>";
			sample = """
				ivec3 p = ivec3(vec3(st.x, depth, st.y) * vec3(worldVoxelSize()));
				WorldVoxel v = worldVoxel(worldVoxelOrigin() + p);
				vec4 value = vec4(vec3(v.blockLight, v.skyLight, v.emission) / 15.0, v.flags / 31.0);
				""";
		} else if (resource.equals(WORLD_ENTITIES)) {
			declaration = "#include <lumaris_world_entities.glsl>";
			sample = """
				int side = max(1, int(ceil(sqrt(float(worldEntityCount)))));
				ivec2 cell = ivec2(st * float(side));
				int i = cell.y * side + cell.x;
				vec4 value = vec4(0);
				if (i < worldEntityCount) {
				    WorldEntity e = worldEntities[i];
				    value = vec4((e.boundsMin + e.boundsMax) / 128.0 + 0.5, e.flags / 511.0);
				}
				""";
		} else if (buffer) {
			declaration = "layout(std430,set=3,binding=0) readonly buffer Words { uint words[]; };";
			sample = """
				int side = max(1, int(ceil(sqrt(float(words.length())))));
				ivec2 cell = ivec2(st * float(side));
				int i = cell.y * side + cell.x;
				vec4 value = i < words.length() ? unpackUnorm4x8(words[i]) : vec4(0);
				""";
		} else {
			declaration = "layout(set=1,binding=0) uniform " + prefix + "sampler" + dims + " src;";
			String coord = layered ? "vec3(st, floor(depth * float(textureSize(src, 0).z)))" : dims.equals("3D") ? "vec3(st, depth)" : "st";
			sample = "vec4 value = vec4(textureLod(src, " + coord + ", 0.0));";
		}
		String offset = resource.equals(MOTION) ? " + vec3(0.5)" : "";
		compiler.internal(FRAGMENT, """
			#version 460
			layout(location=0) in vec2 uv;
			layout(location=0) out vec4 result;
			%s
			void main() {
			    vec2 st = (uv - 0.5) / float(%d) + 0.5;
			    float depth = min(0.999999, float(%d) / 100.0);
			    %s
			    vec3 color = value.%s * %s%s;
			    result = vec4(any(isnan(color)) || any(isinf(color)) ? vec3(1,0,1) : color, 1);
			}
			""".formatted(declaration, zoom, slice, sample, channel.swizzle, Float.toString(gain), offset));
		Program program = new Program(null, null, null, null, FRAGMENT, null, Map.of());
		Pass pass = new Pass(OUTPUT, PassType.FULLSCREEN, program, null, buffer ? List.of() : List.of(input), List.of(OUTPUT),
			buffer ? List.of(new Storage(resource, false, PackDefinition.Mip.BASE)) : List.of(), null, false, null, null, null, null, Map.of(), Map.of(),
			new Names(buffer ? List.of() : List.of(resource), List.of(OUTPUT), buffer ? List.of(resource) : List.of()), Draw.TRIANGLE, null, Map.of(), 1, null, null, null);
		return pack.preview(pass, new Resource(OUTPUT, TextureFormat.RGBA8, PackDefinition.Setting.ONE, null, false, null, false, PackDefinition.Mipmaps.NONE, null, 1));
	}
}
