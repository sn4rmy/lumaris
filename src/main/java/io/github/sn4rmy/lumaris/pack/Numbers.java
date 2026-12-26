package io.github.sn4rmy.lumaris.pack;

import io.github.sn4rmy.lumaris.pack.PackDefinition.Choice;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Option;
import io.github.sn4rmy.lumaris.pack.PackDefinition.OptionType;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Screen;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Setting;
import io.github.sn4rmy.lumaris.vk.GpuFeatures;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

import static io.github.sn4rmy.lumaris.pack.Fields.*;

/** Numbers and words of pack.json that an option may stand in for (docs/FORMAT.md §5.4). */
final class Numbers {
	private final List<Option> options;
	private final Map<String, Option> byId;
	private final Conditions conditions;

	Numbers(List<Option> options, Conditions conditions) {
		this.options = options;
		this.byId = OptionsParser.byId(options);
		this.conditions = conditions;
	}

	/**
	 * A number, the id of an option (an int one when {@code integral}), or a calculation with them; {@code fallback} if it is missing. Literal
	 * values must lie in [min, max]; option values are clamped to it when the pack loads.
	 */
	Setting setting(Json.@Nullable Value value, String field, double fallback, double min, double max, boolean integral) throws PackError {
		return setting(value, field, fallback, min, max, integral, false);
	}

	/** A whole number that may follow the size of the picture ({@link Screen}). */
	Setting screenSetting(Json.Value value, String field, int fallback, int min, int max) throws PackError {
		return setting(value, field, fallback, min, max, true, true);
	}

	private Setting setting(Json.@Nullable Value value, String field, double fallback, double min, double max, boolean integral, boolean screen) throws PackError {
		if (value == null) {
			return new Setting(fallback, null);
		}
		if (value instanceof Json.Str s) {
			checkCalculation(s, field, integral, screen);
			return new Setting(fallback, s.value());
		}
		double number = integral ? integer(value, field) : number(value, field);
		if (number < min || number > max) {
			throw err(value, "'" + field + "' must be in [" + fmt(min) + ", " + fmt(max) + "], got " + fmt(number));
		}
		return new Setting(number, null);
	}

	private void checkCalculation(Json.Str value, String field, boolean integral, boolean screen) throws PackError {
		String text = value.value();
		Option option = this.byId.get(text);
		if (option != null) {
			requireStatic(option, value, field);
			if (option.type() != OptionType.INT && (integral || option.type() != OptionType.FLOAT)) {
				throw err(value, "'" + field + "' names option '" + text + "', which is not " + (integral ? "an int" : "an int or float") + " option");
			}
			return;
		}
		if (!Screen.NAMES.contains(text) && text.chars().allMatch(c -> Character.isLetterOrDigit(c) || c == '_')) {
			throw err(value, "'" + field + "' must be a number, the id of an option or a calculation with them; there is no option '" + text + "'");
		}
		try {
			Arithmetic.evaluate(text, id -> {
				checkOperand(id, field, screen);
				return 1.0;
			});
		} catch (IllegalArgumentException e) {
			throw err(value, "'" + field + "': " + e.getMessage());
		}
	}

	private void checkOperand(String id, String field, boolean screen) {
		Option option = this.byId.get(id);
		if (option != null) {
			if (option.type() == OptionType.ENUM) {
				throw new IllegalArgumentException("'" + id + "' is an enum option, a calculation takes bool, int and float options");
			}
			if (option.dynamic()) {
				throw new IllegalArgumentException("'" + id + "' is a dynamic option");
			}
		} else if (id.startsWith(Setting.FEATURE)) {
			String feature = id.substring(Setting.FEATURE.length());
			if (!GpuFeatures.known(feature)) {
				throw new IllegalArgumentException("unknown GPU feature '" + feature + "'");
			}
		} else if (!Screen.NAMES.contains(id)) {
			throw new IllegalArgumentException("there is no option '" + id + "'");
		} else if (!screen) {
			throw new IllegalArgumentException("'" + id + "' works only in 'buffer', 'invocations', 'workgroups' and 'max'"
				+ (field.equals("size") ? "; an image that follows the screen has 'scale' instead of 'size'" : ""));
		}
	}

	/** A whole number: given as it is, or worked out from the options and clamped to the range. */
	int whole(Json.Value value, String field, int min, int max) throws PackError {
		Setting number = setting(value, field, min, min, max, true);
		return number.option() == null ? (int) number.value() : (int) Math.clamp(Math.round(this.conditions.value(number)), min, max);
	}

	boolean followsScreen(Setting setting) {
		return setting.followsScreen(this.options);
	}

	/** One of {@code allowed}, or the id of an enum option whose values are all among them. */
	Choice choice(Json.@Nullable Value value, String field, String fallback, List<String> allowed) throws PackError {
		if (value == null) {
			return new Choice(fallback, null);
		}
		String word = string(value, field);
		if (allowed.contains(word)) {
			return new Choice(word, null);
		}
		Option option = this.byId.get(word);
		if (option == null) {
			throw err(value, "'" + field + "' must be one of " + String.join(", ", allowed) + " or the id of an enum option; got '" + word + "'");
		}
		requireStatic(option, value, field);
		if (option.type() != OptionType.ENUM || !allowed.containsAll(option.values())) {
			throw err(value, "'" + field + "' names option '" + word + "', which is not an enum option with values among " + String.join(", ", allowed));
		}
		return new Choice(fallback, word);
	}

	/** {@code "jitter"}: null for off, "" for always, otherwise the id of the bool option that turns it on. */
	@Nullable String jitter(Json.@Nullable Value value) throws PackError {
		if (value == null) {
			return null;
		}
		if (value instanceof Json.Bool b) {
			return b.value() ? "" : null;
		}
		String id = value instanceof Json.Str s ? s.value() : "";
		Option option = this.byId.get(id);
		if (option == null) {
			throw err(value, "'jitter' must be true, false or the id of a bool option" + (id.isEmpty() ? "" : "; there is no option '" + id + "'"));
		}
		requireStatic(option, value, "jitter");
		if (option.type() != OptionType.BOOL) {
			throw err(value, "'jitter' names option '" + id + "', which is not a bool option");
		}
		return id;
	}

	private static void requireStatic(Option option, Json.Value value, String field) throws PackError {
		if (option.dynamic()) {
			throw err(value, "'" + field + "' cannot depend on dynamic option '" + option.id() + "'");
		}
	}
}
