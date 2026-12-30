package io.github.sn4rmy.lumaris.compat.legacy;

import io.github.sn4rmy.lumaris.pack.PackDefinition;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Option;
import io.github.sn4rmy.lumaris.pack.PackDefinition.OptionType;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Page;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Profile;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The options, screens and profiles of an old pack as those of a native one. */
final class PackScreens {
	/** How {@code [NAME]} of a profile switches a program off. */
	private static final String NO_PROGRAM = "!program.";

	private PackScreens() {
	}

	static List<Option> options(Properties settings, PackOptions options) {
		Set<String> sliders = new HashSet<>();
		settings.entries().stream().filter(entry -> entry.key().equals("sliders")).forEach(entry -> sliders.addAll(entry.words()));
		List<Option> out = new ArrayList<>();
		for (PackOptions.Option option : options.all().values()) {
			boolean isSwitch = option.isSwitch();
			Object value = isSwitch ? (Object) option.defaultValue().equals("true") : (Object) option.values().indexOf(option.defaultValue());
			out.add(new Option(option.name(), isSwitch ? OptionType.BOOL : OptionType.ENUM, value, null, null, isSwitch ? List.of() : option.values(), List.of(),
				null, option.comment(), false, false, null, sliders.contains(option.name())));
		}
		return out;
	}

	/** What a value of the settings screen is called in the shaders. */
	static Map<String, String> chosen(List<Option> options, List<Object> values) {
		Map<String, String> out = new LinkedHashMap<>();
		for (int i = 0; i < options.size(); i++) {
			Option option = options.get(i);
			out.put(option.id(), option.type() == OptionType.BOOL ? values.get(i).toString() : option.values().get((Integer) values.get(i)));
		}
		return out;
	}

	static List<Page> pages(Properties settings, PackOptions options) {
		Map<String, String> screens = new LinkedHashMap<>();
		for (Properties.Entry entry : settings.entries()) {
			String name = entry.key().equals("screen") ? "" : entry.after("screen.");
			if (name != null && !name.equals("columns") && !name.endsWith(".columns")) {
				screens.put(name, entry.value());
			}
		}
		if (!screens.containsKey("")) {
			return List.of(new Page(PackDefinition.MAIN_PAGE, null, null, List.copyOf(options.all().keySet())));
		}
		Set<String> shown = new HashSet<>();
		screens.values().forEach(value -> shown.addAll(List.of(value.split("\\s+"))));
		List<Page> out = new ArrayList<>();
		// only the screens a player can get to
		List<String> open = new ArrayList<>(List.of(""));
		for (int i = 0; i < open.size(); i++) {
			Set<String> entries = new LinkedHashSet<>();
			for (String word : screens.get(open.get(i)).split("\\s+")) {
				if (word.equals("*")) {
					options.all().keySet().stream().filter(name -> !shown.contains(name)).forEach(entries::add);
				} else if (options.all().containsKey(word)) {
					entries.add(word);
				} else if (word.startsWith("[") && word.endsWith("]") && screens.containsKey(word.substring(1, word.length() - 1)) && word.length() > 2) {
					String linked = word.substring(1, word.length() - 1);
					entries.add("[" + pageId(linked) + "]");
					if (!open.contains(linked)) {
						open.add(linked);
					}
				}
			}
			out.add(new Page(pageId(open.get(i)), open.get(i).isEmpty() ? null : open.get(i), null, List.copyOf(entries)));
		}
		return out;
	}

	private static String pageId(String screen) {
		return screen.isEmpty() ? PackDefinition.MAIN_PAGE : screen.equals(PackDefinition.MAIN_PAGE) ? "_" + screen : screen;
	}

