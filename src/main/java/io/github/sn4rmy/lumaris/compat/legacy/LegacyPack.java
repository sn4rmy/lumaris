package io.github.sn4rmy.lumaris.compat.legacy;

import io.github.sn4rmy.lumaris.pack.PackError;
import io.github.sn4rmy.lumaris.pack.PackSource;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** An OptiFine or Iris pack as it is on disk: its shader files, options and properties, before anything is translated. */
final class LegacyPack {
	private static final Pattern INCLUDE = Pattern.compile("(?m)^\\s*#\\s*include\\s+(\\S.*?)\\s*$");
	/** Chains of programs that run one after another: {@code composite}, {@code composite1} … {@code composite99}. */
	static final List<String> CHAINS = List.of("setup", "begin", "shadowcomp", "prepare", "deferred", "composite");
	private static final String OPTIFINE_WORLD = "world";

	/**
	 * The shaders of one program: paths, by the extension.
	 *
	 * @param computes the computes that run before it, in order
	 */
	record Program(String name, @Nullable String vertex, @Nullable String fragment, @Nullable String geometry, List<String> computes) {
		boolean draws() {
			return this.vertex != null && this.fragment != null;
		}
	}

	private final PackSource source;
	private final Map<String, String> texts = new HashMap<>();
	private final Map<String, SourceFile> files = new HashMap<>();
	private final PackOptions options = new PackOptions();
	private final Properties settings;
	private final Map<String, String> folders;
	private Map<String, String> changed = Map.of();

	/** What can be told without the shaders: {@link #options} is empty until {@link #readOptions}. */
	private LegacyPack(PackSource source) throws PackError {
		this.source = source;
		this.settings = Properties.plain("shaders/shaders.properties", text("shaders.properties", true));
		this.folders = folders();
	}

	static LegacyPack open(PackSource source) throws PackError {
		LegacyPack pack = new LegacyPack(source);
		pack.readOptions();
		return pack;
	}

	/** Whether there is anything in it that could run. {@link #open} finds that out too, but it reads every shader for the options. */
	static void check(PackSource source) throws PackError {
		LegacyPack pack = new LegacyPack(source);
		if (pack.folderNames().stream().noneMatch(pack::hasPrograms)) {
			throw noPrograms();
		}
	}

	private static PackError noPrograms() {
		return new PackError("shaders", "there are no shader programs in it");
	}

	private void readOptions() throws PackError {
		Set<String> seen = new LinkedHashSet<>();
		for (String folder : folderNames()) {
			for (Program program : programs(folder).values()) {
				collect(program.vertex, seen);
				collect(program.fragment, seen);
				collect(program.geometry, seen);
				for (String compute : program.computes) {
					collect(compute, seen);
				}
			}
		}
		if (seen.isEmpty()) {
			throw noPrograms();
		}
		for (String path : seen) {
			this.options.read(this.texts.get(path));
		}
		this.options.finish();
	}

	/** The file and every file it includes, whatever {@code #if} they are in: options are looked for in all of them. */
	private void collect(@Nullable String path, Set<String> seen) throws PackError {
		if (path == null || !seen.add(path)) {
			return;
		}
		ArrayDeque<String> open = new ArrayDeque<>(List.of(path));
		while (!open.isEmpty()) {
			String at = open.poll();
			Matcher include = INCLUDE.matcher(text(at, true));
			while (include.find()) {
				String name = include.group(1);
				int from = name.startsWith("\"") || name.startsWith("<") ? 1 : 0;
				int end = from == 0 ? -1 : name.indexOf(name.startsWith("\"") ? '"' : '>', 1);
				String target = resolve(end < 0 ? name.substring(from) : name.substring(from, end), at);
				if (target != null && exists(target) && seen.add(target)) {
					open.add(target);
				}
			}
		}
	}

	PackOptions options() {
		return this.options;
	}

	/** {@code shaders.properties} without looking at its conditions, as the options screen is read. */
	Properties settings() {
		return this.settings;
	}

	PackSource source() {
		return this.source;
	}

