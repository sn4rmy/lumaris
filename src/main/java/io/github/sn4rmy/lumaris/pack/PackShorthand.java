package io.github.sn4rmy.lumaris.pack;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The short forms of pack.json (docs/FORMAT.md §2.1), turned into the long ones {@link PackParser} reads: options and resources as single
 * values, shaders and pass types left out, sections in files of their own. Sections of named things become lists whose entries carry their
 * name. Every value keeps its line, so errors point at what the author wrote.
 */
final class PackShorthand {
	/** Sections that may be the path of a JSON file. */
	private static final List<String> FILE_SECTIONS = List.of("options", "profiles", "pages", "block_groups", "entity_groups", "particle_groups", "item_groups", "biome_groups");

	private final PackSource source;
	/** The file of each section that has one. */
	private final Map<String, String> files = new HashMap<>();
	private String file = PackParser.PACK_JSON;
	/** {@code "option_macros": true}: every option that is not dynamic is a macro too. */
	private boolean macros;

	PackShorthand(PackSource source) {
		this.source = source;
	}

	private interface Entry {
		Json.Value expand(Json.Str name, Json.Value value) throws PackError;
	}

	Json.Obj expand(Json.Obj root) throws PackError {
		Map<String, Json.Value> fields = new LinkedHashMap<>(root.fields());
		for (String section : FILE_SECTIONS) {
			if (fields.get(section) instanceof Json.Str path) {
				String name;
				try {
					name = PackSource.normalize(path.value());
				} catch (PackError e) {
					throw error(path, "'" + section + "': " + e.detail());
				}
				if (!name.endsWith(".json") || !this.source.exists(name)) {
					throw error(path, "'" + section + "' is an object or the path of a JSON file in the pack: "
						+ (name.endsWith(".json") ? this.source.missing(name) : "'" + name + "' does not end with .json"));
				}
				fields.put(section, Json.parse(name, this.source.read(name)));
				this.files.put(section, name);
			}
		}
		this.macros = fields.get("option_macros") instanceof Json.Bool macros && macros.value();
		expand(fields, "options", "id", (name, value) -> option(name, value) instanceof Json.Obj o ? typed(o) : value);
		expand(fields, "profiles", "id", (name, value) -> profile(value));
		expand(fields, "resources", "name", this::resource);
		expand(fields, "block_groups", "name", (name, value) -> group("blocks", value));
		expand(fields, "entity_groups", "name", (name, value) -> group("types", value));
		expand(fields, "particle_groups", "name", (name, value) -> group("particles", value));
		expand(fields, "item_groups", "name", (name, value) -> group("items", value));
		expand(fields, "biome_groups", "name", (name, value) -> group("biomes", value));
		expand(fields, "passes", "name", (name, value) -> value instanceof Json.Obj o ? pass(name.value(), o) : value);
		return new Json.Obj(fields, root.keyLines(), root.line());
	}

	/** Turns the section into an array of objects, each with its name in {@code key}, which has no line of its own: the pack did not write it. */
	private void expand(Map<String, Json.Value> fields, String section, String key, Entry entry) throws PackError {
		Json.Value value = fields.get(section);
		if (value == null) {
			return;
		}
		this.file = this.files.getOrDefault(section, PackParser.PACK_JSON);
		if (!(value instanceof Json.Obj map)) {
			throw error(value, "'" + section + "' must be an object with the name of each entry in front of it: { \"my_name\": ... }");
		}
		List<Json.Value> items = new ArrayList<>();
		for (Map.Entry<String, Json.Value> field : map.fields().entrySet()) {
			Json.Str name = new Json.Str(field.getKey(), map.keyLines().get(field.getKey()));
			if (!(entry.expand(name, field.getValue()) instanceof Json.Obj o)) {
				throw error(field.getValue(), "'" + name.value() + "' in '" + section + "' must be an object");
			}
			if (o.fields().containsKey(key)) {
				throw error(o.fields().get(key), "leave out '" + key + "': the entry is already called '" + name.value() + "'");
			}
			Map<String, Json.Value> named = new LinkedHashMap<>(o.fields());
			named.put(key, name);
			items.add(new Json.Obj(named, o.keyLines(), o.line()));
		}
		fields.put(section, new Json.Arr(items, value.line()));
	}

