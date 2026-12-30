package io.github.sn4rmy.lumaris.compat.legacy;

import java.util.ArrayList;
import java.util.List;
import java.util.function.DoubleBinaryOperator;
import java.util.function.DoubleSupplier;
import java.util.function.DoubleUnaryOperator;
import org.jspecify.annotations.Nullable;

/**
 * A formula of {@code shaders.properties}: conditions of programs and uniforms of a pack's own. A boolean is 1 or 0. A vector is asked for
 * one component at a time, a number gives the same for each of them.
 */
@FunctionalInterface
interface Expression {
	double at(int component);

	default boolean holds() {
		return at(0) != 0.0;
	}

	/** What the names in a formula mean. */
	@FunctionalInterface
	interface Names {
		/** Null if there is no such thing. */
		@Nullable Expression find(String name);
	}

	/** Something is wrong with the formula; the message is for the author of the pack. */
	final class Wrong extends Exception {
		Wrong(String message) {
			super(message, null, false, false);
		}
	}

	/** @param seconds a clock for {@code smooth} */
	static Expression parse(String text, Names names, DoubleSupplier seconds) throws Wrong {
		Parser parser = new Parser(text, names, seconds);
		Expression out = parser.or();
		parser.end();
		return out;
	}

	private static double bool(boolean value) {
		return value ? 1.0 : 0.0;
	}

	/** Comes to 99 % of a new value in the given time. Every component has a state of its own. */
	final class Smooth implements Expression {
		private static final double TO_99_PERCENT = 4.605;
		private final Expression target;
		private final Expression up;
		private final Expression down;
		private final DoubleSupplier seconds;
		private final double[] value = new double[4];
		private final double[] last = {Double.NaN, Double.NaN, Double.NaN, Double.NaN};

		Smooth(Expression target, Expression up, Expression down, DoubleSupplier seconds) {
			this.target = target;
			this.up = up;
			this.down = down;
			this.seconds = seconds;
		}

		@Override
		public double at(int component) {
			double now = this.seconds.getAsDouble();
			double wanted = this.target.at(component);
			double passed = now - this.last[component];
			double time = (wanted > this.value[component] ? this.up : this.down).at(component);
			if (Double.isNaN(passed) || time <= 0.0) {
				this.value[component] = wanted;
			} else if (passed > 0.0) {
				this.value[component] += (wanted - this.value[component]) * (1.0 - Math.exp(-TO_99_PERCENT * passed / time));
			}
			this.last[component] = now;
			return this.value[component];
		}
	}

	final class Parser {
		private final String text;
		private final Names names;
		private final DoubleSupplier seconds;
		private int at;

		private Parser(String text, Names names, DoubleSupplier seconds) {
			String stripped = text.strip();
			this.text = stripped.endsWith(";") ? stripped.substring(0, stripped.length() - 1) : stripped;
			this.names = names;
			this.seconds = seconds;
		}

		private boolean take(String sign) {
			while (this.at < this.text.length() && Character.isWhitespace(this.text.charAt(this.at))) {
				this.at++;
			}
			if (!this.text.startsWith(sign, this.at)) {
				return false;
			}
			this.at += sign.length();
			return true;
		}

		private void end() throws Wrong {
			take("");
			if (this.at < this.text.length()) {
				throw new Wrong("unexpected '" + this.text.substring(this.at) + "' in '" + this.text + "'");
			}
		}

		private Expression or() throws Wrong {
			Expression left = and();
			while (take("||")) {
				Expression a = left;
				Expression b = and();
				left = c -> bool(a.at(c) != 0.0 || b.at(c) != 0.0);
			}
			return left;
		}

		private Expression and() throws Wrong {
			Expression left = comparison();
			while (take("&&")) {
				Expression a = left;
				Expression b = comparison();
				left = c -> bool(a.at(c) != 0.0 && b.at(c) != 0.0);
			}
			return left;
		}

		private Expression comparison() throws Wrong {
			Expression left = sum();
			while (true) {
				Expression a = left;
				if (take("==")) {
					Expression b = sum();
					left = c -> bool(a.at(c) == b.at(c));
				} else if (take("!=")) {
					Expression b = sum();
					left = c -> bool(a.at(c) != b.at(c));
				} else if (take("<=")) {
					Expression b = sum();
					left = c -> bool(a.at(c) <= b.at(c));
				} else if (take(">=")) {
					Expression b = sum();
					left = c -> bool(a.at(c) >= b.at(c));
				} else if (take("<")) {
					Expression b = sum();
					left = c -> bool(a.at(c) < b.at(c));
				} else if (take(">")) {
					Expression b = sum();
					left = c -> bool(a.at(c) > b.at(c));
				} else {
					return left;
				}
			}
		}