	/** Values of options by name; ones the pack does not have, or that are its default, are left out. */
	void choose(Map<String, String> values) {
		Map<String, String> next = new LinkedHashMap<>();
		values.forEach((name, value) -> {
			PackOptions.Option option = this.options.all().get(name);
			if (option != null && !option.defaultValue().equals(value) && (!option.isSwitch() || PackOptions.SWITCH_VALUES.contains(value))) {
				next.put(name, value);
			}
		});
		if (!next.equals(this.changed)) {
			this.changed = Map.copyOf(next);
			this.files.clear();
		}
	}

	String value(PackOptions.Option option) {
		return this.changed.getOrDefault(option.name(), option.defaultValue());
	}

	/** The options as macros, for the conditions in the properties files. */
	Map<String, String> optionMacros() {
		Map<String, String> out = new HashMap<>();
		for (PackOptions.Option option : this.options.all().values()) {
			String value = value(option);
			if (!option.isSwitch()) {
				out.put(option.name(), value);
			} else if (value.equals("true")) {
				out.put(option.name(), "1");
			}
		}
		return out;
	}

	/** A properties file with its conditions applied; no entries if the pack does not have it. */
	Properties properties(String name, Map<String, String> macros) throws PackError {
		Map<String, String> all = optionMacros();
		all.putAll(macros);
		return Properties.conditional("shaders/" + name, text(name, true), all);
	}

	/**
	 * Whether a program of a folder runs with the options chosen: {@code program.world0/composite1.enabled = BLOOM && !FAST}.
	 *
	 * @param properties {@code shaders.properties} with its conditions applied
	 */
	boolean enabled(Properties properties, String folder, String program, Map<String, String> macros) throws PackError {
		String own = "program." + (folder.isEmpty() ? "" : folder + "/") + program + ".enabled";
		boolean out = true;
		for (Properties.Entry entry : properties.entries()) {
			if (entry.key().equals(own) || entry.key().equals("program." + program + ".enabled")) {
				try {
					out = Expression.parse(entry.value(), name -> condition(name, macros), () -> 0.0).holds();
				} catch (Expression.Wrong e) {
					throw new PackError(properties.file(), entry.line(), entry.key() + ": " + e.getMessage());
				}
			}
		}
		return out;
	}

	/** A name in such a condition: an option, or something that is there or not. */
	private Expression condition(String name, Map<String, String> macros) {
		PackOptions.Option option = this.options.all().get(name);
		String value = option != null ? value(option) : macros.containsKey(name) ? "true" : "false";
		try {
			return new Expression.Constant(value.equals("true") ? 1.0 : value.equals("false") ? 0.0 : Double.parseDouble(value));
		} catch (NumberFormatException e) {
			return new Expression.Constant(1.0);
		}
	}

	/** The words of the pack in a language of the game ({@code en_us}), empty if it has none. */
	Map<String, String> words(String language) throws PackError {
		Map<String, String> out = new HashMap<>();
		for (String name : List.of(language, language.length() == 5 ? language.substring(0, 3) + language.substring(3).toUpperCase(java.util.Locale.ROOT) : language)) {
			if (exists("lang/" + name + ".lang")) {
				for (Properties.Entry entry : Properties.plain("shaders/lang/" + name + ".lang", text("lang/" + name + ".lang", true)).entries()) {
					out.put(entry.key(), entry.value());
				}
				break;
			}
		}
		return out;
	}

	boolean exists(String path) {
		return this.source.exists("shaders/" + path);
	}

	private String text(String path, boolean optional) throws PackError {
		String text = this.texts.get(path);
		if (text == null) {
			if (optional && !exists(path)) {
				text = "";
			} else {
				text = this.source.read("shaders/" + path);
			}
			this.texts.put(path, text);
		}
		return text;
	}

	/** The file {@code name} means in a file at {@code from}, both from the folder {@code shaders}; null if it leads out of it. */
	private static @Nullable String resolve(String name, String from) {
		String path = name.replace('\\', '/');
		String full = path.startsWith("/") ? path.substring(1) : (from.contains("/") ? from.substring(0, from.lastIndexOf('/') + 1) : "") + path;
		ArrayDeque<String> parts = new ArrayDeque<>();
		for (String part : full.split("/")) {
			if (part.equals("..")) {
				if (parts.pollLast() == null) {
					return null;
				}
			} else if (!part.isEmpty() && !part.equals(".")) {
				parts.addLast(part);
			}
		}
		return parts.isEmpty() ? null : String.join("/", parts);
	}

