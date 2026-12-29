package io.github.sn4rmy.lumaris.compat.legacy;

import io.github.sn4rmy.lumaris.pack.TextureFormat;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** The settings an old pack hides in its shaders: constants with certain names, in the code or in comments, and lists of render targets. */
final class Directives {
	/** Names of the first buffers from before they had numbers. */
	private static final List<String> OLD_NAMES = List.of("gcolor", "gdepth", "gnormal", "composite", "gaux1", "gaux2", "gaux3", "gaux4");
	private static final Pattern CONSTANT = Pattern.compile("(?m)^[\\s*]*const\\s+(?:int|float|bool|vec[234]|ivec[23])\\s+(\\w+)\\s*=\\s*([^;]+);");
	private static final Pattern TARGETS = Pattern.compile("DRAWBUFFERS\\s*:\\s*(\\d+)|RENDERTARGETS\\s*:\\s*([\\d,\\s]+)");
	private static final Pattern BUFFER = Pattern.compile("colortex(\\d{1,2})");
	private static final Pattern SHADOW_COLOR = Pattern.compile("shadow[cC]olor(\\d?)");
	private static final Pattern NUMBER = Pattern.compile("-?(?:\\d+\\.?\\d*|\\.\\d+)(?:[eE][+-]?\\d+)?");

	private final Map<String, String> values = new HashMap<>();

	void read(ShaderText shader) {
		this.values.putAll(shader.constants);
		for (String comment : shader.source.comments()) {
			Matcher constant = CONSTANT.matcher(comment);
			while (constant.find()) {
				this.values.put(constant.group(1), constant.group(2).strip());
			}
		}
	}

	/** The number of a colour buffer by any of its names, -1 if it is none. */
	static int buffer(String name) {
		int old = OLD_NAMES.indexOf(name);
		if (old >= 0) {
			return old;
		}
		Matcher numbered = BUFFER.matcher(name);
		return numbered.matches() && Integer.parseInt(numbered.group(1)) < FramePlan.BUFFERS ? Integer.parseInt(numbered.group(1)) : -1;
	}

	/** The same for the colours of the shadow map: {@code shadowcolor} is the first one. */
	static int shadowColor(String name) {
		Matcher numbered = SHADOW_COLOR.matcher(name);
		return !numbered.matches() ? -1 : numbered.group(1).isEmpty() ? 0 : Integer.parseInt(numbered.group(1));
	}

	/** All names of a buffer. */
	private static List<String> names(int buffer, boolean shadow) {
		if (shadow) {
			return buffer == 0 ? List.of("shadowcolor0", "shadowColor0", "shadowcolor") : List.of("shadowcolor" + buffer, "shadowColor" + buffer);
		}
		return buffer < OLD_NAMES.size() ? List.of("colortex" + buffer, OLD_NAMES.get(buffer)) : List.of("colortex" + buffer);
	}

	private @Nullable String value(int buffer, boolean shadow, String setting) {
		for (String name : names(buffer, shadow)) {
			String value = this.values.get(name + setting);
			if (value != null) {
				return value;
			}
		}
		return null;
	}

	@Nullable String format(int buffer, boolean shadow) {
		return value(buffer, shadow, "Format");
	}

	boolean clears(int buffer, boolean shadow) {
		return !"false".equals(value(buffer, shadow, "Clear"));
	}

	@Nullable List<Double> clearColor(int buffer, boolean shadow) {
		String value = value(buffer, shadow, "ClearColor");
		if (value == null) {
			return null;
		}
		List<Double> out = numbers(value.substring(value.indexOf('(') + 1));
		if (out.isEmpty()) {
			return null;
		}
		while (out.size() < 4) {
			out.add(out.getLast());
		}
		return List.copyOf(out.subList(0, 4));
	}

	/** Whether a program wants the smaller levels of a buffer. */
	static boolean mipmaps(ShaderText shader, int buffer) {
		Directives own = new Directives();
		own.read(shader);
		return "true".equals(own.value(buffer, false, "MipmapEnabled"));
	}

	boolean on(String... names) {
		for (String name : names) {
			if ("true".equals(this.values.get(name))) {
				return true;
			}
		}
		return false;
	}

