package io.github.sn4rmy.lumaris.compat.legacy;

import io.github.sn4rmy.lumaris.pack.PackError;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** The entries of a {@code .properties} file of an old pack, in order. The files may have {@code #if} around their lines. */
record Properties(String file, List<Entry> entries) {
	record Entry(String key, String value, int line) {
		List<String> words() {
			return Arrays.stream(this.value.split("\\s+")).filter(word -> !word.isEmpty()).toList();
		}

		/** The key without {@code prefix}, null if it has another one. */
		@Nullable String after(String prefix) {
			return this.key.startsWith(prefix) ? this.key.substring(prefix.length()) : null;
		}
	}

	private static final Pattern KEY = Pattern.compile("^\\s*[a-zA-Z]+\\.[\\w./-]+\\s*=");
	private static final List<String> DIRECTIVES = List.of("if", "ifdef", "ifndef", "elif", "else", "endif", "define", "undef", "include", "error");

	/** Every line, whatever {@code #if} it is in: that is how the settings of the options screen are read. */
	static Properties plain(String file, String text) {
		return read(file, text.lines().toList(), null);
	}

	/** The lines whose conditions hold for these macros; macros in the values are replaced. */
	static Properties conditional(String file, String text, Map<String, String> macros) throws PackError {
		// the text of the lines that count, empty in place of the others so that the line numbers stay
		List<String> lines = text.lines().toList();
		StringBuilder directives = new StringBuilder();
		for (int i = 0; i < lines.size(); i++) {
			String line = lines.get(i).strip();
			directives.append(isDirective(line) ? line : "lumarisLine " + i).append('\n');
		}
		Preprocessor preprocessor = new Preprocessor((name, from, line) -> {
			throw new PackError(from, line, "#include does not work here");
		}, macros);
		Preprocessor.Result result = preprocessor.run(SourceFile.parse(file, directives.toString()), true);
		// packs forget an #endif at the end of these files, and get away with it
		boolean[] active = new boolean[lines.size()];
		for (int i = 0; i + 1 < result.tokens().size(); i++) {
			if (result.tokens().get(i).is("lumarisLine")) {
				active[(int) Preprocessor.number(result.tokens().get(i + 1))] = true;
			}
		}
		List<String> kept = new ArrayList<>();
		for (int i = 0; i < lines.size(); i++) {
			kept.add(active[i] ? lines.get(i) : "");
		}
		return read(file, kept, preprocessor.texts());
	}

	private static boolean isDirective(String line) {
		if (!line.startsWith("#")) {
			return false;
		}
		String word = line.substring(1).stripLeading().split("[^a-z]", 2)[0];
		return DIRECTIVES.contains(word);
	}

	private static Properties read(String file, List<String> lines, @Nullable Map<String, String> macros) {
		List<Entry> out = new ArrayList<>();
		for (int i = 0; i < lines.size(); i++) {
			String line = lines.get(i).strip();
			if (line.isEmpty() || line.startsWith("#") || line.startsWith("!")) {
				continue;
			}
			int number = i + 1;
			while (line.endsWith("\\")) {
				// a list may go on behind an #if, and packs leave empty lines and comments in the middle of one
				int next = i + 1;
				while (next < lines.size() && (lines.get(next).isBlank() || lines.get(next).strip().startsWith("#"))) {
					next++;
				}
				line = line.substring(0, line.length() - 1) + " ";
				if (next < lines.size() && !KEY.matcher(lines.get(next)).find()) {
					line += lines.get(next).strip();
					i = next;
				}
			}
			int end = 0;
			while (end < line.length() && line.charAt(end) != '=' && line.charAt(end) != ' ' && line.charAt(end) != '\t') {
				end++;
			}
			String key = line.substring(0, end);
			String value = line.substring(end).strip();
			value = value.startsWith("=") ? value.substring(1).strip() : value;
			out.add(new Entry(key, macros == null || key.startsWith("program.") ? value : replace(value, macros), number));
		}
		return new Properties(file, out);
	}

	/** Puts macros into a value: {@code size.buffer.colortex7 = SCALE SCALE}, {@code block.5 = tags_leaves}. */
	private static String replace(String value, Map<String, String> macros) {
		StringBuilder out = new StringBuilder();
		int from = 0;
		for (int i = 0; i <= value.length(); i++) {
			boolean part = i < value.length() && (Character.isLetterOrDigit(value.charAt(i)) || "_.:/-".indexOf(value.charAt(i)) >= 0);
			if (!part) {
				String word = value.substring(from, i);
				String text = macros.get(word);
				out.append(text != null && !text.isEmpty() ? text : word);
				if (i < value.length()) {
					out.append(value.charAt(i));
				}
				from = i + 1;
			}
		}
		return out.toString();
	}

	/** The last value of a key: a later line wins. */
	@Nullable String get(String key) {
		String found = null;
		for (Entry entry : this.entries) {
			if (entry.key.equals(key)) {
				found = entry.value;
			}
		}
		return found;
	}

	boolean flag(String key, boolean fallback) {
		String value = get(key);
		return value == null ? fallback : value.equals("true") || !value.equals("false") && fallback;
	}
}
