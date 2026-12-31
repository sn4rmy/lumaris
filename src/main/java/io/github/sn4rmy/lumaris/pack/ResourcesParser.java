package io.github.sn4rmy.lumaris.pack;

import io.github.sn4rmy.lumaris.pack.PackDefinition.Buffer;
import io.github.sn4rmy.lumaris.pack.PackDefinition.FileKind;
import io.github.sn4rmy.lumaris.pack.PackDefinition.FileTexture;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Mip;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Mipmaps;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Resource;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Setting;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.jspecify.annotations.Nullable;

import static io.github.sn4rmy.lumaris.pack.Fields.*;

/** The images and buffers of a pack (docs/FORMAT.md §3), and what passes ask about them. */
final class ResourcesParser {
	private final Numbers numbers;
	private final PackSource source;
	/** By name, as pack.json lists them. */
	final Map<String, Resource> images = new LinkedHashMap<>();
	/** The pack's own, then those of the {@code world_...} fields. */
	final Map<String, Buffer> buffers = new LinkedHashMap<>();

	ResourcesParser(Json.@Nullable Value value, Numbers numbers, PackSource source) throws PackError {
		this.numbers = numbers;
		this.source = source;
		if (value == null) {
			return;
		}
		for (Json.Value item : limitedArray(value, "resources").items()) {
			resource(object(item, "resource"));
		}
	}

	private void resource(Json.Obj o) throws PackError {
		Json.Value nameValue = required(o, "name");
		String name = string(nameValue, "name");
		checkName(nameValue, name, "resource name");
		if (PackNames.reservedForLumaris(name)) {
			throw err(nameValue, "resource '" + name + "' cannot have this name: names that start with 'lumaris' are kept for Lumaris");
		}
		// the built-in resources of format version 1; one added later gives way to a pack's resource of the same name (FORMAT.md §2.2)
		if (PackDefinition.isGameResource(name) || PackDefinition.isWorldBuffer(name) || name.equals(PackDefinition.MOTION) || name.equals(PackDefinition.SHADOW_DEPTH)
			|| name.equals(PackDefinition.SHADOW_DEPTH_TRANSLUCENT) || name.equals(PackDefinition.TRANSLUCENT_DEPTH)) {
			throw err(nameValue, "'" + name + "' is a built-in resource and cannot be declared");
		}
		if (o.has("buffer")) {
			allowFields(o, "buffer", "clear");
			Setting size = this.numbers.screenSetting(o.get("buffer"), "buffer", 0, 4, PackParser.MAX_BUFFER_BYTES);
			this.buffers.put(name, new Buffer(name, size, bool(o, "clear", false), o.line()));
		} else {
			this.images.put(name, image(o, name));
		}
	}

	private Resource image(Json.Obj o, String name) throws PackError {
		allowFields(o, "format", "scale", "size", "clear", "history", "mipmaps", "file", "file_layout", "atlas");
		FileTexture file = file(o, name);
		Json.Value formatValue = file != null && file.kind() != FileKind.RAW ? o.get("format") : required(o, "format");
		TextureFormat format = TextureFormat.RGBA8;
		if (formatValue != null) {
			String formatName = string(formatValue, "format");
			format = TextureFormat.byId(formatName);
			if (format == null) {
				throw err(formatValue, "unknown format '" + formatName + "' (expected one of: " + TextureFormat.allIds() + ")");
			}
		}
		if (file != null) {
			checkFileFormat(o, name, file, format);
		}
		Setting scale = o.has("scale") ? scale(o.get("scale")) : Setting.ONE;
		List<Double> clear = clear(o.get("clear"), format);
		boolean history = bool(o, "history", false);
		Mipmaps mipmaps = mipmaps(o.get("mipmaps"), name, format, file);
		if (file != null && file.kind() == FileKind.ATLAS) {
			// as many levels as the game's atlas has, whatever the pack says
			mipmaps = Mipmaps.AUTO;
		}
		List<Setting> size = null;
		boolean shadowSize = false;
		if (o.has("size")) {
			if (o.has("scale")) {
				throw err(o.get("scale"), "resource '" + name + "': 'scale' does not go with 'size'");
			}
			if (o.get("size") instanceof Json.Arr list) {
				size = size(list, name);
			} else {
				checkShadowSize(o, name);
				shadowSize = true;
			}
		}
		if (file != null && file.kind() == FileKind.RAW && (size == null || size.stream().anyMatch(v -> v.option() != null))) {
			throw err(o, "resource '" + name + "': a raw texture file needs its size as numbers: \"size\": [width, height] or [width, height, depth]");
		}
		return new Resource(name, format, scale, size, shadowSize, clear, history, mipmaps, file, o.line());
	}