	double number(String name, double otherwise) {
		String value = this.values.get(name);
		if (value == null) {
			return otherwise;
		}
		try {
			return Expression.parse(value.replaceAll("(?<=[\\d.])[fFuU]\\b", ""), other -> this.values.containsKey(other) && !other.equals(name)
				? new Expression.Constant(number(other, 0.0)) : null, () -> 0.0).at(0);
		} catch (Expression.Wrong e) {
			return otherwise;
		}
	}

	/** The parts of a vector constant of a compute shader, null if it does not have it. */
	static double @Nullable [] vector(ShaderText shader, String name, int size) {
		String value = shader.constants.get(name);
		if (value == null) {
			return null;
		}
		try {
			Expression all = Expression.parse(value.replaceAll("\\b[iu]vec", "vec").replaceAll("(?<=[\\d.])[fFuU]\\b", ""), other -> null, () -> 0.0);
			double[] out = new double[size];
			for (int i = 0; i < size; i++) {
				out[i] = all.at(i);
			}
			return out;
		} catch (Expression.Wrong e) {
			return null;
		}
	}

	private static List<Double> numbers(String text) {
		List<Double> out = new ArrayList<>();
		Matcher number = NUMBER.matcher(text);
		while (number.find()) {
			out.add(Double.parseDouble(number.group()));
		}
		return out;
	}

	/** Which buffer each output of a fragment shader goes to; null if it does not say. The last list counts. */
	static int @Nullable [] targets(ShaderText fragment) {
		int[] out = null;
		for (String comment : fragment.source.comments()) {
			Matcher list = TARGETS.matcher(comment);
			while (list.find()) {
				out = list.group(1) != null ? list.group(1).chars().map(c -> c - '0').toArray()
					: java.util.Arrays.stream(list.group(2).split("[,\\s]+")).filter(part -> !part.isEmpty()).mapToInt(Integer::parseInt).toArray();
			}
		}
		return out;
	}

	/** The format of the runtime for one of OpenGL. Three channels become four, the fourth is set by whoever writes. */
	static TextureFormat texture(String name) {
		return switch (name.toUpperCase(Locale.ROOT)) {
			case "R8" -> TextureFormat.R8;
			case "RG8" -> TextureFormat.RG8;
			case "R16" -> TextureFormat.R16;
			case "RG16" -> TextureFormat.RG16;
			case "RGBA16", "RGB16", "RGB12", "RGBA12" -> TextureFormat.RGBA16;
			case "RGB10_A2", "RGB10" -> TextureFormat.RGB10A2;
			case "R16F", "R8_SNORM" -> TextureFormat.R16F;
			case "RG16F", "RG8_SNORM" -> TextureFormat.RG16F;
			case "RGBA16F", "RGB16F", "RGB9_E5", "RGB8_SNORM", "RGBA8_SNORM" -> TextureFormat.RGBA16F;
			case "R32F", "R16_SNORM" -> TextureFormat.R32F;
			case "RG32F", "RG16_SNORM" -> TextureFormat.RG32F;
			case "RGBA32F", "RGB32F", "RGB16_SNORM", "RGBA16_SNORM" -> TextureFormat.RGBA32F;
			case "R11F_G11F_B10F" -> TextureFormat.R11G11B10F;
			case "R8UI" -> TextureFormat.R8UI;
			case "R16UI" -> TextureFormat.R16UI;
			case "R32UI" -> TextureFormat.R32UI;
			case "RG32UI" -> TextureFormat.RG32UI;
			case "RG8UI", "RGB8UI", "RGBA8UI" -> TextureFormat.RGBA8UI;
			case "RG16UI", "RGB16UI", "RGBA16UI", "RGB10_A2UI" -> TextureFormat.RGBA16UI;
			case "RGB32UI", "RGBA32UI" -> TextureFormat.RGBA32UI;
			case "R8I", "R16I", "R32I" -> TextureFormat.R32I;
			case "RG8I", "RG16I", "RG32I", "RGB8I", "RGB16I", "RGB32I", "RGBA8I", "RGBA16I", "RGBA32I" -> TextureFormat.RGBA32I;
			default -> TextureFormat.RGBA8;
		};
	}

	/** Whether a format of OpenGL has no alpha, which reads as 1 then, though the texture that stands in for it has one. */
	static boolean opaque(@Nullable String name) {
		return name != null && name.toUpperCase(Locale.ROOT).matches("RGB(\\d.*)?|R3_G3_B2") && !name.toUpperCase(Locale.ROOT).contains("_A");
	}
}
