package io.github.sn4rmy.lumaris.shader;

import io.github.sn4rmy.lumaris.pack.PackError;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds the file and line of a declaration in a preprocessed shader (macros and includes expanded, {@code #line} directives kept). Only
 * used to word an error: SPIR-V does not say where things were declared.
 */
final class Declarations {
	private static final Pattern LINE = Pattern.compile("\\s*#line\\s+(\\d+)(?:\\s+\"([^\"]*)\")?.*");
	private static final Pattern LAYOUT = Pattern.compile("\\blayout\\s*\\(([^)]*)\\)([^;{=]*)");

	private final String mainFile;
	private final StringBuilder code = new StringBuilder();
	/** For each line of {@link #code}: where it starts there, its file and its line number. */
	private final List<Integer> starts = new ArrayList<>();
	private final List<String> files = new ArrayList<>();
	private final List<Integer> numbers = new ArrayList<>();

	Declarations(String mainFile, String preprocessed) {
		this.mainFile = mainFile;
		String file = mainFile;
		int number = 1;
		for (String text : preprocessed.split("\n", -1)) {
			Matcher line = LINE.matcher(text);
			if (line.matches()) {
				number = Integer.parseInt(line.group(1));
				file = line.group(2) != null ? line.group(2) : file;
				continue;
			}
			this.starts.add(this.code.length());
			this.files.add(file);
			this.numbers.add(number++);
			this.code.append(text).append('\n');
		}
	}

	/** An error at the variable with this set and binding. */
	PackError atBinding(int set, int binding, String message) {
		return atLayout(message, "", "set", set, "binding", binding);
	}

	/** An error at the stage input or output ({@code direction} "in" or "out") with this location. */
	PackError atLocation(String direction, int location, String message) {
		return atLayout(message, direction, "location", location, "location", location);
	}

	/** An error at the first match of {@code pattern}, or at the shader as a whole. */
	PackError at(String pattern, String message) {
		Matcher m = Pattern.compile(pattern).matcher(this.code);
		return m.find() ? error(m.start(), message) : new PackError(this.mainFile, message);
	}

	private PackError atLayout(String message, String qualifier, String key1, int value1, String key2, int value2) {
		Matcher m = LAYOUT.matcher(this.code);
		while (m.find()) {
			if (value(m.group(1), key1) == value1 && value(m.group(1), key2) == value2
				&& (qualifier.isEmpty() || Pattern.compile("\\b" + qualifier + "\\b").matcher(m.group(2)).find())) {
				return error(m.start(), message);
			}
		}
		return new PackError(this.mainFile, message);
	}

	/** The number given to a layout qualifier, -1 if there is none or it is not a plain number. Only 'set' may be left out, for 0. */
	private static int value(String layout, String key) {
		Matcher m = Pattern.compile("\\b" + key + "\\s*=\\s*([^,]*)").matcher(layout);
		if (!m.find()) {
			return key.equals("set") ? 0 : -1;
		}
		try {
			return Integer.decode(m.group(1).strip());
		} catch (NumberFormatException e) {
			return -1;
		}
	}

	private PackError error(int position, String message) {
		int i = this.starts.size() - 1;
		while (this.starts.get(i) > position) {
			i--;
		}
		return new PackError(this.files.get(i), this.numbers.get(i), message);
	}
}