	/** {@code true}, {@code 1.0}, {@code [default, min, max]}, a list of names (the first is the default), or the fields of an option. */
	private Json.Value option(Json.Str id, Json.Value value) throws PackError {
		if (value instanceof Json.Bool || value instanceof Json.Num) {
			return object("default", value);
		}
		if (value instanceof Json.Arr list) {
			if (!list.items().isEmpty() && list.items().stream().allMatch(v -> v instanceof Json.Str)) {
				return object("values", value);
			}
			if (list.items().size() == 3 && list.items().stream().allMatch(v -> v instanceof Json.Num)) {
				return with(with(object("default", list.items().get(0)), "min", list.items().get(1)), "max", list.items().get(2));
			}
			throw error(value, "option '" + id.value() + "': a list is [default, min, max] for a number, or the names to choose from (the first is the default); "
				+ "for a few numbers write { \"values\": [1, 2, 4] }");
		}
		return value;
	}

	/** An option with its type, worked out from the values if it has none: a number is an int when none of them has a decimal point. */
	private Json.Obj typed(Json.Obj o) throws PackError {
		if (this.macros && !o.fields().containsKey("preprocessor") && !(o.fields().get("dynamic") instanceof Json.Bool dynamic && dynamic.value())) {
			o = with(o, "preprocessor", new Json.Bool(true, o.line()));
		}
		Json.Value values = o.fields().get("values");
		Json.Value start = o.fields().get("default");
		if (values instanceof Json.Arr list && !list.items().isEmpty() && start == null) {
			start = list.items().getFirst();
			o = with(o, "default", start);
		}
		if (o.fields().containsKey("type") || start == null) {
			return o;
		}
		String type;
		if (values instanceof Json.Arr list && !list.items().isEmpty() && list.items().stream().allMatch(v -> v instanceof Json.Num)) {
			type = list.items().stream().allMatch(v -> ((Json.Num) v).integral()) && (!(start instanceof Json.Num n) || n.integral()) ? "int" : "float";
		} else if (values != null) {
			type = "enum";
		} else if (start instanceof Json.Bool) {
			type = "bool";
		} else if (start instanceof Json.Num) {
			boolean integral = true;
			for (String field : List.of("default", "min", "max")) {
				integral &= !(o.fields().get(field) instanceof Json.Num n) || n.integral();
			}
			type = integral ? "int" : "float";
		} else {
			throw error(start, "cannot tell the type of the option from its default: use true or false, a number, or a list of 'values'");
		}
		return with(o, "type", new Json.Str(type, start.line()));
	}

	/** Option values straight in the profile, next to {@code name}, {@code description} and {@code inherits}. */
	private static Json.Value profile(Json.Value value) {
		if (!(value instanceof Json.Obj o) || o.fields().get("options") instanceof Json.Obj) {
			return value;
		}
		Json.Obj out = new Json.Obj(new LinkedHashMap<>(), new LinkedHashMap<>(), o.line());
		Json.Obj options = new Json.Obj(new LinkedHashMap<>(), new LinkedHashMap<>(), o.line());
		for (Map.Entry<String, Json.Value> field : o.fields().entrySet()) {
			Json.Obj to = List.of("name", "description", "inherits").contains(field.getKey()) ? out : options;
			to.fields().put(field.getKey(), field.getValue());
			to.keyLines().put(field.getKey(), o.keyLines().get(field.getKey()));
		}
		return options.fields().isEmpty() ? out : with(out, "options", options);
	}

