package io.github.sn4rmy.lumaris.pack;

import io.github.sn4rmy.lumaris.Upscaler;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Option;
import io.github.sn4rmy.lumaris.pack.PackDefinition.OptionType;
import io.github.sn4rmy.lumaris.vk.GpuFeatures;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import org.jspecify.annotations.Nullable;

/**
 * Reads and answers the {@code "enabled"} expressions of pack.json and other conditions (docs/FORMAT.md §4.11): options, the dimension, GPU features and
 * upscaling, joined with {@code !}, {@code &&}, {@code ||} and parentheses. The whole expression is checked, also the parts that do not change the result.
 */
final class Conditions implements Condition.State {
	/** Deeper nesting than any pack needs; the parser calls itself for every level. */
	private static final int MAX_DEPTH = 64;

	private final List<Option> options;
	private final List<Object> values;
	private final List<String> dimensions;
	private final String dimension;
	private final Collection<String> features;
	private final @Nullable Upscaler upscaler;

	/** {@code dimensions}: names of the pack's dimension groups, {@code dimension}: the current one. */
	Conditions(List<Option> options, List<Object> values, List<String> dimensions, String dimension, Collection<String> features,
		@Nullable Upscaler upscaler) {
		this.options = options;
		this.values = values;
		this.dimensions = dimensions;
		this.dimension = dimension;
		this.features = features;
		this.upscaler = upscaler;
	}

	/** The same with the world drawn smaller than the window: what the upscale pass itself goes by, which does not run otherwise. */
	Conditions whileUpscaling() {
		return new Conditions(this.options, this.values, this.dimensions, this.dimension, this.features, Upscaler.FSR);
	}

	@Override
	public Object value(String option) {
		for (int i = 0; i < this.options.size(); i++) {
			if (this.options.get(i).id().equals(option)) {
				return this.values.get(i);
			}
		}
		throw new IllegalArgumentException(option);
	}

	@Override
	public boolean feature(String id) {
		return this.features.contains(id);
	}

	@Override
	public String dimension() {
		return this.dimension;
	}

	@Override
	public @Nullable Upscaler upscaler() {
		return this.upscaler;
	}

	/** A number that may follow options and GPU features. */
	double value(PackDefinition.Setting setting) {
		return setting.resolve(this.options, this.values, this.features::contains, null);
	}

	/** The {@code enabled} of a pass or program. */
	boolean test(Json.@Nullable Value value) throws PackError {
		return test(value, "enabled");
	}

	/** {@code value}: true, false or an expression; true if it is missing. */
	boolean test(Json.@Nullable Value value, String field) throws PackError {
		if (value == null) {
			return true;
		}
		if (value instanceof Json.Bool b) {
			return b.value();
		}
		if (!(value instanceof Json.Str s)) {
			throw new PackError(PackParser.PACK_JSON, value.line(), "'" + field + "' must be true, false or an expression like \"bloom && quality >= 2\"");
		}
		return new Expression(s.value(), value.line(), field, this.options, this.dimensions, null).read().test(this);
	}

	/**
	 * The {@code needs} of an option: may ask about dynamic options, because only the options screen looks at it, but not about the dimension, which
	 * the player is free to leave with the screen's settings in place.
	 */
	static Condition needs(Json.Value value, String option, List<Option> options) throws PackError {
		if (!(value instanceof Json.Str s)) {
			throw new PackError(PackParser.PACK_JSON, value.line(), "option '" + option + "': 'needs' must be an expression like \"bloom && quality >= 2\"");
		}
		return new Expression(s.value(), value.line(), "needs", options, List.of(), option).read();
	}

	private static final class Expression {
		private final String text;
		private final int line;
		private final String field;
		private final List<Option> options;
		private final List<String> dimensions;
		/** The option whose {@code needs} this is, or null. */
		private final @Nullable String owner;
		private final List<String> tokens = new ArrayList<>();
		private int at;
		private int depth;

		Expression(String text, int line, String field, List<Option> options, List<String> dimensions, @Nullable String owner) throws PackError {
			this.text = text;
			this.line = line;
			this.field = field;
			this.options = options;
			this.dimensions = dimensions;
			this.owner = owner;
			int i = 0;
			while (i < text.length()) {
				char c = text.charAt(i);
				if (Character.isWhitespace(c)) {
					i++;
				} else if (isWord(c) || c == '-') {
					int start = i++;
					while (i < text.length() && isWord(text.charAt(i))) {
						i++;
					}
					this.tokens.add(text.substring(start, i));
				} else if (i + 1 < text.length() && List.of("&&", "||", "==", "!=", "<=", ">=").contains(text.substring(i, i + 2))) {
					this.tokens.add(text.substring(i, i + 2));
					i += 2;
				} else if ("!<>()".indexOf(c) >= 0) {
					this.tokens.add(String.valueOf(c));
					i++;
				} else {
					throw error("unexpected '" + c + "'" + switch (c) {
						case '=' -> ", equal is ==";
						case '&' -> ", and is &&";
						case '|' -> ", or is ||";
						case '\'', '"' -> ", names and values have no quotes";
						default -> "";
					});
				}
			}
		}

		private static boolean isWord(char c) {
			return c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9' || c == '_' || c == '.';
		}

		Condition read() throws PackError {
			Condition result = or();
			if (this.at < this.tokens.size()) {
				String token = this.tokens.get(this.at);
				throw error("unexpected '" + token + "'" + switch (token.toLowerCase(Locale.ROOT)) {
					case "and" -> ", and is &&";
					case "or" -> ", or is ||";
					default -> "";
				});
			}
			return result;
		}