		private Expression sum() throws Wrong {
			Expression left = product();
			while (true) {
				if (take("+")) {
					left = binary(left, product(), Double::sum);
				} else if (take("-")) {
					left = binary(left, product(), (a, b) -> a - b);
				} else {
					return left;
				}
			}
		}

		private Expression product() throws Wrong {
			Expression left = unary();
			while (true) {
				if (take("*")) {
					left = binary(left, unary(), (a, b) -> a * b);
				} else if (take("/")) {
					left = binary(left, unary(), (a, b) -> a / b);
				} else if (take("%")) {
					left = binary(left, unary(), (a, b) -> a % b);
				} else {
					return left;
				}
			}
		}

		private static Expression binary(Expression a, Expression b, DoubleBinaryOperator operator) {
			return c -> operator.applyAsDouble(a.at(c), b.at(c));
		}

		private Expression unary() throws Wrong {
			if (take("!")) {
				Expression of = unary();
				return c -> bool(of.at(c) == 0.0);
			}
			if (take("-")) {
				Expression of = unary();
				return c -> -of.at(c);
			}
			if (take("+")) {
				return unary();
			}
			if (take("(")) {
				Expression inner = or();
				if (!take(")")) {
					throw new Wrong("a ')' is missing in '" + this.text + "'");
				}
				return inner;
			}
			int from = this.at;
			while (this.at < this.text.length() && (Character.isLetterOrDigit(this.text.charAt(this.at)) || "_.:".indexOf(this.text.charAt(this.at)) >= 0
				|| exponentSign(from))) {
				this.at++;
			}
			String word = this.text.substring(from, this.at);
			if (word.isEmpty()) {
				throw new Wrong("a value is missing in '" + this.text + "'");
			}
			if (Character.isDigit(word.charAt(0)) || word.charAt(0) == '.') {
				return new Constant(number(word));
			}
			return take("(") ? function(word) : name(word);
		}

		/** Whether the sign at the current place belongs to a number like 1e-4. */
		private boolean exponentSign(int from) {
			return "+-".indexOf(this.text.charAt(this.at)) >= 0 && this.text.substring(from, this.at).matches("[0-9.]+[eE]");
		}

		private double number(String word) throws Wrong {
			try {
				return Double.parseDouble(word);
			} catch (NumberFormatException e) {
				throw new Wrong("'" + word + "' is not a number");
			}
		}

		private Expression name(String word) throws Wrong {
			Expression found = switch (word) {
				case "true" -> new Constant(1.0);
				case "false" -> new Constant(0.0);
				case "pi" -> new Constant(Math.PI);
				default -> this.names.find(word);
			};
			if (found == null) {
				throw new Wrong("there is no '" + word + "'");
			}
			return found;
		}

