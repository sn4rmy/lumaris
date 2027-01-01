package io.github.sn4rmy.lumaris.compat.legacy;

import com.mojang.blaze3d.systems.RenderSystem;
import io.github.sn4rmy.lumaris.pack.LoadedPack;
import io.github.sn4rmy.lumaris.pack.PackDefinition;
import io.github.sn4rmy.lumaris.pack.PackDefinition.BlockGroup;
import io.github.sn4rmy.lumaris.pack.PackDefinition.DimensionGroup;
import io.github.sn4rmy.lumaris.pack.PackDefinition.EntityGroup;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Option;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Profile;
import io.github.sn4rmy.lumaris.pack.PackError;
import io.github.sn4rmy.lumaris.pack.PackParser;
import io.github.sn4rmy.lumaris.pack.PackSource;
import io.github.sn4rmy.lumaris.vk.FrameData;
import io.github.sn4rmy.lumaris.vk.MaterialMaps;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import net.minecraft.SharedConstants;

/** Packs made for OptiFine and Iris, as they are, for the runtime: the one door into this package. */
public final class OldPacks {
	/** A number of a block travels to the shaders with 1 added in 16 bits, so that 0 can say "none". */
	private static final int MOST_IDS = 65534;

	private OldPacks() {
	}

	/** Throws if there is nothing in the pack that could run. Quick, unlike {@link #describe}: the options are in all of its shaders. */
	public static void check(PackSource source) throws PackError {
		LegacyPack.check(source);
	}

	/** Options, screens and profiles, without the passes. */
	public static PackDefinition describe(PackSource source) throws PackError {
		LegacyPack pack = LegacyPack.open(source);
		return PackDefinition.settings(source.id(), source.id(), PackScreens.options(pack.settings(), pack.options()), PackScreens.profiles(pack.settings(), pack.options()),
			PackScreens.pages(pack.settings(), pack.options()));
	}

	/** The pack's words in the first of these languages of the game that has them, under the names of docs/FORMAT.md §5.2. */
	public static Map<String, String> labels(PackSource source, List<String> languages) throws PackError {
		LegacyPack pack = LegacyPack.open(source);
		Map<String, String> words = new HashMap<>();
		for (String language : languages.reversed()) {
			words.putAll(pack.words(language));
		}
		return PackScreens.labels(words, pack.options());
	}

	public static LoadedPack load(PackSource source, PackParser.Environment environment) throws PackError {
		LegacyPack pack = LegacyPack.open(source);
		List<Option> options = PackScreens.options(pack.settings(), pack.options());
		List<Profile> profiles = PackScreens.profiles(pack.settings(), pack.options());
		List<Object> values = environment.optionValues().apply(options, profiles);
		pack.choose(PackScreens.chosen(options, values));

		Map<String, String> macros = macros(pack, environment.features().contains(PackDefinition.FAR_TERRAIN));
		Set<String> off = PackScreens.switchedOff(pack.settings(), pack.options(), options, values);
		UniformLayout uniforms = new UniformLayout(FrameData.SIZE);
		FramePlan plan = new FramePlan(pack, environment.dimension(), macros, off, uniforms);
		plan.build();

		List<DimensionGroup> dimensions = dimensions(pack);
		IdMap items = IdMap.parse(pack.properties("item.properties", macros), "item.");
		// the size of its uniforms is known only when every shader is translated
		PackDefinition definition = plan.definition(source.id(), source.id(), blocks(pack, macros), entities(pack, macros), dimensions,
			PackDefinition.dimensionGroup(dimensions, environment.dimension()),
			() -> new PackDefinition.Foreign(uniforms.bytes(), new FrameValues(uniforms, plan.properties(), plan.directives, plan.tilt(), items), items.ids()));
		return new LoadedPack(definition, source.with(plan.files), plan.sources, List.of());
	}

	private static Map<String, String> macros(LegacyPack pack, boolean farLand) {
		List<String> features = new ArrayList<>();
		for (Properties.Entry entry : pack.settings().entries()) {
			if (entry.key().startsWith("iris.features.")) {
				features.addAll(entry.words());
			}
		}
		// without a game, when packs are checked, any card will do
		var device = RenderSystem.tryGetDevice();
		String card = device == null ? "NVIDIA" : device.getDeviceInfo().vendorName() + " " + device.getDeviceInfo().name();
		Map<String, String> macros = Macros.standard(version(SharedConstants.getCurrentVersion().name()), card, features, farLand);
		String maps = device == null ? null : MaterialMaps.format();
		if (maps != null) {
			// "lab-pbr/1.3": one macro for the format, one for its version
			String name = "MC_TEXTURE_FORMAT_" + maps.strip().toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9/]", "_");
			macros.put(name.split("/")[0], "");
			macros.put(name.replace('/', '_'), "");
		}
		return macros;
	}

	/** 26.4.1 is 260401. */
	static int version(String name) {
		int out = 0;
		String[] parts = name.split("[^0-9]+");
		for (int i = 0; i < 3; i++) {
			out = out * 100 + (i < parts.length && !parts[i].isEmpty() ? Math.min(99, Integer.parseInt(parts[i])) : 0);
		}
		return out;
	}

	private static List<BlockGroup> blocks(LegacyPack pack, Map<String, String> macros) throws PackError {
		List<BlockGroup> out = new ArrayList<>();
		IdMap.parse(pack.properties("block.properties", macros), "block.").ids().forEach((id, names) -> {
			if (id >= 0 && id < MOST_IDS && !names.isEmpty()) {
				out.add(new BlockGroup("block." + id, List.copyOf(names), null, id + 1));
			}
		});
		return List.copyOf(out);
	}

	private static List<EntityGroup> entities(LegacyPack pack, Map<String, String> macros) throws PackError {
		List<EntityGroup> out = new ArrayList<>();
		IdMap.parse(pack.properties("entity.properties", macros), "entity.").ids().forEach((id, names) -> {
			if (id >= 0 && id < MOST_IDS && !names.isEmpty()) {
				out.add(new EntityGroup("entity." + id, List.copyOf(names), null, id + 1));
			}
		});
		return List.copyOf(out);
	}

	/** Dimensions with a folder of their own are groups: the pack is loaded anew between them. */
	private static List<DimensionGroup> dimensions(LegacyPack pack) {
		Map<String, List<String>> byFolder = new LinkedHashMap<>();
		pack.dimensions().forEach((dimension, folder) -> {
			if (!dimension.equals("*") && !folder.equals(pack.folder(null))) {
				byFolder.computeIfAbsent(folder, key -> new ArrayList<>()).add(dimension);
			}
		});
		List<DimensionGroup> out = new ArrayList<>();
		byFolder.forEach((folder, ids) -> out.add(new DimensionGroup(folder, List.copyOf(ids))));
		return List.copyOf(out);
	}
}