		private Condition or() throws PackError {
			List<Condition> parts = new ArrayList<>(List.of(and()));
			while (accept("||")) {
				parts.add(and());
			}
			return parts.size() == 1 ? parts.getFirst() : new Condition.Any(List.copyOf(parts));
		}

		private Condition and() throws PackError {
			List<Condition> parts = new ArrayList<>(List.of(unary()));
			while (accept("&&")) {
				parts.add(unary());
			}
			return parts.size() == 1 ? parts.getFirst() : new Condition.All(List.copyOf(parts));
		}

		private Condition unary() throws PackError {
			if (++this.depth > MAX_DEPTH) {
				throw error("too deeply nested");
			}
			Condition result;
			if (accept("!")) {
				result = new Condition.Not(unary());
			} else if (accept("(")) {
				result = or();
				if (!accept(")")) {
					throw error("missing ')'");
				}
			} else {
				result = comparison();
			}
			this.depth--;
			return result;
		}

		private Condition comparison() throws PackError {
			String name = word("an option, " + (this.owner == null ? "'dimension', " : "") + "'upscaling', 'temporal_upscaling' or 'feature.<name>'");
			if (name.equals("true") || name.equals("false")) {
				return flag(name, new Condition.Constant(name.equals("true")));
			}
			if (name.startsWith("feature.")) {
				String id = name.substring("feature.".length());
				if (!GpuFeatures.known(id)) {
					throw error("unknown GPU feature '" + id + "'");
				}
				return flag(name, new Condition.HasFeature(id));
			}
			if (name.equals("dimension")) {
				if (this.owner != null) {
					throw error("the options are the same in every dimension, so it cannot depend on 'dimension'");
				}
				boolean equal = equality("dimension");
				String group = word("a dimension");
				if (!this.dimensions.contains(group)) {
					throw error("there is no dimension group '" + group + "' (known: " + String.join(", ", this.dimensions) + ")");
				}
				return equal(equal, new Condition.InDimension(group));
			}
			Option option = this.options.stream().filter(o -> o.id().equals(name)).findFirst().orElse(null);
			if (option == null && (name.equals("upscaling") || name.equals("temporal_upscaling"))) {
				return flag(name, new Condition.Upscales(name.equals("temporal_upscaling")));
			}
			if (option == null) {
				throw error("there is no option '" + name + "'" + (name.equals("not") ? ", not is !" : ""));
			}
			if (option.dynamic() && this.owner == null) {
				throw error("it cannot depend on dynamic option '" + name + "'");
			}
			if (name.equals(this.owner)) {
				throw error("the option cannot need itself");
			}
			if (option.type() == OptionType.BOOL) {
				return flag(name, new Condition.On(name));
			}
			if (option.type() == OptionType.ENUM) {
				boolean equal = equality("option '" + name + "'");
				String word = word("a value of '" + name + "'");
				int wanted = option.values().indexOf(word);
				if (wanted < 0) {
					throw error("option '" + name + "' has no value '" + word + "' (it has " + String.join(", ", option.values()) + ")");
				}
				return equal(equal, new Condition.Chosen(name, wanted));
			}
			String operator = this.at < this.tokens.size() ? this.tokens.get(this.at) : "";
			if (!List.of("==", "!=", "<", "<=", ">", ">=").contains(operator)) {
				throw error("compare option '" + name + "' with a number");
			}
			this.at++;
			String literal = word("a number");
			try {
				return new Condition.Compared(name, operator, Double.parseDouble(literal));
			} catch (NumberFormatException e) {
				throw error("'" + literal + "' is not a number");
			}
		}

		private static Condition equal(boolean equal, Condition condition) {
			return equal ? condition : new Condition.Not(condition);
		}

		/** What is true or false by itself; comparing it is a mistake easily made. */
		private Condition flag(String name, Condition value) throws PackError {
			if (this.at < this.tokens.size() && List.of("==", "!=", "<", "<=", ">", ">=").contains(this.tokens.get(this.at))) {
				throw error("'" + name + "' is true or false by itself: write '" + name + "' or '!" + name + "'");
			}
			return value;
		}

		/** True for {@code ==}, false for {@code !=}. */
		private boolean equality(String what) throws PackError {
			if (accept("==")) {
				return true;
			}
			if (accept("!=")) {
				return false;
			}
			throw error("compare " + what + " with == or !=");
		}

		private boolean accept(String token) {
			if (this.at < this.tokens.size() && this.tokens.get(this.at).equals(token)) {
				this.at++;
				return true;
			}
			return false;
		}

		private String word(String what) throws PackError {
			if (this.at >= this.tokens.size()) {
				throw error("expected " + what + " at the end");
			}
			String token = this.tokens.get(this.at);
			if (!isWord(token.charAt(0)) && !(token.length() > 1 && token.charAt(0) == '-')) {
				throw error("expected " + what + ", got '" + token + "'");
			}
			this.at++;
			return token.startsWith("-") ? token : token.toLowerCase(Locale.ROOT).equals(token) ? token : failCase(token);
		}

		private String failCase(String token) throws PackError {
			throw error("names are lower case: '" + token + "'");
		}

		private PackError error(String message) {
			return new PackError(PackParser.PACK_JSON, this.line, "in \"" + this.field + "\": \"" + this.text + "\": " + message);
		}
	}
}
