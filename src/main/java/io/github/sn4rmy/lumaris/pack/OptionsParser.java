package io.github.sn4rmy.lumaris.pack;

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
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;

import static io.github.sn4rmy.lumaris.pack.Fields.*;

/** The options of a pack, their profiles and the pages of the options screen (docs/FORMAT.md §5). */
final class OptionsParser {
	private OptionsParser() {
	}

	static Map<String, Option> byId(List<Option> options) {
		Map<String, Option> byId = new HashMap<>();
		options.forEach(option -> byId.put(option.id(), option));
		return byId;
	}

	static List<Option> options(Json.@Nullable Value value, PackNames names) throws PackError {
		List<Option> options = new ArrayList<>();
		if (value == null) {
			return options;
		}
		Map<String, Json.Value> needs = new HashMap<>();
		for (Json.Value item : limitedArray(value, "options").items()) {
			Json.Obj o = object(item, "option");
			Option option = option(o, names);
			options.add(option);
			if (o.has("needs")) {
				needs.put(option.id(), o.get("needs"));
			}
		}
		// they may name options further down
		for (int i = 0; i < options.size(); i++) {
			Json.Value condition = needs.get(options.get(i).id());
			if (condition != null) {
				options.set(i, options.get(i).withNeeds(Conditions.needs(condition, options.get(i).id(), options)));
			}
		}
		return options;
	}

	private static Option option(Json.Obj o, PackNames names) throws PackError {
		allowFields(o, "type", "default", "min", "max", "values", "name", "description", "preprocessor", "dynamic", "needs");
		boolean preprocessor = bool(o, "preprocessor", false);
		boolean dynamic = bool(o, "dynamic", false);
		if (dynamic && preprocessor) {
			throw err(o, "a dynamic option cannot also be a preprocessor macro");
		}
		String displayName = text(o, "name");
		String description = text(o, "description");
		Json.Value idValue = required(o, "id");
		String id = string(idValue, "id");
		checkName(idValue, id, "option id");
		names.declare(idValue, id, "option '" + id + "'");
		// without a default there is no type either, unless the pack gives one
		Json.Value def = required(o, "default");
		Json.Value typeValue = required(o, "type");
		String typeName = string(typeValue, "type");
		Double min = o.has("min") ? number(o.get("min"), "min") : null;
		Double max = o.has("max") ? number(o.get("max"), "max") : null;
		if (min != null && max != null && min > max) {
			throw err(o, "option '" + id + "': min is greater than max");
		}
		OptionType type = switch (typeName) {
			case "bool" -> OptionType.BOOL;
			case "int" -> OptionType.INT;
			case "float" -> OptionType.FLOAT;
			case "enum" -> OptionType.ENUM;
			default -> throw err(typeValue, "unknown option type '" + typeName + "' (expected bool, int, float or enum)");
		};
		Object start;
		List<String> values = List.of();
		List<Double> steps = List.of();
		if (type == OptionType.INT || type == OptionType.FLOAT) {
			steps = steps(o, id, type);
			start = startNumber(def, id, type, min, max, steps);
		} else if (min != null || max != null) {
			throw err(o, "option '" + id + "': min/max are only allowed for int and float options");
		} else if (type == OptionType.ENUM) {
			values = values(o, id, names);
			String word = string(def, "default");
			start = values.indexOf(word);
			if (!values.contains(word)) {
				throw err(def, "option '" + id + "': default '" + word + "' is not one of " + values);
			}
		} else {
			if (o.has("values")) {
				throw err(o, "option '" + id + "': 'values' is only allowed for enum and number options");
			}
			if (!(def instanceof Json.Bool b)) {
				throw err(def, "option '" + id + "': default must be true or false");
			}
			start = b.value();
		}
		return new Option(id, type, start, min, max, values, steps, displayName, description, preprocessor, dynamic, null, false);
	}

	private static List<String> values(Json.Obj o, String id, PackNames names) throws PackError {
		Json.Value valuesValue = o.get("values");
		if (valuesValue == null) {
			throw err(o, "option '" + id + "': enum options need 'values'");
		}
		List<String> values = new ArrayList<>();
		for (Json.Value v : limitedArray(valuesValue, "values").items()) {
			String s = string(v, "value");
			checkName(v, s, "enum value");
			if (values.contains(s)) {
				throw err(v, "option '" + id + "': duplicate value '" + s + "'");
			}
			names.declare(v, id + "_" + s, "value '" + s + "' of option '" + id + "'");
			values.add(s);
		}
		if (values.isEmpty()) {
			throw err(valuesValue, "option '" + id + "': 'values' is empty");
		}
		return List.copyOf(values);
	}