	static List<Profile> profiles(Properties settings, PackOptions options) {
		Map<String, String> texts = texts(settings);
		Map<String, Map<String, Object>> all = new LinkedHashMap<>();
		Set<String> named = new HashSet<>();
		for (String name : texts.keySet()) {
			Map<String, Object> values = new HashMap<>();
			read(name, texts, options, values, new HashSet<>(), new HashSet<>());
			all.put(name, values);
			values.keySet().forEach(named::add);
		}
		// what one of them leaves out is the default in it
		Map<String, Object> defaults = new HashMap<>();
		for (Option option : options(settings, options)) {
			if (named.contains(option.id())) {
				defaults.put(option.id(), option.defaultValue());
			}
		}
		List<Profile> out = new ArrayList<>();
		all.forEach((name, values) -> {
			defaults.forEach(values::putIfAbsent);
			out.add(new Profile(name, name, null, Map.copyOf(values)));
		});
		return out;
	}

	/** The programs that the profile with exactly these values switches off; none if the player has values of their own. */
	static Set<String> switchedOff(Properties settings, PackOptions options, List<Option> shown, List<Object> values) {
		for (Profile profile : profiles(settings, options)) {
			boolean same = true;
			for (int i = 0; i < shown.size(); i++) {
				Object wanted = profile.values().get(shown.get(i).id());
				same &= wanted == null || wanted.equals(values.get(i));
			}
			if (same) {
				return switchedOff(settings, options, profile.id());
			}
		}
		return Set.of();
	}

	/** The programs a profile switches off. */
	static Set<String> switchedOff(Properties settings, PackOptions options, String profile) {
		Set<String> programs = new HashSet<>();
		read(profile, texts(settings), options, new HashMap<>(), programs, new HashSet<>());
		return programs;
	}

	private static Map<String, String> texts(Properties settings) {
		Map<String, String> out = new LinkedHashMap<>();
		for (Properties.Entry entry : settings.entries()) {
			String name = entry.after("profile.");
			if (name != null && !name.equals("comment")) {
				out.put(name, entry.value());
			}
		}
		return out;
	}

	private static void read(String name, Map<String, String> texts, PackOptions options, Map<String, Object> values, Set<String> programs, Set<String> open) {
		if (!texts.containsKey(name) || !open.add(name)) {
			return;
		}
		for (String word : texts.get(name).split("\\s+")) {
			if (word.startsWith("profile.")) {
				read(word.substring("profile.".length()), texts, options, values, programs, open);
				continue;
			}
			if (word.startsWith(NO_PROGRAM)) {
				programs.add(word.substring(NO_PROGRAM.length()));
				continue;
			}
			int end = word.indexOf('=') >= 0 ? word.indexOf('=') : word.indexOf(':');
			String option = end >= 0 ? word.substring(0, end) : word.startsWith("!") ? word.substring(1) : word;
			String value = end >= 0 ? word.substring(end + 1) : word.startsWith("!") ? "false" : "true";
			PackOptions.Option known = options.all().get(option);
			if (known == null) {
				continue;
			}
			if (known.isSwitch()) {
				values.put(option, value.equals("true"));
			} else if (known.values().contains(value)) {
				values.put(option, known.values().indexOf(value));
			}
		}
		open.remove(name);
	}

	/** The words of a language file under the names a native pack gives them (docs/FORMAT.md §5.2). */
	static Map<String, String> labels(Map<String, String> words, PackOptions options) {
		Map<String, String> out = new HashMap<>();
		words.forEach((key, text) -> {
			boolean comment = key.endsWith(".comment");
			String name = comment ? key.substring(0, key.length() - ".comment".length()) + ".description" : key;
			if (key.startsWith("option.") || key.startsWith("profile.") && !key.equals("profile.comment") || key.startsWith("value.")) {
				out.put(name, text);
			} else if (key.startsWith("screen.")) {
				String screen = name.substring("screen.".length(), comment ? name.length() - ".description".length() : name.length());
				out.put("page." + pageId(screen) + (comment ? ".description" : ""), text);
			}
		});
		for (PackOptions.Option option : options.all().values()) {
			String before = words.getOrDefault("prefix." + option.name(), "");
			String after = words.getOrDefault("suffix." + option.name(), "");
			if (!option.isSwitch() && !(before + after).isEmpty()) {
				for (String value : option.values()) {
					String key = "value." + option.name() + "." + value;
					out.put(key, before + words.getOrDefault(key, value) + after);
				}
			}
		}
		return out;
	}
}