		private Expression function(String name) throws Wrong {
			List<Expression> args = new ArrayList<>();
			if (!take(")")) {
				do {
					args.add(or());
				} while (take(","));
				if (!take(")")) {
					throw new Wrong("a ')' is missing in '" + this.text + "'");
				}
			}
			return switch (name) {
				case "sin" -> of(name, args, Math::sin);
				case "cos" -> of(name, args, Math::cos);
				case "tan" -> of(name, args, Math::tan);
				case "asin" -> of(name, args, Math::asin);
				case "acos" -> of(name, args, Math::acos);
				case "atan" -> args.size() == 2 ? binary(args.get(0), args.get(1), Math::atan2) : of(name, args, Math::atan);
				case "atan2" -> of2(name, args, Math::atan2);
				case "torad", "radians" -> of(name, args, Math::toRadians);
				case "todeg", "degrees" -> of(name, args, Math::toDegrees);
				case "abs" -> of(name, args, Math::abs);
				case "floor" -> of(name, args, Math::floor);
				case "ceil" -> of(name, args, Math::ceil);
				case "round" -> of(name, args, Math::rint);
				case "exp" -> of(name, args, Math::exp);
				case "exp2" -> of(name, args, v -> Math.pow(2.0, v));
				case "exp10" -> of(name, args, v -> Math.pow(10.0, v));
				case "log" -> args.size() == 2 ? binary(args.get(0), args.get(1), (base, v) -> Math.log(v) / Math.log(base)) : of(name, args, Math::log);
				case "log2" -> of(name, args, v -> Math.log(v) / Math.log(2.0));
				case "log10" -> of(name, args, Math::log10);
				case "sqrt" -> of(name, args, Math::sqrt);
				case "signum", "sign" -> of(name, args, Math::signum);
				case "frac" -> of(name, args, v -> v - Math.floor(v));
				case "pow" -> of2(name, args, Math::pow);
				case "fmod" -> of2(name, args, (a, b) -> a - b * Math.floor(a / b));
				case "min" -> fold(name, args, Math::min);
				case "max" -> fold(name, args, Math::max);
				case "clamp" -> {
					need(name, args, 3, 3);
					yield c -> Math.max(args.get(1).at(c), Math.min(args.get(2).at(c), args.get(0).at(c)));
				}
				case "mix" -> {
					need(name, args, 3, 3);
					yield c -> args.get(0).at(c) + (args.get(1).at(c) - args.get(0).at(c)) * args.get(2).at(c);
				}
				case "edge" -> of2(name, args, (edge, v) -> bool(v >= edge));
				case "lerp" -> {
					need(name, args, 3, 3);
					yield c -> args.get(1).at(c) + (args.get(2).at(c) - args.get(1).at(c)) * args.get(0).at(c);
				}
				case "between" -> {
					need(name, args, 3, 3);
					yield c -> bool(args.get(0).at(c) >= args.get(1).at(c) && args.get(0).at(c) <= args.get(2).at(c));
				}
				case "equals" -> {
					need(name, args, 3, 3);
					yield c -> bool(Math.abs(args.get(0).at(c) - args.get(1).at(c)) <= args.get(2).at(c));
				}
				case "in" -> {
					need(name, args, 2, Integer.MAX_VALUE);
					yield c -> {
						double value = args.get(0).at(c);
						for (int i = 1; i < args.size(); i++) {
							if (args.get(i).at(c) == value) {
								return 1.0;
							}
						}
						return 0.0;
					};
				}
				case "if", "ifb" -> {
					need(name, args, 3, Integer.MAX_VALUE);
					if (args.size() % 2 == 0) {
						throw new Wrong(name + "() needs a value for every condition and one for else");
					}
					yield c -> {
						int i = 0;
						while (i + 1 < args.size() && !args.get(i).holds()) {
							i += 2;
						}
						return args.get(i + 1 < args.size() ? i + 1 : i).at(c);
					};
				}
				case "smooth" -> {
					need(name, args, 1, 4);
					// a number in front is an id: every smooth() has a state of its own here anyway
					List<Expression> rest = args.size() > 1 && args.get(0) instanceof Constant ? args.subList(1, args.size()) : args;
					Expression up = rest.size() > 1 ? rest.get(1) : new Constant(1.0);
					yield new Smooth(rest.get(0), up, rest.size() > 2 ? rest.get(2) : up, this.seconds);
				}
				case "random" -> c -> Math.random();
				case "randomInt" -> {
					need(name, args, 0, 2);
					double from = args.size() == 2 ? args.get(0).at(0) : 0.0;
					Expression to = args.isEmpty() ? new Constant(Integer.MAX_VALUE) : args.getLast();
					yield c -> Math.floor(from + Math.random() * (to.at(0) - from));
				}
				case "print" -> {
					need(name, args, 3, 3);
					yield args.get(2);
				}
				case "vec2" -> vector(name, args, 2);
				case "vec3" -> vector(name, args, 3);
				case "vec4" -> vector(name, args, 4);
				default -> throw new Wrong("there is no function '" + name + "'");
			};
		}

		private static Expression vector(String name, List<Expression> args, int size) throws Wrong {
			if (args.size() == 1) {
				return args.getFirst();
			}
			need(name, args, size, size);
			return c -> args.get(Math.min(c, size - 1)).at(0);
		}

		private static Expression of(String name, List<Expression> args, DoubleUnaryOperator operator) throws Wrong {
			need(name, args, 1, 1);
			Expression arg = args.getFirst();
			return c -> operator.applyAsDouble(arg.at(c));
		}

		private static Expression of2(String name, List<Expression> args, DoubleBinaryOperator operator) throws Wrong {
			need(name, args, 2, 2);
			return binary(args.get(0), args.get(1), operator);
		}

		private static Expression fold(String name, List<Expression> args, DoubleBinaryOperator operator) throws Wrong {
			need(name, args, 1, Integer.MAX_VALUE);
			Expression out = args.getFirst();
			for (Expression arg : args.subList(1, args.size())) {
				out = binary(out, arg, operator);
			}
			return out;
		}

		private static void need(String name, List<Expression> args, int least, int most) throws Wrong {
			if (args.size() < least || args.size() > most) {
				throw new Wrong(name + "() has " + args.size() + " arguments");
			}
		}
	}

	record Constant(double value) implements Expression {
		@Override
		public double at(int component) {
			return this.value;
		}
	}
}