	private Setting scale(Json.Value value) throws PackError {
		if (value instanceof Json.Str) {
			return this.numbers.setting(value, "scale", 1.0, PackParser.MIN_SCALE, PackParser.MAX_SCALE, false);
		}
		double number = number(value, "scale");
		if (!(number > 0.0 && number <= PackParser.MAX_SCALE)) {
			throw err(value, "scale must be in (0, 4], got " + fmt(number));
		}
		return new Setting(number, null);
	}

	private List<Setting> size(Json.Arr list, String name) throws PackError {
		if (list.items().size() != 2 && list.items().size() != 3) {
			throw err(list, "resource '" + name + "': 'size' is [width, height] or [width, height, depth] for a 3D resource");
		}
		List<Setting> size = new ArrayList<>();
		for (Json.Value v : list.items()) {
			size.add(this.numbers.setting(v, "size", 1, 1, PackParser.MAX_FIXED_SIZE, true));
		}
		return List.copyOf(size);
	}

	/** {@code "size": "shadow"}, the only word {@code size} takes. */
	private static void checkShadowSize(Json.Obj o, String name) throws PackError {
		Json.Value value = o.get("size");
		if (!string(value, "size").equals("shadow")) {
			throw err(value, "resource '" + name + "': 'size' is [width, height], [width, height, depth] or \"shadow\" (the shadow map's resolution and cascades)");
		}
		for (String field : List.of("history", "clear", "mipmaps")) {
			if (o.has(field)) {
				throw err(o.get(field), "resource '" + name + "': '" + field + "' does not go with \"size\": \"shadow\"");
			}
		}
	}

	private static Mipmaps mipmaps(Json.@Nullable Value value, String name, TextureFormat format, @Nullable FileTexture file) throws PackError {
		if (value == null || value instanceof Json.Bool off && !off.value()) {
			return Mipmaps.NONE;
		}
		if (value instanceof Json.Bool) {
			if (format.integer()) {
				throw err(value, "resource '" + name + "': integer formats need \"mipmaps\": \"manual\" to build a mip chain");
			}
			return Mipmaps.AUTO;
		}
		if (!(value instanceof Json.Str s) || !s.value().equals("manual")) {
			throw err(value, "'mipmaps' must be true, false or 'manual'");
		}
		if (file != null) {
			throw err(value, "resource '" + name + "': a read-only texture cannot have manual mipmaps");
		}
		return Mipmaps.MANUAL;
	}

	/** {@code "file"}: a PNG or raw texels; such a resource is read-only and has no scale, history or clear. */
	private @Nullable FileTexture file(Json.Obj o, String name) throws PackError {
		if (o.has("atlas")) {
			allowFields(o, "atlas", "mipmaps");
			Json.Value value = o.get("atlas");
			String layer = string(value, "atlas");
			if (!layer.equals("normal") && !layer.equals("specular")) {
				throw err(value, "'atlas' must be 'normal' or 'specular'");
			}
			return new FileTexture(layer, FileKind.ATLAS, null);
		}
		Json.Value fileValue = o.get("file");
		Json.Value layoutValue = o.get("file_layout");
		if (fileValue == null) {
			if (layoutValue != null) {
				throw err(layoutValue, "resource '" + name + "': 'file_layout' needs 'file'");
			}
			return null;
		}
		String path;
		try {
			path = PackSource.normalize(string(fileValue, "file"));
		} catch (PackError e) {
			throw err(fileValue, "resource '" + name + "': " + e.getMessage());
		}
		if (!this.source.exists(path)) {
			throw err(fileValue, "resource '" + name + "': " + this.source.missing(path));
		}
		for (String field : List.of("scale", "history", "clear")) {
			if (o.has(field)) {
				throw err(o.get(field), "resource '" + name + "': '" + field + "' does not go with 'file' (the file is the contents)");
			}
		}
		boolean png = path.toLowerCase(Locale.ROOT).endsWith(".png");
		String layout = null;
		if (layoutValue != null) {
			layout = string(layoutValue, "file_layout");
			if (png) {
				throw err(layoutValue, "resource '" + name + "': 'file_layout' is for raw files, a PNG says its own");
			}
			if (!List.of("rgb8", "rgb16f", "rgb32f").contains(layout)) {
				throw err(layoutValue, "resource '" + name + "': 'file_layout' is rgb8, rgb16f or rgb32f (raw texels without alpha), not '" + layout + "'");
			}
		}
		if (png && o.has("size")) {
			throw err(o.get("size"), "resource '" + name + "': a PNG has its own size");
		}
		return new FileTexture(path, png ? FileKind.PNG : FileKind.RAW, layout);
	}