	/** The numbers in 'values' of an int or float option: the only values it takes, cycled through on the options screen. */
	private static List<Double> steps(Json.Obj o, String id, OptionType type) throws PackError {
		Json.Value valuesValue = o.get("values");
		if (valuesValue == null) {
			return List.of();
		}
		if (o.has("min") || o.has("max")) {
			throw err(o, "option '" + id + "': 'values' lists every value it can take, leave out min and max");
		}
		List<Double> steps = new ArrayList<>();
		for (Json.Value v : limitedArray(valuesValue, "values").items()) {
			double step = type == OptionType.INT ? integer(v, "value") : (float) number(v, "value");
			if (steps.contains(step)) {
				throw err(v, "option '" + id + "': duplicate value " + fmt(step));
			}
			steps.add(step);
		}
		if (steps.isEmpty()) {
			throw err(valuesValue, "option '" + id + "': 'values' is empty");
		}
		return List.copyOf(steps);
	}

	/** The default of an int or float option, an Integer or a Float. */
	private static Object startNumber(Json.Value def, String id, OptionType type, @Nullable Double min, @Nullable Double max, List<Double> steps) throws PackError {
		double value = type == OptionType.INT ? integer(def, "default") : number(def, "default");
		if (min != null && value < min || max != null && value > max) {
			throw err(def, "option '" + id + "': default " + fmt(value) + " is " + (min != null && value < min ? "less than min " + fmt(min) : "more than max " + fmt(max))
				+ " (as a list: [default, min, max])");
		}
		// an int fits into a double, a float has fewer digits than the number in the file
		double step = type == OptionType.INT ? value : (float) value;
		if (!steps.isEmpty() && !steps.contains(step)) {
			throw err(def, "option '" + id + "': " + fmt(step) + " is not one of its values " + steps.stream().map(Fields::fmt).toList());
		}
		if (type == OptionType.INT) {
			return (int) value;
		}
		return (float) value;
	}

	static List<Profile> profiles(Json.@Nullable Value value, List<Option> options) throws PackError {
		List<Profile> profiles = new ArrayList<>();
		if (value == null) {
			return profiles;
		}
		Map<String, Option> byId = byId(options);
		// what each profile sets itself or through 'inherits', in the listed order
		Map<String, Map<String, Object>> set = new LinkedHashMap<>();
		Set<String> named = new HashSet<>();
		List<Json.Obj> items = new ArrayList<>();
		for (Json.Value item : limitedArray(value, "profiles").items()) {
			Json.Obj o = object(item, "profile");
			allowFields(o, "name", "description", "inherits", "options");
			Json.Value idValue = required(o, "id");
			String id = string(idValue, "id");
			checkName(idValue, id, "profile id");
			Map<String, Object> values = new HashMap<>();
			Json.Value inherits = o.get("inherits");
			if (inherits != null) {
				Map<String, Object> parent = set.get(string(inherits, "inherits"));
				if (parent == null) {
					throw err(inherits, "profile '" + id + "': 'inherits' must be the id of a profile listed before it, '" + string(inherits, "inherits") + "' is not");
				}
				values.putAll(parent);
			}
			Json.Value own = o.get("options");
			if (own != null) {
				for (Map.Entry<String, Json.Value> entry : object(own, "options").fields().entrySet()) {
					Option option = byId.get(entry.getKey());
					if (option == null) {
						throw err(entry.getValue(), "profile '" + id + "': there is no option '" + entry.getKey() + "'");
					}
					values.put(option.id(), profileValue(id, option, entry.getValue()));
				}
			}
			set.put(id, values);
			named.addAll(values.keySet());
			items.add(o);
		}
		if (named.isEmpty() && !set.isEmpty()) {
			throw err(value, "no profile sets an option");
		}
		// every profile covers the same options, so at most one of them matches the current values
		Map<Map<String, Object>, String> seen = new HashMap<>();
		int index = 0;
		for (Map.Entry<String, Map<String, Object>> entry : set.entrySet()) {
			Json.Obj o = items.get(index++);
			Map<String, Object> values = entry.getValue();
			named.forEach(id -> values.putIfAbsent(id, byId.get(id).defaultValue()));
			String same = seen.putIfAbsent(values, entry.getKey());
			if (same != null) {
				throw err(o, "profiles '" + same + "' and '" + entry.getKey() + "' set the same values");
			}
			profiles.add(new Profile(entry.getKey(), text(o, "name"), text(o, "description"), Map.copyOf(values)));
		}
		return profiles;
	}

