package io.github.sn4rmy.lumaris.compat.legacy;

import org.jspecify.annotations.Nullable;

/**
 * A piece of shader text. {@code space}: there was white space in front of it. {@code hidden}: the macros it came out of, which must not
 * expand it again.
 */
record Token(Kind kind, String text, boolean space, String file, int line, @Nullable Hidden hidden) {
	enum Kind { WORD, NUMBER, SIGN }

	record Hidden(String macro, @Nullable Hidden rest) {
		static boolean contains(@Nullable Hidden hidden, String macro) {
			for (Hidden at = hidden; at != null; at = at.rest) {
				if (at.macro.equals(macro)) {
					return true;
				}
			}
			return false;
		}
	}

	Token(Kind kind, String text, boolean space, String file, int line) {
		this(kind, text, space, file, line, null);
	}

	boolean is(String text) {
		return this.text.equals(text);
	}

	boolean word() {
		return this.kind == Kind.WORD;
	}

	Token with(String text) {
		return new Token(this.kind, text, this.space, this.file, this.line, this.hidden);
	}

	Token at(Token place, boolean space, @Nullable Hidden hidden) {
		return new Token(this.kind, this.text, space, place.file, place.line, hidden);
	}

	@Override
	public String toString() {
		return this.text;
	}
}
