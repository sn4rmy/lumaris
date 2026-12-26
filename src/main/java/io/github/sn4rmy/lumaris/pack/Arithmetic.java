package io.github.sn4rmy.lumaris.pack;

import java.util.function.ToDoubleFunction;

/**
 * Numbers in pack.json that follow options: {@code "1 / pixel_size"}, {@code "min(volume_size * 2, 256)"}. Numbers, option ids,
 * {@code feature.<name>}, + - * /, {@code min}, {@code max}, {@code ceil}, {@code floor} and parentheses. An id is looked up by the caller,
 * which also checks that it is a number or a bool option (1 or 0), a GPU feature or a size of the picture.
 */
public final class Arithmetic {
	/** Deeper nesting than any pack needs; the parser calls itself for every level. */
	private static final int MAX_DEPTH = 64;

	private final String text;
	private final ToDoubleFunction<String> lookup;
	private int at;
	private int depth;

	private Arithmetic(String text, ToDoubleFunction<String> lookup) {
		this.text = text;
		this.lookup = lookup;
	}

	/** The value of the expression; {@code lookup} gives the value of each id. Non-finite results (a division by zero) give 0. */
	public static double evaluate(String text, ToDoubleFunction<String> lookup) {
		Arithmetic parser = new Arithmetic(text, lookup);
		double value = parser.sum();
		parser.skipSpaces();
		if (parser.at < text.length()) {
			throw new IllegalArgumentException("unexpected '" + text.charAt(parser.at) + "' in '" + text + "'");
		}
		return Double.isFinite(value) ? value : 0.0;
	}

	private double sum() {
		double value = product();
		while (true) {
			if (eat('+')) {
				value += product();
			} else if (eat('-')) {
				value -= product();
			} else {
				return value;
			}
		}
	}

	private double product() {
		double value = factor();
		while (true) {
			if (eat('*')) {
				value *= factor();
			} else if (eat('/')) {
				double divisor = factor();
				value = divisor == 0.0 ? 0.0 : value / divisor;
			} else {
				return value;
			}
		}
	}

	private double factor() {
		if (++this.depth > MAX_DEPTH) {
			throw new IllegalArgumentException("the calculation is too deeply nested");
		}
		double value = operand();
		this.depth--;
		return value;
	}

	private double operand() {
		if (eat('-')) {
			return -factor();
		}
		if (eat('(')) {
			double value = sum();
			if (!eat(')')) {
				throw new IllegalArgumentException("missing ')' in '" + this.text + "'");
			}
			return value;
		}
		skipSpaces();
		int start = this.at;
		if (start < this.text.length() && (Character.isDigit(this.text.charAt(start)) || this.text.charAt(start) == '.')) {
			while (this.at < this.text.length() && (Character.isDigit(this.text.charAt(this.at)) || this.text.charAt(this.at) == '.')) {
				this.at++;
			}
			try {
				return Double.parseDouble(this.text.substring(start, this.at));
			} catch (NumberFormatException e) {
				throw new IllegalArgumentException("'" + this.text.substring(start, this.at) + "' is not a number");
			}
		}
		while (this.at < this.text.length() && (Character.isLetterOrDigit(this.text.charAt(this.at)) || "_.".indexOf(this.text.charAt(this.at)) >= 0)) {
			this.at++;
		}
		if (this.at == start) {
			throw new IllegalArgumentException(start < this.text.length() ? "unexpected '" + this.text.charAt(start) + "' in '" + this.text + "'"
				: "'" + this.text + "' ends too early");
		}
		String word = this.text.substring(start, this.at);
		// without the parenthesis it is an option with that name
		if ((word.equals("min") || word.equals("max")) && eat('(')) {
			double a = sum();
			if (!eat(',')) {
				throw new IllegalArgumentException("'" + word + "' takes two numbers in '" + this.text + "'");
			}
			double b = sum();
			if (!eat(')')) {
				throw new IllegalArgumentException("missing ')' in '" + this.text + "'");
			}
			return word.equals("min") ? Math.min(a, b) : Math.max(a, b);
		}
		if ((word.equals("ceil") || word.equals("floor")) && eat('(')) {
			double value = sum();
			if (!eat(')')) {
				throw new IllegalArgumentException("missing ')' in '" + this.text + "'");
			}
			return word.equals("ceil") ? Math.ceil(value) : Math.floor(value);
		}
		return this.lookup.applyAsDouble(word);
	}

	private boolean eat(char c) {
		skipSpaces();
		if (this.at < this.text.length() && this.text.charAt(this.at) == c) {
			this.at++;
			return true;
		}
		return false;
	}

	private void skipSpaces() {
		while (this.at < this.text.length() && this.text.charAt(this.at) == ' ') {
			this.at++;
		}
	}
}
