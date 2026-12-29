package io.github.sn4rmy.lumaris.compat.legacy;

import io.github.sn4rmy.lumaris.compat.legacy.SourceFile.Line;
import io.github.sn4rmy.lumaris.pack.PackError;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * The preprocessor of GLSL, for old packs. shaderc has one too, but settings of a pack sit in comments and declarations that only count
 * while their {@code #if} holds, and the translation needs the text as it is after all macros.
 */
final class Preprocessor {
	/** OptiFine allows 10; packs that ask for more got away with it in Iris. */
	private static final int MAX_DEPTH = 64;

	/** @param parameters null for a macro without brackets */
	private record Macro(@Nullable List<String> parameters, List<Token> body) {}

	interface Files {
		/** The file an {@code #include} names, relative to {@code from}. */
		SourceFile include(String name, String from, int line) throws PackError;
	}

	private final Files files;
	private final Map<String, Macro> macros = new HashMap<>();
	private final List<Token> out = new ArrayList<>();
	private final List<Token> pending = new ArrayList<>();
	private final List<String> comments = new ArrayList<>();
	private final List<String> extensions = new ArrayList<>();
	private int version = 110;

	/** One {@code #if}: whether its current part counts, whether one did already, whether everything around it does. */
	private static final class Branch {
		boolean active;
		boolean taken;
		final boolean outer;
		final String file;
		final int line;

		Branch(boolean outer, boolean active, String file, int line) {
			this.outer = outer;
			this.active = active;
			this.taken = active;
			this.file = file;
			this.line = line;
		}
	}

	private final ArrayDeque<Branch> branches = new ArrayDeque<>();

	Preprocessor(Files files, Map<String, String> macros) {
		this.files = files;
		macros.forEach((name, value) -> this.macros.put(name, new Macro(null, SourceFile.tokens(value))));
	}

	/** What is left of a program: its code, the comments that count, the version it asked for. */
	record Result(List<Token> tokens, List<String> comments, int version, List<String> extensions) {}

	/** @param open whether an {@code #if} may stay without {@code #endif} */
	Result run(SourceFile file, boolean open) throws PackError {
		file(file, 0);
		flush();
		if (!open && !this.branches.isEmpty()) {
			Branch branch = this.branches.peek();
			throw new PackError(branch.file, branch.line, "#if without #endif");
		}
		return new Result(this.out, this.comments, this.version, this.extensions);
	}

	/** The macros without brackets, as text. */
	Map<String, String> texts() {
		Map<String, String> texts = new HashMap<>();
		this.macros.forEach((name, macro) -> {
			if (macro.parameters == null) {
				StringBuilder text = new StringBuilder();
				macro.body.forEach(token -> text.append(token.space() && !text.isEmpty() ? " " : "").append(token.text()));
				texts.put(name, text.toString());
			}
		});
		return texts;
	}

	private boolean active() {
		return this.branches.isEmpty() || this.branches.peek().active;
	}

	private void file(SourceFile file, int depth) throws PackError {
		if (depth > MAX_DEPTH) {
			throw new PackError(file.path(), "files include each other without end");
		}
		for (Line line : file.lines()) {
			boolean active = active();
			if (line.directive() == null) {
				if (active) {
					this.comments.addAll(line.comments());
					this.pending.addAll(line.tokens());
				}
				continue;
			}
			switch (line.directive()) {
				case "if" -> this.branches.push(new Branch(active, active && condition(file, line), file.path(), line.number()));
				case "ifdef" -> this.branches.push(new Branch(active, active && defined(file, line), file.path(), line.number()));
				case "ifndef" -> this.branches.push(new Branch(active, active && !defined(file, line), file.path(), line.number()));
				case "elif" -> {
					Branch branch = branch(file, line);
					branch.active = branch.outer && !branch.taken && condition(file, line);
					branch.taken |= branch.active;
				}
				case "else" -> {
					Branch branch = branch(file, line);
					branch.active = branch.outer && !branch.taken;
					branch.taken = true;
				}
				case "endif" -> {
					branch(file, line);
					this.branches.pop();
				}
				default -> {
					if (active) {
						this.comments.addAll(line.comments());
						directive(file, line, depth);
					}
				}
			}
		}
	}

	private Branch branch(SourceFile file, Line line) throws PackError {
		if (this.branches.isEmpty()) {
			throw new PackError(file.path(), line.number(), "#" + line.directive() + " without #if");
		}
		return this.branches.peek();
	}

	private boolean defined(SourceFile file, Line line) throws PackError {
		if (line.tokens().isEmpty()) {
			throw new PackError(file.path(), line.number(), "#" + line.directive() + " needs a name");
		}
		return this.macros.containsKey(line.tokens().getFirst().text());
	}

	private void directive(SourceFile file, Line line, int depth) throws PackError {
		switch (line.directive()) {
			case "define" -> {
				flush();
				define(file, line);
			}
			case "undef" -> {
				flush();
				if (!line.tokens().isEmpty()) {
					this.macros.remove(line.tokens().getFirst().text());
				}
			}
			case "include" -> {
				flush();
				String name = line.rest().strip();
				if (name.startsWith("\"") && name.indexOf('"', 1) > 0) {
					name = name.substring(1, name.indexOf('"', 1));
				} else if (name.startsWith("<") && name.endsWith(">")) {
					name = name.substring(1, name.length() - 1);
				}
				file(this.files.include(name, file.path(), line.number()), depth + 1);
			}
			case "version" -> {
				if (!line.tokens().isEmpty() && line.tokens().getFirst().kind() == Token.Kind.NUMBER) {
					this.version = Math.max(this.version, (int) number(line.tokens().getFirst()));
				}
			}
			case "extension" -> {
				if (!line.tokens().isEmpty()) {
					this.extensions.add(line.tokens().getFirst().text());
				}
			}
			case "error" -> throw new PackError(file.path(), line.number(), "#error " + line.rest());
			default -> {
				// #line, #pragma, #warning and slips such as "#Enable this": nothing to do
			}
		}
	}

	private void define(SourceFile file, Line line) throws PackError {
		List<Token> tokens = line.tokens();
		if (tokens.isEmpty() || !tokens.getFirst().word()) {
			throw new PackError(file.path(), line.number(), "#define needs a name");
		}
		String name = tokens.getFirst().text();
		if (tokens.size() > 1 && tokens.get(1).is("(") && !tokens.get(1).space()) {
			List<String> parameters = new ArrayList<>();
			int i = 2;
			while (i < tokens.size() && !tokens.get(i).is(")")) {
				if (!tokens.get(i).is(",")) {
					parameters.add(tokens.get(i).text());
				}
				i++;
			}
			if (i == tokens.size()) {
				throw new PackError(file.path(), line.number(), "#define " + name + ": ')' is missing");
			}
			this.macros.put(name, new Macro(parameters, List.copyOf(tokens.subList(i + 1, tokens.size()))));
		} else {
			this.macros.put(name, new Macro(null, List.copyOf(tokens.subList(1, tokens.size()))));
		}
	}

	/** Expands the code read so far with the macros as they are now. */
	private void flush() throws PackError {
		if (!this.pending.isEmpty()) {
			expand(this.pending, this.out);
			this.pending.clear();
		}
	}

	private void expand(List<Token> tokens, List<Token> into) throws PackError {
		ArrayDeque<Token> in = new ArrayDeque<>(tokens);
		while (!in.isEmpty()) {
			Token token = in.poll();
			Macro macro = token.word() ? this.macros.get(token.text()) : null;
			if (macro == null) {
				into.add(token.is("__LINE__") ? new Token(Token.Kind.NUMBER, Integer.toString(token.line()), token.space(), token.file(), token.line()) : token);
				continue;
			}
			if (Token.Hidden.contains(token.hidden(), token.text())) {
				into.add(token);
				continue;
			}
			Token.Hidden hidden = new Token.Hidden(token.text(), token.hidden());
			List<Token> body;
			if (macro.parameters == null) {
				body = macro.body;
			} else {
				if (in.isEmpty() || !in.peek().is("(")) {
					into.add(token);
					continue;
				}
				body = substitute(macro, arguments(token, macro, in));
			}
			for (int i = body.size() - 1; i >= 0; i--) {
				Token part = body.get(i);
				in.addFirst(part.at(token, i == 0 ? token.space() : part.space(), join(part.hidden(), hidden)));
			}
		}
	}

	private static Token.@Nullable Hidden join(Token.@Nullable Hidden own, Token.Hidden more) {
		Token.Hidden out = more;
		for (Token.Hidden at = own; at != null; at = at.rest()) {
			if (!Token.Hidden.contains(out, at.macro())) {
				out = new Token.Hidden(at.macro(), out);
			}
		}
		return out;
	}

	private static List<List<Token>> arguments(Token name, Macro macro, ArrayDeque<Token> in) throws PackError {
		in.poll();
		List<List<Token>> arguments = new ArrayList<>();
		List<Token> argument = new ArrayList<>();
		int depth = 0;
		while (true) {
			Token token = in.poll();
			if (token == null) {
				throw new PackError(name.file(), name.line(), "macro '" + name.text() + "': ')' is missing");
			}
			if (depth == 0 && token.is(")")) {
				break;
			}
			if (depth == 0 && token.is(",")) {
				arguments.add(argument);
				argument = new ArrayList<>();
				continue;
			}
			depth += token.is("(") ? 1 : token.is(")") ? -1 : 0;
			argument.add(token);
		}
		if (!arguments.isEmpty() || !argument.isEmpty() || macro.parameters.size() == 1) {
			arguments.add(argument);
		}
		if (arguments.size() != macro.parameters.size()) {
			throw new PackError(name.file(), name.line(), "macro '" + name.text() + "' takes " + macro.parameters.size() + " arguments, not " + arguments.size());
		}
		return arguments;
	}

	private List<Token> substitute(Macro macro, List<List<Token>> arguments) throws PackError {
		List<Token> out = new ArrayList<>();
		List<Token> body = macro.body;
		for (int i = 0; i < body.size(); i++) {
			Token token = body.get(i);
			if (token.is("##") && !out.isEmpty() && i + 1 < body.size()) {
				Token right = body.get(++i);
				int parameter = macro.parameters.indexOf(right.text());
				List<Token> pasted = parameter < 0 ? List.of(right) : arguments.get(parameter);
				if (!pasted.isEmpty()) {
					Token left = out.removeLast();
					out.add(new Token(left.kind(), left.text() + pasted.getFirst().text(), left.space(), left.file(), left.line()));
					out.addAll(pasted.subList(1, pasted.size()));
				}
				continue;
			}
			int parameter = token.word() ? macro.parameters.indexOf(token.text()) : -1;
			if (parameter < 0) {
				out.add(token);
				continue;
			}
			List<Token> argument = arguments.get(parameter);
			if (i + 1 >= body.size() || !body.get(i + 1).is("##")) {
				List<Token> expanded = new ArrayList<>();
				expand(argument, expanded);
				argument = expanded;
			}
			for (int k = 0; k < argument.size(); k++) {
				Token part = argument.get(k);
				out.add(k == 0 ? part.at(part, token.space(), part.hidden()) : part);
			}
		}
		return out;
	}

	private boolean condition(SourceFile file, Line line) throws PackError {
		List<Token> tokens = new ArrayList<>();
		List<Token> given = line.tokens();
		for (int i = 0; i < given.size(); i++) {
			Token token = given.get(i);
			if (token.is("defined")) {
				boolean bracket = i + 1 < given.size() && given.get(i + 1).is("(");
				int name = bracket ? i + 2 : i + 1;
				if (name >= given.size()) {
					throw new PackError(file.path(), line.number(), "'defined' needs a name");
				}
				tokens.add(new Token(Token.Kind.NUMBER, this.macros.containsKey(given.get(name).text()) ? "1" : "0", true, token.file(), token.line()));
				i = bracket ? name + 1 : name;
			} else {
				tokens.add(token);
			}
		}
		List<Token> expanded = new ArrayList<>();
		expand(tokens, expanded);
		try {
			return new Condition(expanded).value() != 0.0;
		} catch (IllegalArgumentException e) {
			throw new PackError(file.path(), line.number(), "#" + line.directive() + ": " + e.getMessage());
		}
	}

	static double number(Token token) {
		String text = token.text();
		try {
			if (text.startsWith("0x") || text.startsWith("0X")) {
				return Long.parseLong(text.substring(2).replaceAll("[uUlL]+$", ""), 16);
			}
			return Double.parseDouble(text.replaceAll("[uUlLfF]+$", ""));
		} catch (NumberFormatException e) {
			throw new IllegalArgumentException("'" + text + "' is no number");
		}
	}

	/** The expression of an {@code #if}. Numbers may have a point: drivers refuse that, but options of packs are compared so. */
	private static final class Condition {
		private static final List<List<String>> LEVELS = List.of(List.of("||"), List.of("^^"), List.of("&&"), List.of("|"), List.of("^"), List.of("&"), List.of("==", "!="),
			List.of("<", ">", "<=", ">="), List.of("<<", ">>"), List.of("+", "-"), List.of("*", "/", "%"));

		private final List<Token> tokens;
		private int at;

		Condition(List<Token> tokens) {
			this.tokens = tokens;
		}

		double value() {
			if (this.tokens.isEmpty()) {
				throw new IllegalArgumentException("needs a condition");
			}
			double value = level(0);
			// drivers warn about text after the condition and go on
			return value;
		}

		private double level(int level) {
			if (level == LEVELS.size()) {
				return unary();
			}
			double left = level(level + 1);
			while (this.at < this.tokens.size() && LEVELS.get(level).contains(this.tokens.get(this.at).text())) {
				String sign = this.tokens.get(this.at++).text();
				double right = level(level + 1);
				left = apply(sign, left, right);
			}
			return left;
		}

		private static double apply(String sign, double a, double b) {
			return switch (sign) {
				case "||" -> a != 0 || b != 0 ? 1 : 0;
				case "^^" -> a != 0 ^ b != 0 ? 1 : 0;
				case "&&" -> a != 0 && b != 0 ? 1 : 0;
				case "|" -> (long) a | (long) b;
				case "^" -> (long) a ^ (long) b;
				case "&" -> (long) a & (long) b;
				case "==" -> a == b ? 1 : 0;
				case "!=" -> a != b ? 1 : 0;
				case "<" -> a < b ? 1 : 0;
				case ">" -> a > b ? 1 : 0;
				case "<=" -> a <= b ? 1 : 0;
				case ">=" -> a >= b ? 1 : 0;
				case "<<" -> (long) a << (long) b;
				case ">>" -> (long) a >> (long) b;
				case "+" -> a + b;
				case "-" -> a - b;
				case "*" -> a * b;
				case "/" -> b == 0 ? 0 : whole(a) && whole(b) ? (long) a / (long) b : a / b;
				default -> b == 0 ? 0 : (long) a % (long) b;
			};
		}

		private static boolean whole(double v) {
			return v == Math.rint(v);
		}

		private double unary() {
			if (this.at >= this.tokens.size()) {
				throw new IllegalArgumentException("the condition ends too early");
			}
			Token token = this.tokens.get(this.at++);
			switch (token.text()) {
				case "!":
					return unary() == 0 ? 1 : 0;
				case "-":
					return -unary();
				case "+":
					return unary();
				case "~":
					return ~(long) unary();
				case "(":
					double value = level(0);
					if (this.at >= this.tokens.size() || !this.tokens.get(this.at++).is(")")) {
						throw new IllegalArgumentException("')' is missing");
					}
					return value;
				default:
					break;
			}
			if (token.kind() == Token.Kind.NUMBER) {
				return number(token);
			}
			if (token.word()) {
				// an unknown name is 0, true and false are what they say
				if (this.at < this.tokens.size() && this.tokens.get(this.at).is("(")) {
					throw new IllegalArgumentException("unknown macro '" + token.text() + "'");
				}
				return token.is("true") ? 1 : 0;
			}
			throw new IllegalArgumentException("'" + token.text() + "' does not belong here");
		}
	}
}
