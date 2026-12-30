package io.github.sn4rmy.lumaris.shader;

import io.github.sn4rmy.lumaris.api.LumarisMaterials;
import io.github.sn4rmy.lumaris.pack.PackDefinition;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Option;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import org.jspecify.annotations.Nullable;

/** What every shader of a pack has after its {@code #version}: the pack's options, groups and dimensions as constants and macros. */
final class Preamble {
	private Preamble() {
	}

	/** {@code features}: ids of the optional GPU features that are on; {@code optionValues}: the configured value of each option. */
	static String of(PackDefinition pack, Collection<String> features, List<Object> optionValues) {
		if (pack.foreign() != null) {
			// its shaders were written for something else and bring along what they need
			return "";
		}
		return (pack.rays() != null ? RayShaders.preamble(pack.rays()) : "")
			+ features(features)
			+ options(pack.options(), optionValues)
			+ blockGroups(pack.blockGroups())
			+ entityGroups(pack.entityGroups())
			+ particleGroups(pack.particleGroups())
			+ itemGroups(pack.itemGroups())
			+ biomeGroups(pack.biomeGroups())
			+ dimensions(pack)
			+ materials(pack)
			+ (pack.reads(PackDefinition.MOTION) && pack.drawsEntities() ? "#define LUMARIS_ENTITY_MOTION 1\n" : "")
			+ (pack.upscaler() != null ? "#define LUMARIS_UPSCALING 1\n" : "")
			+ (pack.upscaler() != null && pack.upscaler().temporal ? "#define LUMARIS_TEMPORAL_UPSCALING 1\n" : "")
			+ ages(pack.agedPasses())
			+ voxels(pack.voxels());
	}

	/** Frames since each pass with {@code update} last ran, after the dynamic options at the end of the frame block. */
	private static String ages(List<String> passes) {
		if (passes.isEmpty()) {
			return "";
		}
		StringBuilder sb = new StringBuilder("#define LUMARIS_PASS_AGES 1\nstruct LumarisAges {\n");
		for (String pass : passes) {
			sb.append("    int ").append(pass).append(";\n");
		}
		return sb.append("};\n").toString();
	}

	private static String features(Collection<String> features) {
		StringBuilder sb = new StringBuilder();
		for (String feature : features) {
			sb.append("#define LUMARIS_FEATURE_").append(feature.toUpperCase(Locale.ROOT)).append('\n');
		}
		return sb.toString();
	}

	private static String biomeGroups(List<PackDefinition.BiomeGroup> groups) {
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < groups.size(); i++) {
			sb.append("const int biome_").append(groups.get(i).name()).append(" = ").append(i).append(";\n");
		}
		return sb.toString();
	}

	/** The current dimension group as a constant (with one per group to compare with) and as a macro, if the pack names groups. */
	private static String dimensions(PackDefinition pack) {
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
	private static String voxels(PackDefinition.@Nullable VoxelVolume voxels) {
		if (voxels == null) {
			return "";
		}
		StringBuilder sb = new StringBuilder();
		if (voxels.colour()) {
			sb.append("#define LUMARIS_VOXEL_COLOR 1\n");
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

	private static String materials(PackDefinition pack) {
		if (!pack.modMaterials()) {
			return "";
		}
		StringBuilder sb = new StringBuilder("struct LumarisMaterial { int group; float emission; float reflectivity; };\n");
		for (var group : LumarisMaterials.Group.values()) {
			sb.append("const int MATERIAL_").append(group.name()).append(" = ").append(group.ordinal()).append(";\n");
		}
		materialFunction(sb, "blockMaterial", pack.blockGroups().stream().map(PackDefinition.BlockGroup::material).toList());
		materialFunction(sb, "entityMaterial", pack.entityGroups().stream().map(PackDefinition.EntityGroup::material).toList());
		return sb.toString();
	}

	private static void materialFunction(StringBuilder sb, String name, List<LumarisMaterials.Material> entries) {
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

	private static String blockGroups(List<PackDefinition.BlockGroup> groups) {
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < groups.size(); i++) {
			if (groups.get(i).material() != null) {
				continue;
			}
			sb.append("const int block_").append(groups.get(i).name()).append(" = ").append(i + 1).append(";\n");
		}
		return sb.toString();
	}

	private static String entityGroups(List<PackDefinition.EntityGroup> groups) {
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < groups.size(); i++) {
			if (groups.get(i).material() != null) {
				continue;
			}
			sb.append("const int entity_").append(groups.get(i).name()).append(" = ").append(i + 1).append(";\n");
		}
		return sb.toString();
	}

	private static String particleGroups(List<PackDefinition.ParticleGroup> groups) {
		if (groups.isEmpty()) {
			return "";
		}
		StringBuilder sb = new StringBuilder("#define LUMARIS_PARTICLE_IDS ").append(groups.size() + 1).append('\n');
		for (int i = 0; i < groups.size(); i++) {
			sb.append("const int particle_").append(groups.get(i).name()).append(" = ").append(i + 1).append(";\n");
		}
		return sb.toString();
	}

	private static String itemGroups(List<PackDefinition.ItemGroup> groups) {
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < groups.size(); i++) {
			sb.append("const int item_").append(groups.get(i).name()).append(" = ").append(i + 1).append(";\n");
		}
		return sb.toString();
	}

	/**
	 * Dynamic options are scalar members at the end of the frame block. Other options are specialization constants,
	 * and options with {@code "preprocessor": true} also appear as macros with their configured value:
	 * a true bool as 1 (a false one is not defined), an enum as its index with a macro per value.
	 */
	private static String options(List<Option> options, List<Object> values) {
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