	private static void checkFileFormat(Json.Obj o, String name, FileTexture file, TextureFormat format) throws PackError {
		Json.Value at = o.has("format") ? o.get("format") : o;
		if (file.kind() == FileKind.PNG && format != TextureFormat.RGBA8 && format != TextureFormat.RG8 && format != TextureFormat.R8) {
			throw err(at, "resource '" + name + "': a PNG is loaded as rgba8, rg8 or r8 (its first channels), not " + format.id());
		}
		if (file.layout() != null) {
			TextureFormat expanded = switch (file.layout()) {
				case "rgb8" -> TextureFormat.RGBA8;
				case "rgb16f" -> TextureFormat.RGBA16F;
				default -> TextureFormat.RGBA32F;
			};
			if (format != expanded) {
				throw err(at, "resource '" + name + "': texels in layout " + file.layout() + " are loaded into format " + expanded.id() + ", not " + format.id());
			}
		}
	}

	/**
	 * {@code "clear"}: true (zero) or a value per channel ([r, g, b, a], missing channels 0, alpha 1 for float formats); null if absent or
	 * false. Values an integer format cannot hold are an error: the GPU would keep some of their bits.
	 */
	private static @Nullable List<Double> clear(Json.@Nullable Value value, TextureFormat format) throws PackError {
		if (value == null) {
			return null;
		}
		if (!(value instanceof Json.Arr list)) {
			return bool(value, "clear") ? List.of(0.0, 0.0, 0.0, 0.0) : null;
		}
		if (list.items().isEmpty() || list.items().size() > 4) {
			throw err(value, "'clear' is true or a list of 1 to 4 values (one per channel)");
		}
		List<Double> out = new ArrayList<>(List.of(0.0, 0.0, 0.0, format.integer() ? 0.0 : 1.0));
		for (int i = 0; i < list.items().size(); i++) {
			Json.Value item = list.items().get(i);
			double number = number(item, "clear");
			if (format.integer() && !(item instanceof Json.Num n && n.integral() && number >= format.minInteger() && number <= format.maxInteger())) {
				throw err(item, "'clear' of a resource with the format " + format.id() + " takes whole numbers from " + format.minInteger() + " to " + format.maxInteger());
			}
			out.set(i, number);
		}
		return List.copyOf(out);
	}

	boolean isShadowSized(String name) {
		Resource image = this.images.get(name);
		return image != null && image.shadowSize();
	}

	/** Whether the resource has levels a pass can choose from, or {@code write} to, and has them all in each of {@code count} iterations. */
	void checkMip(Json.Value at, String name, Mip mip, int count, boolean write) throws PackError {
		Resource image = this.images.get(name);
		if (image == null || image.mipmaps() == Mipmaps.NONE || write && image.mipmaps() != Mipmaps.MANUAL) {
			throw err(at, "'" + name + "': " + (write ? "writing a mip needs \"mipmaps\": \"manual\"" : "selecting a mip needs a resource with mipmaps"));
		}
		int max = 30;
		if (image.size() != null && image.size().stream().noneMatch(v -> v.option() != null)) {
			int largest = image.size().stream().mapToInt(v -> (int) v.value()).max().orElseThrow();
			max = 31 - Integer.numberOfLeadingZeros(largest);
		}
		if (mip.first() < 0 || mip.highest(count) > max) {
			throw err(at, "'" + name + "': mip levels must be between 0 and " + max + " on every iteration");
		}
	}

	/** What must agree between outputs that are drawn together. A "size": "shadow" resource has scale 1 too, but not the screen's size. */
	String outputSize(String name) {
		Resource image = this.images.get(name);
		if (image != null && image.size() != null) {
			return "size " + image.size().stream().map(ResourcesParser::text).toList();
		}
		if (image != null && image.shadowSize()) {
			return "the shadow map's size";
		}
		return "scale " + text(image == null ? Setting.ONE : image.scale());
	}

	private static String text(Setting setting) {
		return setting.option() != null ? setting.option() : fmt(setting.value());
	}
}
