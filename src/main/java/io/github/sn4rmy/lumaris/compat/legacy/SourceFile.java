package io.github.sn4rmy.lumaris.compat.legacy;

import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** A shader file cut into lines of tokens. Comments are kept beside the code: old packs put settings into them. */
record SourceFile(String path, List<Line> lines) {
	/**
	 * @param directive the word after {@code #}, "" for a lone {@code #}, null for code; {@code tokens} are then what follows it
	 * @param rest the text after the directive's word, for {@code #include} and {@code #error}
	 */
	record Line(int number, @Nullable String directive, String rest, List<Token> tokens, List<String> comments) {}

	private static final String[] LONG_SIGNS = {"<<=", ">>=", "<<", ">>", "++", "--", "&&", "||", "^^", "==", "!=", "<=", ">=", "+=", "-=", "*=", "/=", "%=", "&=",
		"|=", "^=", "##"};

	static SourceFile parse(String path, String text) {
		return new Reader(path, text).read();
	}

	/** The tokens of one line of text that is no directive. */
	static List<Token> tokens(String text) {
		List<Token> out = new ArrayList<>();
		for (Line line : parse("", text.startsWith("#") ? " " + text : text).lines) {
			out.addAll(line.tokens);
		}
		return out;
	}

	private static final class Reader {
		private final String path;
		private final String text;
		private final List<Line> lines = new ArrayList<>();
		private int at;
		private int line = 1;

		Reader(String path, String text) {
			this.path = path;
			this.text = text;
		}

		SourceFile read() {
			while (this.at < this.text.length()) {
				readLine();
			}
			return new SourceFile(this.path, this.lines);
		}

		private char peek(int ahead) {
			int i = this.at + ahead;
			return i < this.text.length() ? this.text.charAt(i) : '\0';
		}

		/** The length of a backslash with the line break it hides, 0 if there is none here. */
		private int continuation() {
			if (peek(0) != '\\') {
				return 0;
			}
			// spaces after the backslash are a common slip and harmless
			int i = 1;
			while (peek(i) == ' ' || peek(i) == '\t') {
				i++;
			}
			return peek(i) == '\n' ? i + 1 : peek(i) == '\r' && peek(i + 1) == '\n' ? i + 2 : 0;
		}

		private void readLine() {
			int number = this.line;
			List<Token> tokens = new ArrayList<>();
			List<String> comments = new ArrayList<>();
			String directive = null;
			StringBuilder rest = new StringBuilder();
			boolean space = false;
			boolean hash = false;
			while (this.at < this.text.length()) {
				char c = peek(0);
				int hiddenBreak = continuation();
				if (hiddenBreak > 0) {
					this.at += hiddenBreak;
					this.line++;
					space = true;
					continue;
				}
				if (c == '\n') {
					this.at++;
					this.line++;
					break;
				}
				if (c == '/' && peek(1) == '/') {
					int from = this.at;
					while (this.at < this.text.length() && peek(0) != '\n') {
						int more = continuation();
						this.line += more > 0 ? 1 : 0;
						this.at += Math.max(1, more);
					}
					comments.add(this.text.substring(from + 2, this.at));
					space = true;
					continue;
				}
				if (c == '/' && peek(1) == '*') {
					int end = this.text.indexOf("*/", this.at + 2);
					String comment = this.text.substring(this.at + 2, end < 0 ? this.text.length() : end);
					comments.add(comment);
					this.line += (int) comment.chars().filter(ch -> ch == '\n').count();
					this.at = end < 0 ? this.text.length() : end + 2;
					space = true;
					continue;
				}
				if (c <= ' ' || c == '\uFEFF' || c == '\u00A0') {
					this.at++;
					space = true;
					rest.append(' ');
					continue;
				}
				if (c == '#' && tokens.isEmpty() && !hash && peek(1) != '#') {
					hash = true;
					directive = "";
					this.at++;
					continue;
				}
				Token token = token(space);
				space = false;
				if (hash && directive.isEmpty() && token.word()) {
					directive = token.text();
					rest.setLength(0);
				} else {
					tokens.add(token);
					rest.append(token.text());
				}
			}
			if (directive != null || !tokens.isEmpty() || !comments.isEmpty()) {
				this.lines.add(new Line(number, directive, rest.toString().strip(), tokens, comments));
			}
		}

		private Token token(boolean space) {
			char c = peek(0);
			int from = this.at;
			Token.Kind kind;
			if (Character.isLetter(c) || c == '_') {
				kind = Token.Kind.WORD;
				while (Character.isLetterOrDigit(peek(0)) || peek(0) == '_') {
					this.at++;
				}
			} else if (c >= '0' && c <= '9' || c == '.' && peek(1) >= '0' && peek(1) <= '9') {
				kind = Token.Kind.NUMBER;
				boolean hex = c == '0' && (peek(1) == 'x' || peek(1) == 'X');
				while (Character.isLetterOrDigit(peek(0)) || peek(0) == '.' || peek(0) == '_'
					|| !hex && (peek(0) == '+' || peek(0) == '-') && (this.text.charAt(this.at - 1) == 'e' || this.text.charAt(this.at - 1) == 'E')) {
					this.at++;
				}
			} else {
				kind = Token.Kind.SIGN;
				this.at++;
				for (String sign : LONG_SIGNS) {
					if (this.text.startsWith(sign, from)) {
						this.at = from + sign.length();
						break;
					}
				}
			}
			return new Token(kind, this.text.substring(from, this.at), space, this.path, this.line);
		}
	}
}