	/** {@code "rgba16f"}, {@code ["rgba16f", 0.5]} with a scale, or the fields of a resource. */
	private Json.Value resource(Json.Str name, Json.Value value) throws PackError {
		if (value instanceof Json.Str) {
			return object("format", value);
		}
		if (value instanceof Json.Arr list) {
			if (list.items().size() != 2) {
				throw error(value, "resource '" + name.value() + "': a list is [format, scale]");
			}
			return with(object("format", list.items().get(0)), "scale", list.items().get(1));
		}
		return value;
	}

	private static Json.Value group(String field, Json.Value value) {
		return value instanceof Json.Obj ? value : object(field, value);
	}

	/** A pass with its type and its shaders: without paths they are {@code shaders/<name>.frag} (with .vert, if there is one) or .comp. */
	private Json.Obj pass(String name, Json.Obj o) {
		for (String key : List.of("inputs", "outputs", "storage")) {
			Json.Value entries = o.fields().get(key);
			if (entries instanceof Json.Arr list) {
				o = with(o, key, new Json.Arr(list.items().stream().map(PackShorthand::level).toList(), list.line()));
			} else if (entries instanceof Json.Obj map) {
				Map<String, Json.Value> fields = new LinkedHashMap<>();
				map.fields().forEach((alias, entry) -> fields.put(alias, level(entry)));
				o = with(o, key, new Json.Obj(fields, map.keyLines(), map.line()));
			}
		}
		String path = "shaders/" + name;
		boolean shaders = o.fields().containsKey("fragment") || o.fields().containsKey("vertex") || o.fields().containsKey("compute");
		if (!o.fields().containsKey("type")) {
			boolean compute = o.fields().containsKey("compute") || !shaders && exists(path + ".comp");
			o = with(o, "type", new Json.Str(compute ? "compute" : "fullscreen", o.line()));
		}
		if (shaders || !(o.fields().get("type") instanceof Json.Str type) || type.value().equals("upscale")) {
			return o;
		}
		if (type.value().equals("compute")) {
			return with(o, "compute", new Json.Str(path + ".comp", o.line()));
		}
		// a shadow pass can do with Lumaris's own fragment shader
		if (!type.value().equals("shadow") || exists(path + ".frag")) {
			o = with(o, "fragment", new Json.Str(path + ".frag", o.line()));
		}
		return exists(path + ".vert") ? with(o, "vertex", new Json.Str(path + ".vert", o.line())) : o;
	}

	/** "bloom[i+1]" is { "resource": "bloom", "mip": "i+1" }. */
	private static Json.Value level(Json.Value entry) {
		if (entry instanceof Json.Str s && s.value().endsWith("]")) {
			int start = s.value().indexOf('[');
			if (start > 0) {
				Json.Str resource = new Json.Str(s.value().substring(0, start), s.line());
				return with(object("resource", resource), "mip", new Json.Str(s.value().substring(start + 1, s.value().length() - 1), s.line()));
			}
		}
		return entry;
	}

	private boolean exists(String path) {
		try {
			return this.source.exists(PackSource.normalize(path));
		} catch (PackError e) {
			return false;
		}
	}

	private static Json.Obj object(String key, Json.Value value) {
		return with(new Json.Obj(Map.of(), Map.of(), value.line()), key, value);
	}

	private static Json.Obj with(Json.Obj o, String key, Json.Value value) {
		Map<String, Json.Value> fields = new LinkedHashMap<>(o.fields());
		Map<String, Integer> lines = new LinkedHashMap<>(o.keyLines());
		fields.put(key, value);
		lines.put(key, value.line());
		return new Json.Obj(fields, lines, o.line());
	}

	private PackError error(Json.Value at, String message) {
		return new PackError(this.file, at.line(), message);
	}

	interface Section<T> {
		T parse() throws PackError;
	}

	/** Parses a section; its errors name the file it is in. */
	<T> T in(String section, Section<T> parse) throws PackError {
		String at = this.files.get(section);
		try {
			return parse.parse();
		} catch (PackError e) {
			throw at != null && PackParser.PACK_JSON.equals(e.file()) ? new PackError(at, e.line(), e.detail()) : e;
		}
	}
}
