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
 * The {@code "enabled"} expressions of pack.json and other conditions (docs/FORMAT.md §4.11): options, the dimension, GPU features and upscaling, joined with
 * {@code !}, {@code &&}, {@code ||} and parentheses. The whole expression is checked, also the parts that do not change the result.
 */
final class Conditions {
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

	/** A number that may follow options and GPU features. */
	double value(PackDefinition.Setting setting) {
		return setting.resolve(this.options, this.values, this.features::contains);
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
		return new Expression(s.value(), value.line(), field).evaluate();
	}

	private final class Expression {
		private final String text;
		private final int line;
		private final String field;
		private final List<String> tokens = new ArrayList<>();
		private int at;
		private int depth;

		Expression(String text, int line, String field) throws PackError {
			this.text = text;
			this.line = line;
			this.field = field;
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

		boolean evaluate() throws PackError {
			boolean result = or();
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

		private boolean or() throws PackError {
			boolean result = and();
			while (accept("||")) {
				result |= and();
			}
			return result;
		}

		private boolean and() throws PackError {
			boolean result = unary();
			while (accept("&&")) {
				result &= unary();
			}
			return result;
		}

		private boolean unary() throws PackError {
			if (++this.depth > MAX_DEPTH) {
				throw error("too deeply nested");
			}
			boolean result;
			if (accept("!")) {
				result = !unary();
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

		private boolean comparison() throws PackError {
			String name = word("an option, 'dimension', 'upscaling', 'temporal_upscaling' or 'feature.<name>'");
			if (name.equals("true") || name.equals("false")) {
				return flag(name, name.equals("true"));
			}
			if (name.startsWith("feature.")) {
				String id = name.substring("feature.".length());
				if (!GpuFeatures.known(id)) {
					throw error("unknown GPU feature '" + id + "'");
				}
				return flag(name, Conditions.this.features.contains(id));
			}
			if (name.equals("dimension")) {
				boolean equal = equality("dimension");
				String group = word("a dimension");
				if (!Conditions.this.dimensions.contains(group)) {
					throw error("there is no dimension group '" + group + "' (known: " + String.join(", ", Conditions.this.dimensions) + ")");
				}
				return group.equals(Conditions.this.dimension) == equal;
			}
			int index = -1;
			for (int i = 0; i < Conditions.this.options.size(); i++) {
				if (Conditions.this.options.get(i).id().equals(name)) {
					index = i;
				}
			}
			if (index < 0 && name.equals("upscaling")) {
				return flag(name, Conditions.this.upscaler != null);
			}
			if (index < 0 && name.equals("temporal_upscaling")) {
				return flag(name, Conditions.this.upscaler != null && Conditions.this.upscaler.temporal);
			}
			if (index < 0) {
				throw error("there is no option '" + name + "'" + (name.equals("not") ? ", not is !" : ""));
			}
			Option option = Conditions.this.options.get(index);
			if (option.dynamic()) {
				throw error("it cannot depend on dynamic option '" + name + "'");
			}
			Object value = Conditions.this.values.get(index);
			if (option.type() == OptionType.BOOL) {
				return flag(name, (Boolean) value);
			}
			if (option.type() == OptionType.ENUM) {
				boolean equal = equality("option '" + name + "'");
				String word = word("a value of '" + name + "'");
				int wanted = option.values().indexOf(word);
				if (wanted < 0) {
					throw error("option '" + name + "' has no value '" + word + "' (it has " + String.join(", ", option.values()) + ")");
				}
				return ((Integer) value == wanted) == equal;
			}
			String operator = this.at < this.tokens.size() ? this.tokens.get(this.at) : "";
			if (!List.of("==", "!=", "<", "<=", ">", ">=").contains(operator)) {
				throw error("compare option '" + name + "' with a number");
			}
			this.at++;
			String literal = word("a number");
			double number;
			try {
				number = Double.parseDouble(literal);
			} catch (NumberFormatException e) {
				throw error("'" + literal + "' is not a number");
			}
			// a float option against the literal as a float: 0.1 in pack.json is the float 0.1 in the config
			double own = option.type() == OptionType.FLOAT ? (Float) value : (Integer) value;
			double other = option.type() == OptionType.FLOAT ? (float) number : number;
			return switch (operator) {
				case "==" -> own == other;
				case "!=" -> own != other;
				case "<" -> own < other;
				case "<=" -> own <= other;
				case ">" -> own > other;
				default -> own >= other;
			};
		}

		/** What is true or false by itself; comparing it is a mistake easily made. */
		private boolean flag(String name, boolean value) throws PackError {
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
