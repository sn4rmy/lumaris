package io.github.sn4rmy.refract.pack;

import java.util.List;
import org.jspecify.annotations.Nullable;

/** A validated pack.json (format version 0). */
public record PackDefinition(
	String id,
	String name,
	String description,
	List<Option> options,
	List<Resource> resources,
	List<Pass> passes,
	@Nullable String finalResource
) {
	public static final String SCENE_COLOR = "scene_color";
	public static final String SCENE_DEPTH = "scene_depth";
	public static final String PREV_PREFIX = "prev:";

	public enum OptionType { BOOL, INT, FLOAT, ENUM }

	/**
	 * A user option. {@code defaultValue} is Boolean, Integer (also the value index for enums) or Float.
	 */
	public record Option(String id, OptionType type, Object defaultValue, @Nullable Double min, @Nullable Double max, List<String> values) {}

	public record Resource(String name, TextureFormat format, float scale, boolean clear, boolean history) {}

	public enum PassType { FULLSCREEN, COMPUTE }

	public record Input(String resource, boolean nearest) {
		public boolean isPrevious() {
			return this.resource.startsWith(PREV_PREFIX);
		}

		/** The resource name without the {@code prev:} prefix. */
		public String baseName() {
			return isPrevious() ? this.resource.substring(PREV_PREFIX.length()) : this.resource;
		}
	}

	public record Pass(
		String name,
		PassType type,
		@Nullable String vertex,
		@Nullable String fragment,
		@Nullable String compute,
		List<Input> inputs,
		List<String> outputs
	) {}

	public @Nullable Resource resource(String name) {
		for (Resource resource : this.resources) {
			if (resource.name.equals(name)) {
				return resource;
			}
		}
		return null;
	}
}
