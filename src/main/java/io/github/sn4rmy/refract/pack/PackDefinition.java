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
	/** Depth written by the shadow pass (§4.5). Not a declared resource: it exists when the pack has a shadow pass. */
	public static final String SHADOW_DEPTH = "shadow_depth";
	/** Depth of the first-person hand alone, before the game merges it into scene_depth; 0 where there is no hand. */
	public static final String HAND_DEPTH = "hand_depth";
	public static final String PREV_PREFIX = "prev:";

	/** Built-in resources the game provides: readable by every pass, never written by the pack. */
	public static boolean isGameResource(String name) {
		return name.equals(SCENE_COLOR) || name.equals(SCENE_DEPTH) || name.equals(HAND_DEPTH);
	}

	public enum OptionType { BOOL, INT, FLOAT, ENUM }

	/**
	 * A user option. {@code defaultValue} is Boolean, Integer (also the value index for enums) or Float.
	 * {@code name} and {@code description} are for the options screen; {@code name} falls back to the id.
	 */
	public record Option(String id, OptionType type, Object defaultValue, @Nullable Double min, @Nullable Double max, List<String> values,
		@Nullable String name, @Nullable String description) {
		public String displayName() {
			return this.name != null ? this.name : this.id;
		}
	}

	public record Resource(String name, TextureFormat format, float scale, boolean clear, boolean history) {}

	public enum PassType { FULLSCREEN, COMPUTE, TERRAIN, SHADOW }

	/**
	 * A named set of blocks; terrain shaders see {@code index + 1} as the block id of these blocks (0 for all others).
	 * Entries are block ids ({@code minecraft:stone}) or block tags ({@code #minecraft:leaves}).
	 */
	public record BlockGroup(String name, List<String> blocks) {}

	/**
	 * @param compare sample through a depth comparison sampler ({@code sampler2DShadow}), only for {@code shadow_depth}
	 */
	public record Input(String resource, boolean nearest, boolean compare) {
		public boolean isPrevious() {
			return this.resource.startsWith(PREV_PREFIX);
		}

		/** The resource name without the {@code prev:} prefix. */
		public String baseName() {
			return isPrevious() ? this.resource.substring(PREV_PREFIX.length()) : this.resource;
		}
	}

	/** A number in pack.json that may instead name an int or float option, whose configured value is then used. */
	public record Setting(double value, @Nullable String option) {}

	/**
	 * Shadow pass settings: map size in texels, how far from the camera (in blocks) shadows reach, and the step (in degrees) in which
	 * the light direction moves.
	 */
	public record ShadowSettings(Setting resolution, Setting distance, Setting lightStep) {}

	public record Pass(
		String name,
		PassType type,
		@Nullable String vertex,
		@Nullable String fragment,
		@Nullable String compute,
		List<Input> inputs,
		List<String> outputs,
		@Nullable ShadowSettings shadow,
		int line
	) {}

	public boolean hasTerrain() {
		return scheduled(PassType.TERRAIN) != null;
	}

	/** The scheduled pass of a type that occurs at most once (terrain, shadow), or null. */
	public @Nullable Pass scheduled(PassType type) {
		for (Pass pass : this.schedule) {
			if (pass.type == type) {
				return pass;
			}
		}
		return null;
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
