package io.github.sn4rmy.lumaris.pack;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * Minimal JSON parser that remembers the line of every value, so pack errors can point at a line. Comments and a comma after the last
 * entry are allowed: people write these files by hand.
 */
public final class Json {
	public sealed interface Value permits Obj, Arr, Str, Num, Bool, Null {
		int line();
	}

	public record Obj(Map<String, Value> fields, Map<String, Integer> keyLines, int line) implements Value {
		public @Nullable Value get(String field) {
			return this.fields.get(field);
		}

		public boolean has(String field) {
			return this.fields.containsKey(field);
		}
	}

	public record Arr(List<Value> items, int line) implements Value {}

	public record Str(String value, int line) implements Value {}

	public record Num(double value, boolean integral, int line) implements Value {}

	public record Bool(boolean value, int line) implements Value {}

	public record Null(int line) implements Value {}

	/** The parser calls itself for every level; pack.json needs about 6. */
	private static final int MAX_DEPTH = 64;

	private final String file;
	private final String text;
	private int pos;
	private int line = 1;
	private int depth;

	private Json(String file, String text) {
		this.file = file;
		this.text = text;
	}

	public static Value parse(String file, String text) throws PackError {
		Json parser = new Json(file, text);
		parser.skipWhitespace();
		Value value = parser.readValue();
		parser.skipWhitespace();
		if (parser.pos < text.length()) {
			throw parser.error("unexpected content after the end of the JSON value");
		}
		return value;
	}

	private PackError error(String message) {
		return new PackError(this.file, this.line, message);
	}

	private void skipWhitespace() throws PackError {
		while (this.pos < this.text.length()) {
			char c = this.text.charAt(this.pos);
			if (c == '\n') {
				this.line++;
				this.pos++;
			} else if (c == ' ' || c == '\t' || c == '\r') {
				this.pos++;
			} else if (this.text.startsWith("//", this.pos)) {
				int end = this.text.indexOf('\n', this.pos);
				this.pos = end < 0 ? this.text.length() : end;
			} else if (this.text.startsWith("/*", this.pos)) {
				int end = this.text.indexOf("*/", this.pos + 2);
				if (end < 0) {
					throw error("the comment that starts here has no end");
				}
				this.line += (int) this.text.substring(this.pos, end).chars().filter(x -> x == '\n').count();
				this.pos = end + 2;
			} else {
				break;
			}
		}
	}

	private Value readValue() throws PackError {
		if (this.pos >= this.text.length()) {
			throw error("unexpected end of file");
		}
		char c = this.text.charAt(this.pos);
		int startLine = this.line;
		return switch (c) {
			case '{', '[' -> {
				if (++this.depth > MAX_DEPTH) {
					throw error("nested more than " + MAX_DEPTH + " levels deep");
				}
				Value value = c == '{' ? readObject() : readArray();
				this.depth--;
				yield value;
			}
			case '"' -> new Str(readString(), startLine);
			case 't' -> readLiteral("true", new Bool(true, startLine));
			case 'f' -> readLiteral("false", new Bool(false, startLine));
			case 'n' -> readLiteral("null", new Null(startLine));
			default -> {
				if (c == '-' || (c >= '0' && c <= '9')) {
					yield readNumber();
				}
				throw error("unexpected character '" + c + "'");
			}
		};
	}

	private Value readLiteral(String word, Value value) throws PackError {
		if (!this.text.startsWith(word, this.pos)) {
			throw error("invalid literal, expected '" + word + "'");
		}
		this.pos += word.length();
		return value;
	}

	private Obj readObject() throws PackError {
		int startLine = this.line;
		this.pos++;
		Map<String, Value> fields = new LinkedHashMap<>();
		Map<String, Integer> keyLines = new LinkedHashMap<>();
		skipWhitespace();
		if (peek() == '}') {
			this.pos++;
			return new Obj(fields, keyLines, startLine);
		}
		while (true) {
			skipWhitespace();
			if (peek() == '}') {
				this.pos++;
				return new Obj(fields, keyLines, startLine);
			}
			if (peek() != '"') {
				throw error("expected a field name in quotes");
			}
			int keyLine = this.line;
			String key = readString();
			if (fields.containsKey(key)) {
				throw error("duplicate field '" + key + "'");
			}
			skipWhitespace();
			expect(':');
			skipWhitespace();
			fields.put(key, readValue());
			keyLines.put(key, keyLine);
			skipWhitespace();
			char c = peek();
			this.pos++;
			if (c == '}') {
				return new Obj(fields, keyLines, startLine);
			}
			if (c != ',') {
				throw error("expected ',' or '}' in object");
			}
		}
	}

	private Arr readArray() throws PackError {
		int startLine = this.line;
		this.pos++;
		List<Value> items = new ArrayList<>();
		skipWhitespace();
		if (peek() == ']') {
			this.pos++;
			return new Arr(items, startLine);
		}
		while (true) {
			skipWhitespace();
			if (peek() == ']') {
				this.pos++;
				return new Arr(items, startLine);
			}
			items.add(readValue());
			skipWhitespace();
			char c = peek();
			this.pos++;
			if (c == ']') {
				return new Arr(items, startLine);
			}
			if (c != ',') {
				throw error("expected ',' or ']' in array");
			}
		}
	}

	private String readString() throws PackError {
		this.pos++;
		StringBuilder sb = new StringBuilder();
		while (true) {
			if (this.pos >= this.text.length()) {
				throw error("unterminated string");
			}
			char c = this.text.charAt(this.pos++);
			if (c == '"') {
				return sb.toString();
			}
			if (c == '\n') {
				throw error("line break inside a string");
			}
			if (c == '\\') {
				if (this.pos >= this.text.length()) {
					throw error("unterminated string");
				}
				char e = this.text.charAt(this.pos++);
				switch (e) {
					case '"', '\\', '/' -> sb.append(e);
					case 'b' -> sb.append('\b');
					case 'f' -> sb.append('\f');
					case 'n' -> sb.append('\n');
					case 'r' -> sb.append('\r');
					case 't' -> sb.append('\t');
					case 'u' -> {
						if (this.pos + 4 > this.text.length()) {
							throw error("invalid \\u escape");
						}
						try {
							sb.append((char) Integer.parseInt(this.text.substring(this.pos, this.pos + 4), 16));
						} catch (NumberFormatException ex) {
							throw error("invalid \\u escape");
						}
						this.pos += 4;
					}
					default -> throw error("invalid escape '\\" + e + "'");
				}
			} else {
				sb.append(c);
			}
		}
	}

	private Num readNumber() throws PackError {
		int start = this.pos;
		int startLine = this.line;
		if (peek() == '-') {
			this.pos++;
		}
		boolean integral = true;
		while (this.pos < this.text.length()) {
			char c = this.text.charAt(this.pos);
			if (c >= '0' && c <= '9') {
				this.pos++;
			} else if (c == '.' || c == 'e' || c == 'E' || c == '+' || c == '-') {
				integral = false;
				this.pos++;
			} else {
				break;
			}
		}
		String number = this.text.substring(start, this.pos);
		try {
			return new Num(Double.parseDouble(number), integral, startLine);
		} catch (NumberFormatException e) {
			throw error("invalid number '" + number + "'");
		}
	}

	private char peek() throws PackError {
		if (this.pos >= this.text.length()) {
			throw error("unexpected end of file");
		}
		return this.text.charAt(this.pos);
	}

	private void expect(char c) throws PackError {
		if (peek() != c) {
			throw error("expected '" + c + "'");
		}
		this.pos++;
	}
}
