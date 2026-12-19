package io.github.sn4rmy.lumaris.pack;

import org.jspecify.annotations.Nullable;

/**
 * An error in a pack, with the file and line it comes from when known.
 */
public class PackError extends Exception {
	private final @Nullable String file;
	private final int line;
	private final String detail;

	public PackError(@Nullable String file, int line, String detail) {
		super(format(file, line, detail));
		this.file = file;
		this.line = line;
		this.detail = detail;
	}

	public PackError(@Nullable String file, String detail) {
		this(file, 0, detail);
	}

	public PackError(String detail, Throwable cause) {
		super(detail, cause);
		this.file = null;
		this.line = 0;
		this.detail = detail;
	}

	private static String format(@Nullable String file, int line, String detail) {
		if (file == null) {
			return detail;
		}
		return line > 0 ? file + ":" + line + ": " + detail : file + ": " + detail;
	}

	public @Nullable String file() {
		return this.file;
	}

	public int line() {
		return this.line;
	}

	public String detail() {
		return this.detail;
	}
}
