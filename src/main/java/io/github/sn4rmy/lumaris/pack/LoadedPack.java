package io.github.sn4rmy.lumaris.pack;

import io.github.sn4rmy.lumaris.compat.legacy.OldPacks;
import io.github.sn4rmy.lumaris.shader.ShaderCompiler;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * A pack of any format, ready for the runtime.
 *
 * @param source its files, and those that were made for it
 * @param shaders sources that are not files of the pack, by path
 * @param options the value of each option of {@code definition}
 */
public record LoadedPack(PackDefinition definition, PackSource source, Map<String, String> shaders, List<Object> options) {
	/** Whether it was made for OptiFine or Iris. */
	public static boolean isOld(PackSource source) {
		return !source.exists(PackParser.PACK_JSON) && source.isForOptiFine();
	}

	/** What the list of packs and the options screen show. No shaders are looked at more than that needs. */
	public static PackDefinition describe(PackSource source) throws PackError {
		return isOld(source) ? OldPacks.describe(source) : PackParser.parse(source);
	}

	public static LoadedPack load(PackSource source, PackParser.Environment environment) throws PackError {
		if (isOld(source)) {
			return OldPacks.load(source, environment);
		}
		List<Object> values = new ArrayList<>();
		PackDefinition definition = PackParser.parse(source, new PackParser.Environment((options, profiles) -> {
			// asked once, so that a wrong value in the config is reported once
			if (values.isEmpty()) {
				values.addAll(environment.optionValues().apply(options, profiles));
			}
			return values;
		}, environment.dimension(), environment.features(), environment.upscaler()));
		return new LoadedPack(definition, source, Map.of(), values);
	}

	public ShaderCompiler compiler(String terrainHeader, Collection<String> features) {
		ShaderCompiler compiler = new ShaderCompiler(this.source, this.definition, terrainHeader, features, this.options);
		this.shaders.forEach(compiler::internal);
		return compiler;
	}
}
