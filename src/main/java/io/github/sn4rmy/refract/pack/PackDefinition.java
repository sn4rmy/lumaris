package io.github.sn4rmy.refract.pack;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * A validated pack.json (format version 0).
 *
 * @param passes passes as listed in pack.json
 * @param schedule the passes that run, in execution order (see {@link RenderGraph})
 * @param unusedPasses passes that contribute nothing to the image and are skipped
 * @param jitter jitter mode: {@code null} for off, {@code ""} for always, otherwise the id of the bool option that enables it
 */
public record PackDefinition(
	String id,
	String name,
	String description,
	List<Option> options,
	List<Resource> resources,
	List<Pass> passes,
	List<Pass> schedule,
	List<Pass> unusedPasses,
	@Nullable String finalResource,
	@Nullable String jitter,
	List<BlockGroup> blockGroups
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

	public enum PassType { FULLSCREEN, COMPUTE, TERRAIN }

	/**
	 * A named set of blocks; terrain shaders see {@code index + 1} as the block id of these blocks (0 for all others).
	 * Entries are block ids ({@code minecraft:stone}) or block tags ({@code #minecraft:leaves}).
	 */
	public record BlockGroup(String name, List<String> blocks) {}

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
		List<String> outputs,
		int line
	) {}

	public boolean hasTerrain() {
		for (Pass pass : this.schedule) {
			if (pass.type == PassType.TERRAIN) {
				return true;
			}
		}
		return false;
	}

	public @Nullable Option option(String id) {
		for (Option option : this.options) {
			if (option.id.equals(id)) {
				return option;
			}
		}
		return null;
	}

	public @Nullable Resource resource(String name) {
		for (Resource resource : this.resources) {
			if (resource.name.equals(name)) {
				return resource;
			}
		}
		return null;
	}
}