	private static Object profileValue(String profile, Option option, Json.Value value) throws PackError {
		String what = "profile '" + profile + "': '" + option.id() + "'";
		if (option.type() == OptionType.BOOL) {
			return bool(value, what);
		}
		if (option.type() == OptionType.ENUM) {
			int index = option.values().indexOf(string(value, what));
			if (index < 0) {
				throw err(value, what + " must be one of " + String.join(", ", option.values()));
			}
			return index;
		}
		double number = option.type() == OptionType.INT ? integer(value, what) : number(value, what);
		if (option.min() != null && number < option.min() || option.max() != null && number > option.max()) {
			throw err(value, what + " is outside the option's range");
		}
		if (!option.steps().isEmpty() && !option.steps().contains(option.type() == OptionType.INT ? number : (float) number)) {
			throw err(value, what + " must be one of " + option.steps().stream().map(Fields::fmt).toList());
		}
		if (option.type() == OptionType.INT) {
			return (int) number;
		}
		return (float) number;
	}

	static List<Page> pages(Json.@Nullable Value value, List<Option> options) throws PackError {
		List<Page> pages = new ArrayList<>();
		if (value == null) {
			return pages;
		}
		Map<String, Json.Value> fields = object(value, "pages").fields();
		limit(value, "pages", fields.size());
		Set<String> optionIds = byId(options).keySet();
		for (Map.Entry<String, Json.Value> field : fields.entrySet()) {
			String id = field.getKey();
			checkName(field.getValue(), id, "page id");
			String name = null;
			String description = null;
			Json.Value list = field.getValue();
			if (list instanceof Json.Obj o) {
				allowFields(o, "name", "description", "options");
				name = text(o, "name");
				description = text(o, "description");
				list = required(o, "options");
			}
			Set<String> entries = new LinkedHashSet<>();
			for (Json.Value item : list instanceof Json.Str ? List.of(list) : array(list, id).items()) {
				for (String entry : string(item, id).strip().split("\\s+")) {
					String linked = PackDefinition.linkedPage(entry);
					if (linked != null ? !fields.containsKey(linked) || linked.equals(PackDefinition.MAIN_PAGE)
						: !optionIds.contains(entry)) {
						throw err(item, "page '" + id + "': there is no " + (linked != null ? "page '" + linked + "' to link to"
							: "option '" + entry + "'" + (fields.containsKey(entry) ? " (a link to the page is '[" + entry + "]')" : "")));
					}
					if (!entries.add(entry)) {
						throw err(item, "page '" + id + "': '" + entry + "' is listed twice");
					}
				}
			}
			pages.add(new Page(id, name, description, List.copyOf(entries)));
		}
		Set<String> reached = reached(pages);
		for (Page page : pages) {
			if (!reached.contains(page.id())) {
				throw err(fields.get(page.id()), "page '" + page.id() + "' is only reached through itself");
			}
		}
		return List.copyOf(pages);
	}

	/** The first page links to every page that no other page links to: what cannot be reached from there links in a circle. */
	private static Set<String> reached(List<Page> pages) {
		Map<String, List<String>> links = new HashMap<>();
		pages.forEach(page -> links.put(page.id(), page.entries().stream().map(PackDefinition::linkedPage).filter(Objects::nonNull).toList()));
		Set<String> linked = new HashSet<>();
		links.values().forEach(linked::addAll);
		Set<String> reached = new HashSet<>();
		List<String> open = new ArrayList<>(links.keySet().stream().filter(page -> page.equals(PackDefinition.MAIN_PAGE) || !linked.contains(page)).toList());
		while (!open.isEmpty()) {
			String page = open.removeLast();
			if (reached.add(page)) {
				open.addAll(links.get(page));
			}
		}
		return reached;
	}
}