	private SourceFile file(String path) throws PackError {
		SourceFile file = this.files.get(path);
		if (file == null) {
			file = SourceFile.parse("shaders/" + path, this.options.apply(text(path, false), this.changed));
			this.files.put(path, file);
		}
		return file;
	}

	/** A shader after includes, options and macros. {@code path}: from the folder {@code shaders}. */
	Preprocessor.Result preprocess(String path, Map<String, String> macros) throws PackError {
		return new Preprocessor((name, from, line) -> {
			String target = resolve(name, from.substring("shaders/".length()));
			if (target == null || !exists(target)) {
				throw new PackError(from, line, "#include: there is no file '" + name + "'");
			}
			return file(target);
		}, macros).run(file(path));
	}

	/** Which folder of programs each dimension uses, "*" for all others; "" is the folder {@code shaders} itself. */
	private Map<String, String> folders() throws PackError {
		Map<String, String> out = new LinkedHashMap<>();
		if (exists("dimension.properties")) {
			for (Properties.Entry entry : Properties.plain("shaders/dimension.properties", text("dimension.properties", true)).entries()) {
				String folder = entry.after("dimension.");
				if (folder != null) {
					for (String id : entry.words()) {
						out.putIfAbsent(id.equals("*") || id.contains(":") ? id : "minecraft:" + id, folder);
					}
				}
			}
			return out;
		}
		if (hasPrograms(OPTIFINE_WORLD + "-1")) {
			out.put("minecraft:the_nether", OPTIFINE_WORLD + "-1");
		}
		if (hasPrograms(OPTIFINE_WORLD + "1")) {
			out.put("minecraft:the_end", OPTIFINE_WORLD + "1");
		}
		if (hasPrograms(OPTIFINE_WORLD + "0")) {
			out.put("minecraft:overworld", OPTIFINE_WORLD + "0");
			out.put("*", OPTIFINE_WORLD + "0");
		}
		return out;
	}

	private boolean hasPrograms(String folder) {
		return !programs(folder).isEmpty();
	}

	/** The folder of programs for a dimension, without a slash. */
	String folder(@Nullable String dimension) {
		String folder = dimension == null ? null : this.folders.get(dimension);
		return folder != null ? folder : this.folders.getOrDefault("*", "");
	}

	/** Every dimension the pack names, and the folder it uses. */
	Map<String, String> dimensions() {
		return this.folders;
	}

	private Set<String> folderNames() {
		Set<String> out = new LinkedHashSet<>(List.of(""));
		out.addAll(this.folders.values());
		return out;
	}

	/** The programs in a folder, by name. */
	Map<String, Program> programs(String folder) {
		String prefix = folder.isEmpty() ? "" : folder + "/";
		Map<String, Program> out = new LinkedHashMap<>();
		List<String> names = new ArrayList<>(ProgramNames.WORLD);
		for (String chain : CHAINS) {
			names.add(chain);
			for (int i = 1; i < 100; i++) {
				names.add(chain + i);
			}
		}
		names.add("final");
		for (String name : names) {
			List<String> computes = new ArrayList<>();
			if (!name.startsWith("gbuffers")) {
				if (exists(prefix + name + ".csh")) {
					computes.add(prefix + name + ".csh");
				}
				for (char c = 'a'; c <= 'z' && exists(prefix + name + "_" + c + ".csh"); c++) {
					computes.add(prefix + name + "_" + c + ".csh");
				}
			}
			Program program = new Program(name, stage(prefix + name + ".vsh"), stage(prefix + name + ".fsh"), stage(prefix + name + ".gsh"), computes);
			if (program.draws() || !computes.isEmpty()) {
				out.put(name, program);
			}
		}
		return out;
	}

	private @Nullable String stage(String path) {
		return exists(path) ? path : null;
	}
}
