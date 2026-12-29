package io.github.sn4rmy.lumaris.compat.legacy;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** The options of an old pack: {@code #define} and some {@code const} lines of its shaders. A choice of the player rewrites the line. */
final class PackOptions {
	private static final Pattern SWITCH = Pattern.compile("^(\\s*)(//+\\s*)?#define\\s+(\\w+)\\s*(?://(.*))?$");
	private static final Pattern VALUE = Pattern.compile("^(\\s*#define\\s+(\\w+)\\s+)(-?[\\w.]+(?:[+-]\\d+)?)(\\s*//(.*))$");
	private static final Pattern CONST = Pattern.compile("^(\\s*const\\s+(int|float|bool)\\s+(\\w+)\\s*=\\s*)(-?[\\w.]+)(\\s*;\\s*(?://(.*))?)$");
	private static final Pattern ASKED = Pattern.compile("^\\s*#\\s*(?:ifdef|ifndef)\\s+(\\w+)|\\bdefined\\s*\\(?\\s*(\\w+)");
	private static final Pattern VALUES = Pattern.compile("^(.*?)\\[(.*?)](.*)$");

	/** The only constants a player may change (shaders.properties of OptiFine). */
	private static final Set<String> CONSTANTS = Set.of("shadowMapResolution", "shadowDistance", "voxelDistance", "shadowDistanceRenderMul", "entityShadowDistanceMul",
		"shadowIntervalSize", "generateShadowMipmap", "generateShadowColorMipmap", "shadowHardwareFiltering", "shadowHardwareFiltering0",
		"shadowHardwareFiltering1", "shadowtex0Mipmap", "shadowtexMipmap", "shadowtex1Mipmap", "shadowcolor0Mipmap", "shadowColor0Mipmap",
		"shadowcolor1Mipmap", "shadowColor1Mipmap", "shadowtex0Nearest", "shadowtexNearest", "shadow0MinMagNearest", "shadowtex1Nearest",
		"shadow1MinMagNearest", "shadowcolor0Nearest", "shadowColor0Nearest", "shadowColor0MinMagNearest", "shadowcolor1Nearest", "shadowColor1Nearest",
		"shadowColor1MinMagNearest", "wetnessHalflife", "drynessHalflife", "eyeBrightnessHalflife", "centerDepthHalflife", "sunPathRotation",
		"ambientOcclusionLevel", "superSamplingLevel", "noiseTextureResolution");

	/**
	 * @param values what a list option may be, "true" and "false" for a switch
	 * @param comment what stands behind the line, the tooltip if no language file has one
	 */
	record Option(String name, String defaultValue, List<String> values, @Nullable String comment) {
		boolean isSwitch() {
			return this.values.equals(SWITCH_VALUES);
		}
	}

	static final List<String> SWITCH_VALUES = List.of("true", "false");

	private final Map<String, Option> options = new LinkedHashMap<>();
	private final Set<String> ambiguous = new HashSet<>();
	private final Set<String> asked = new HashSet<>();

	Map<String, Option> all() {
		return this.options;
	}

	/** Looks for options in a shader file. {@link #finish} when all files are read. */
	void read(String text) {
		text.lines().forEach(line -> {
			if (line.contains("#")) {
				Matcher asked = ASKED.matcher(line);
				while (asked.find()) {
					this.asked.add(asked.group(1) != null ? asked.group(1) : asked.group(2));
				}
			}
			Option option = option(line);
			if (option == null) {
				return;
			}
			Option other = this.options.putIfAbsent(option.name, option);
			if (other != null && !other.defaultValue.equals(option.defaultValue)) {
				this.ambiguous.add(option.name);
			} else if (other != null && option.values.size() > other.values.size()) {
				this.options.put(option.name, option);
			}
		});
	}

	/** Include guards and the like look like switches: only what some {@code #ifdef} asks for is one. */
	void finish() {
		this.options.keySet().removeAll(this.ambiguous);
		this.options.values().removeIf(option -> option.isSwitch() && !CONSTANTS.contains(option.name) && !this.asked.contains(option.name));
	}

	private static @Nullable Option option(String line) {
		if (line.contains("#define")) {
			Matcher value = VALUE.matcher(line);
			if (value.matches()) {
				return list(value.group(2), value.group(3), value.group(5));
			}
			Matcher toggle = SWITCH.matcher(line);
			if (toggle.matches()) {
				return new Option(toggle.group(3), toggle.group(2) == null ? "true" : "false", SWITCH_VALUES, text(toggle.group(4)));
			}
		} else if (line.contains("const")) {
			Matcher constant = CONST.matcher(line);
			if (constant.matches() && CONSTANTS.contains(constant.group(3))) {
				if (constant.group(2).equals("bool")) {
					return new Option(constant.group(3), constant.group(4), SWITCH_VALUES, text(constant.group(6)));
				}
				return list(constant.group(3), constant.group(4), constant.group(6));
			}
		}
		return null;
	}

	private static @Nullable Option list(String name, String value, @Nullable String comment) {
		Matcher values = VALUES.matcher(comment != null ? comment : "");
		if (!values.matches()) {
			return null;
		}
		List<String> all = new ArrayList<>(Arrays.stream(values.group(2).strip().split("\\s+")).filter(v -> !v.isEmpty()).distinct().toList());
		if (!all.contains(value)) {
			all.add(value);
		}
		return new Option(name, value, List.copyOf(all), text(values.group(1) + values.group(3)));
	}

	private static @Nullable String text(@Nullable String comment) {
		String stripped = comment == null ? "" : comment.strip();
		return stripped.isEmpty() ? null : stripped;
	}

	/** The text with the lines of changed options rewritten. {@code changed}: only values that are not the default. */
	String apply(String text, Map<String, String> changed) {
		if (changed.isEmpty()) {
			return text;
		}
		StringBuilder out = new StringBuilder(text.length());
		for (String line : text.split("\n", -1)) {
			boolean windows = line.endsWith("\r");
			String bare = windows ? line.substring(0, line.length() - 1) : line;
			out.append(rewrite(bare, changed)).append(windows ? "\r\n" : "\n");
		}
		out.setLength(out.length() - 1);
		return out.toString();
	}

	private String rewrite(String line, Map<String, String> changed) {
		Option option = option(line);
		String value = option == null || !this.options.containsKey(option.name) ? null : changed.get(option.name);
		if (value == null) {
			return line;
		}
		if (line.contains("#define")) {
			Matcher list = VALUE.matcher(line);
			if (list.matches()) {
				return list.group(1) + value + list.group(4);
			}
			return value.equals("true") ? line.substring(line.indexOf("#define")) : "//" + line;
		}
		Matcher constant = CONST.matcher(line);
		return constant.matches() ? constant.group(1) + value + constant.group(5) : line;
	}
}
