package io.github.sn4rmy.lumaris.shader;

import io.github.sn4rmy.lumaris.pack.PackDefinition;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Pass;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Program;
import io.github.sn4rmy.lumaris.pack.PackError;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Lets the shaders of a pass declare things by name, without numbers (docs/FORMAT.md §6): {@code uniform sampler2D lit;} gets the set and
 * binding of the pass's input 'lit', an image its storage format too, {@code out vec4 lit;} of a fragment shader the location of the
 * output 'lit', and what one stage hands to the next matches by name. Works on preprocessed text, where macros and includes are gone;
 * whatever has numbers already stays as it is.
 */
public final class ShaderNames {
	/** Bindings and locations of names the pass does not have: what a shader declares and does not use is no error. */
	private static final int UNKNOWN_BINDING = 60000;
	private static final int UNKNOWN_LOCATION = 4000;

	private static final Set<String> QUALIFIERS = Set.of("uniform", "buffer", "in", "out", "flat", "smooth", "noperspective", "centroid", "sample", "patch",
		"invariant", "precise", "const", "highp", "mediump", "lowp", "readonly", "writeonly", "coherent", "volatile", "restrict", "shared");
	private static final Set<String> STORAGE = Set.of("uniform", "buffer", "in", "out", "const", "shared");
	private static final Pattern TOKEN = Pattern.compile("\\G\\s*(?:layout\\s*\\(((?:[^()]|\\([^()]*\\))*)\\)|([A-Za-z_]\\w*))");
	private static final Pattern OPAQUE = Pattern.compile("[iu]?(sampler|image)\\w+");
	private static final Pattern IMAGE_PARAMETER = Pattern.compile("[(,]\\s*(?:(?:in|const|coherent|volatile|restrict|writeonly|highp|mediump|lowp)\\s+)*([iu]?image\\w+)\\s+\\w+\\s*[,)]");
	private static final Pattern DECLARATOR = Pattern.compile("\\s*([A-Za-z_]\\w*)\\s*((?:\\[[^]]*]\\s*)*)(?:=.*)?", Pattern.DOTALL);
	private static final Pattern DIMENSION = Pattern.compile("\\[([^]]*)]");
	private static final Pattern VECTOR = Pattern.compile("(?:float|int|uint|bool|double|[iubd]?vec([234]))");
	private static final Pattern MATRIX = Pattern.compile("(d?)mat([234])(?:x([234]))?");

	private record Bound(String name, int set, int binding, boolean compare, @Nullable String format, boolean readonly) {}

	/** A global declaration: {@code prefix} ends where the names start. {@code block}: the members, for an interface or storage block. */
	private record Declaration(int start, int end, String storage, List<String> layout, Set<String> qualifiers, String type, String typeDimensions, int names,
		@Nullable String block, List<String[]> declarators) {
		boolean numbered(String key) {
			return this.layout.stream().anyMatch(item -> item.matches("(?s)\\s*" + key + "\\s*=.*"));
		}

		/** The type of a pointer to a buffer, not a buffer. */
		boolean reference() {
			return this.layout.stream().anyMatch(item -> item.strip().equals("buffer_reference"));
		}
	}

	private record Edit(int start, int end, String text) {}

	private record Slots(int location, int count) {}

	private final String pass;
	final boolean repeated;
	/** The next program is a generated program of a world pass (docs/FORMAT.md §4.15): its shaders see LUMARIS_GENERATED. */
	boolean generated;
	/** The next program draws the land beyond the chunks: its shaders see LUMARIS_FAR and decode that land in terrainVertex(). */
	boolean far;
	/** The vertex shader is not going to draw, but to say where blocks are for rays: it sees LUMARIS_RAY_GEOMETRY. */
	boolean rayGeometry;
	private final List<Bound> samplers = new ArrayList<>();
	private final List<Bound> images = new ArrayList<>();
	private final List<Bound> buffers = new ArrayList<>();
	/** Shader name and resource of the colour outputs, by location. */
	private final List<String> outputs = new ArrayList<>();
	private final List<String> outputResources;
	private final Map<Long, String> unknown = new HashMap<>();

	/** Types of images that functions of the shader being resolved take. */
	private final Set<String> imageParameters = new HashSet<>();

	private @Nullable List<String> written;
	/** What the stage before wrote. */
	private Map<String, Slots> varyings = Map.of();
	private final Map<Integer, String> unknownVaryings = new HashMap<>();

	public ShaderNames(PackDefinition pack, Pass pass) {
		this.pass = pass.name();
		this.repeated = pass.repeat() != null;
		PackDefinition.Names names = pass.names();
		for (int i = 0; i < pass.inputs().size(); i++) {
			this.samplers.add(new Bound(names.inputs().get(i), 1, i, pass.inputs().get(i).compare(), null, true));
		}
		this.outputResources = pass.colorOutputs();
		for (int i = 0; i < pass.outputs().size(); i++) {
			PackDefinition.Resource resource = pack.resource(pass.outputs().get(i));
			if (pass.compute() != null) {
				this.images.add(new Bound(names.outputs().get(i), 2, i, false, resource.format().glsl(), false));
			} else if (this.outputResources.contains(pass.outputs().get(i))) {
				this.outputs.add(names.outputs().get(i));
			}
		}
		for (int i = 0; i < pass.storage().size(); i++) {
			PackDefinition.Storage storage = pass.storage().get(i);
			PackDefinition.Resource resource = pack.resource(storage.resource());
			Bound bound = new Bound(names.storage().get(i), 3, i, false, resource != null ? resource.format().glsl() : null, !storage.write());
			(resource != null ? this.images : this.buffers).add(bound);
		}
	}

	public void generated(boolean generated) {
		this.generated = generated;
	}

	public void far(boolean far) {
		this.far = far;
	}

	public void rayGeometry(boolean rayGeometry) {
		this.rayGeometry = rayGeometry;
	}

	/** Starts a program: its stages follow in pipeline order. */
	public ShaderNames program(@Nullable Program program) {
		this.written = program != null ? program.writes() : null;
		this.varyings = Map.of();
		this.unknown.clear();
		this.unknownVaryings.clear();
		return this;
	}

	/** The name behind a set and binding that {@link #resolve} made up, or null. */
	@Nullable String unknown(int set, int binding) {
		return this.unknown.get((long) set << 32 | binding);
	}

	/** The name behind an input location that {@link #resolve} made up, or null. */
	@Nullable String unknownVarying(int location) {
		return this.unknownVaryings.get(location);
	}

	/** Why a name is unknown, with what there is instead. */
	String explain(int set, String name) {
		if (set == 1) {
			return "the shader samples '" + name + "', but the pass has " + (this.samplers.isEmpty() ? "no inputs" : "only the inputs " + list(this.samplers));
		}
		if (PackDefinition.isWorldBuffer(name)) {
			return "the shader or a header in it reads '" + name + "', but the pass does not list it in its 'storage'";
		}
		List<Bound> bound = new ArrayList<>(this.images);
		bound.addAll(this.buffers);
		return "the shader uses '" + name + "', but " + (bound.isEmpty() ? "the pass has no images or buffers (they are listed in 'storage')"
			: "the pass has only " + list(bound) + " among its " + (this.images.stream().anyMatch(b -> b.set == 2) ? "outputs and storage" : "storage"));
	}

	private static String list(List<Bound> bound) {
		return String.join(", ", bound.stream().map(b -> "'" + b.name + "'").toList());
	}

	/** {@code text} with numbers for every global declaration that has none, or {@code text} itself if there is nothing to add. */
	String resolve(ShaderCompiler.Stage stage, String path, String text) throws PackError {
		this.imageParameters.clear();
		IMAGE_PARAMETER.matcher(text).results().forEach(parameter -> this.imageParameters.add(parameter.group(1)));
		Map<String, Integer> structs = new HashMap<>();
		List<Declaration> declarations = new ArrayList<>();
		for (int[] statement : statements(text)) {
			Declaration d = parse(text, statement[0], statement[1], structs);
			if (d != null) {
				declarations.add(d);
			}
		}
		Set<String> written = new HashSet<>();
		declarations.stream().filter(d -> d.storage.equals("out") && d.block == null).forEach(d -> written.addAll(names(d)));
		List<Edit> edits = new ArrayList<>();
		for (Declaration d : declarations) {
			if (d.storage.equals("uniform") && d.block == null && OPAQUE.matcher(d.type).matches() && !d.numbered("binding")) {
				// a file with the samplers of all passes is included by the pass that writes one of them: there the name is the output
				edits.add(each(text, d, name -> written.contains(name) && find(this.samplers, name) == null && find(this.images, name) == null ? null
					: opaque(d, name)));
			} else if (d.storage.equals("buffer") && d.block != null && !d.numbered("binding") && !d.reference()) {
				Bound bound = null;
				String[] names = d.declarators.isEmpty() ? new String[] {d.type} : new String[] {d.declarators.getFirst()[0], d.type};
				for (String name : names) {
					bound = bound != null ? bound : find(this.buffers, name);
				}
				edits.add(new Edit(d.start, d.start, layout(bound, 3, names[0], null, d)));
			}
		}
		if (stage != ShaderCompiler.Stage.COMPUTE) {
			stageInputs(stage, text, declarations, edits);
			if (stage == ShaderCompiler.Stage.FRAGMENT) {
				fragmentOutputs(path, text, declarations, edits);
			} else {
				stageOutputs(stage, text, declarations, structs, edits);
			}
		}
		if (edits.isEmpty()) {
			return text;
		}
		edits.sort((a, b) -> Integer.compare(a.start, b.start));
		StringBuilder out = new StringBuilder(text.length() + edits.size() * 40);
		int at = 0;
		for (Edit edit : edits) {
			out.append(text, at, edit.start).append(edit.text);
			at = edit.end;
		}
		return out.append(text, at, text.length()).toString();
	}

	private String opaque(Declaration d, String name) {
		if (d.type.contains("sampler")) {
			// the depths and the comparison of one shadow map may both be inputs under one name: the type tells which is meant
			boolean compare = d.type.endsWith("Shadow");
			Bound bound = this.samplers.stream().filter(b -> b.name.equals(name) && b.compare == compare).findFirst().orElse(find(this.samplers, name));
			return layout(bound, 1, name, null, d);
		}
		Bound bound = find(this.images, name);
		// a parameter has no format, and an image with one is of another type for the compiler
		boolean hasFormat = d.layout.stream().anyMatch(item -> !item.isBlank() && !item.contains("="))
			|| bound != null && d.qualifiers.contains("writeonly") && this.imageParameters.contains(d.type);
		return layout(bound, 3, name, hasFormat || bound == null ? null : bound.format, d);
	}

	private String layout(@Nullable Bound bound, int set, String name, @Nullable String format, Declaration d) {
		int binding;
		if (bound != null) {
			set = bound.set;
			binding = bound.binding;
		} else {
			binding = UNKNOWN_BINDING + this.unknown.size();
			this.unknown.put((long) set << 32 | binding, name);
		}
		// an image of an unknown name has no format to give it, and only writeonly ones go without
		boolean formatless = bound == null && set == 3 && d.type.contains("image") && d.layout.stream().allMatch(item -> item.isBlank() || item.contains("="));
		return "layout(set = " + set + ", binding = " + binding + (format != null ? ", " + format : formatless ? ", " + placeholder(d.type) : "") + ") "
			+ (bound != null && set == 3 && bound.readonly && !d.qualifiers.contains("readonly") ? "readonly " : "");
	}

	private static String placeholder(String type) {
		return type.startsWith("u") ? "r32ui" : type.startsWith("ii") ? "r32i" : "r32f";
	}

	private static @Nullable Bound find(List<Bound> bound, String name) {
		for (Bound b : bound) {
			if (b.name.equals(name)) {
				return b;
			}
		}
		return null;
	}

	private interface Layouts {
		/** Null leaves the declaration out. */
		@Nullable String of(String name);
	}

	/** The declaration with a layout for each of its names: several names become several declarations, on the same line. */
	private static Edit each(String text, Declaration d, Layouts layouts) {
		if (d.declarators.size() == 1) {
			String layout = layouts.of(d.declarators.getFirst()[0]);
			if (layout != null) {
				return new Edit(d.start, d.start, layout);
			}
		}
		String prefix = text.substring(d.start, d.names).replaceAll("\\s+", " ");
		StringBuilder out = new StringBuilder();
		for (String[] declarator : d.declarators) {
			String layout = d.declarators.size() == 1 ? null : layouts.of(declarator[0]);
			if (layout == null) {
				continue;
			}
			out.append(layout).append(prefix.strip()).append(' ').append(declarator[2].strip().replaceAll("\\s+", " ")).append("; ");
		}
		text.substring(d.start, d.end).chars().filter(c -> c == '\n').forEach(c -> out.append('\n'));
		return new Edit(d.start, d.end, out.toString());
	}

	private void stageInputs(ShaderCompiler.Stage stage, String text, List<Declaration> declarations, List<Edit> edits) {
		// vertex attributes come from Lumaris's headers
		if (stage == ShaderCompiler.Stage.VERTEX) {
			return;
		}
		for (Declaration d : declarations) {
			if (!d.storage.equals("in") || d.numbered("location")) {
				continue;
			}
			Layouts layouts = name -> {
				Slots slots = this.varyings.get(name);
				int location = slots != null ? slots.location : UNKNOWN_LOCATION + this.unknownVaryings.size();
				if (slots == null) {
					this.unknownVaryings.put(location, name);
				}
				return "layout(location = " + location + ") ";
			};
			edits.add(d.block != null ? new Edit(d.start, d.start, layouts.of(d.type)) : each(text, d, layouts));
		}
	}

	private void stageOutputs(ShaderCompiler.Stage stage, String text, List<Declaration> declarations, Map<String, Integer> structs, List<Edit> edits) {
		Map<String, Slots> out = new LinkedHashMap<>();
		Set<Integer> taken = new HashSet<>();
		List<Declaration> open = new ArrayList<>();
		for (Declaration d : declarations) {
			if (!d.storage.equals("out") || d.type.startsWith("gl_")) {
				continue;
			}
			if (!d.numbered("location")) {
				open.add(d);
				continue;
			}
			int location = number(d.layout, "location");
			for (String name : names(d)) {
				int count = slots(stage, d, name, structs);
				out.put(name, new Slots(location, count));
				for (int i = 0; i < Math.max(count, 1); i++) {
					taken.add(location + i);
				}
				location += Math.max(count, 1);
			}
		}
		for (Declaration d : open) {
			boolean known = names(d).stream().allMatch(name -> slots(stage, d, name, structs) > 0);
			if (!known) {
				// a size only the compiler can work out: it asks for a location itself
				continue;
			}
			Layouts layouts = name -> {
				int count = slots(stage, d, name, structs);
				int location = 0;
				while (!free(taken, location, count)) {
					location++;
				}
				for (int i = 0; i < count; i++) {
					taken.add(location + i);
				}
				out.put(name, new Slots(location, count));
				return "layout(location = " + location + ") ";
			};
			edits.add(d.block != null ? new Edit(d.start, d.start, layouts.of(d.type)) : each(text, d, layouts));
		}
		this.varyings = out;
	}

	private static boolean free(Set<Integer> taken, int location, int count) {
		for (int i = 0; i < count; i++) {
			if (taken.contains(location + i)) {
				return false;
			}
		}
		return true;
	}

	private static List<String> names(Declaration d) {
		return d.block != null ? List.of(d.type) : d.declarators.stream().map(declarator -> declarator[0]).toList();
	}

	private void fragmentOutputs(String path, String text, List<Declaration> declarations, List<Edit> edits) throws PackError {
		Set<Integer> free = new TreeSet<>();
		for (int i = 0; i < this.outputs.size(); i++) {
			if (this.written == null || this.written.contains(this.outputResources.get(i))) {
				free.add(i);
			}
		}
		List<Declaration> open = new ArrayList<>();
		List<String> unmatched = new ArrayList<>();
		for (Declaration d : declarations) {
			if (!d.storage.equals("out") || d.block != null) {
				continue;
			}
			if (d.numbered("location")) {
				free.remove(number(d.layout, "location"));
				continue;
			}
			open.add(d);
			for (String name : names(d)) {
				int location = this.outputs.indexOf(name);
				if (location < 0) {
					unmatched.add(name);
				} else {
					free.remove(location);
				}
			}
		}
		// the only output left over needs no name: a shader shared by the passes of a chain writes "color"
		Map<String, Integer> rest = new HashMap<>();
		if (unmatched.size() == 1 && free.size() == 1) {
			rest.put(unmatched.getFirst(), free.iterator().next());
		} else if (!unmatched.isEmpty()) {
			String name = unmatched.getFirst();
			throw new Declarations(path, text).at("\\bout\\b[^;]*\\b" + name + "\\b", "pass '" + this.pass + "': the fragment shader writes '" + name
				+ "', which is not one of the pass's outputs (" + (this.outputs.isEmpty() ? "it has no colour outputs" : String.join(", ", this.outputs)) + ")");
		}
		for (Declaration d : open) {
			edits.add(each(text, d, name -> "layout(location = " + rest.getOrDefault(name, this.outputs.indexOf(name)) + ") "));
		}
	}

	private static int number(List<String> layout, String key) {
		for (String item : layout) {
			Matcher m = Pattern.compile("\\s*" + key + "\\s*=\\s*(\\w+)\\s*").matcher(item);
			if (m.matches()) {
				try {
					return Integer.decode(m.group(1));
				} catch (NumberFormatException e) {
					return 0;
				}
			}
		}
		return 0;
	}

	/** How many locations a stage output takes, -1 if that cannot be told from the text. */
	private static int slots(ShaderCompiler.Stage stage, Declaration d, String name, Map<String, Integer> structs) {
		String dimensions = d.typeDimensions;
		int slots;
		if (d.block != null) {
			slots = members(d.block, structs);
			dimensions += d.declarators.isEmpty() ? "" : d.declarators.getFirst()[1];
		} else {
			slots = slots(d.type, structs);
			for (String[] declarator : d.declarators) {
				if (declarator[0].equals(name)) {
					dimensions = declarator[1] + dimensions;
				}
			}
		}
		// the first array of a tessellation control shader's outputs is one element per vertex
		return slots < 0 ? -1 : slots * count(dimensions, stage == ShaderCompiler.Stage.TESS_CONTROL && !d.qualifiers.contains("patch"));
	}

	private static int count(String dimensions, boolean skipFirst) {
		int count = 1;
		Matcher m = DIMENSION.matcher(dimensions);
		for (boolean first = true; m.find(); first = false) {
			if (first && skipFirst) {
				continue;
			}
			try {
				count *= Integer.decode(m.group(1).strip().replaceAll("[uU]$", ""));
			} catch (NumberFormatException e) {
				return -1;
			}
		}
		return count;
	}

	private static int slots(String type, Map<String, Integer> structs) {
		Matcher vector = VECTOR.matcher(type);
		if (vector.matches()) {
			return type.startsWith("dvec") && !type.endsWith("2") ? 2 : 1;
		}
		Matcher matrix = MATRIX.matcher(type);
		if (matrix.matches()) {
			int rows = Integer.parseInt(matrix.group(3) != null ? matrix.group(3) : matrix.group(2));
			return Integer.parseInt(matrix.group(2)) * (matrix.group(1).isEmpty() || rows == 2 ? 1 : 2);
		}
		return structs.getOrDefault(type, -1);
	}

	private static int members(String body, Map<String, Integer> structs) {
		int sum = 0;
		for (String member : body.replaceAll("(?m)^\\s*#.*$", "").split(";")) {
			if (member.isBlank()) {
				continue;
			}
			Declaration d = parse(member + ";", 0, member.length() + 1, structs);
			if (d == null || d.block != null) {
				return -1;
			}
			int slots = slots(d.type, structs);
			for (String[] declarator : d.declarators) {
				int count = count(declarator[1] + d.typeDimensions, false);
				if (slots < 0 || count < 0) {
					return -1;
				}
				sum += slots * count;
			}
		}
		return sum;
	}

	/** Start and end of every global statement that ends in a semicolon: declarations, but not functions and directives. */
	private static List<int[]> statements(String text) {
		List<int[]> out = new ArrayList<>();
		int depth = 0;
		int start = -1;
		boolean function = false;
		char last = 0;
		boolean lineStart = true;
		for (int i = 0; i < text.length(); i++) {
			char c = text.charAt(i);
			if (c == '\n') {
				lineStart = true;
				continue;
			}
			if (Character.isWhitespace(c)) {
				continue;
			}
			if (c == '#' && lineStart) {
				int end = text.indexOf('\n', i);
				i = (end < 0 ? text.length() : end) - 1;
				continue;
			}
			lineStart = false;
			if (start < 0) {
				start = i;
				last = 0;
			}
			if (c == '(' || c == '[' || c == '{') {
				if (c == '{' && depth == 0) {
					function = last == ')';
				}
				depth++;
			} else if (c == ')' || c == ']' || c == '}') {
				depth--;
				if (c == '}' && depth == 0 && function) {
					start = -1;
					function = false;
					continue;
				}
			} else if (c == ';' && depth == 0) {
				out.add(new int[] {start, i + 1});
				start = -1;
				continue;
			}
			if (depth == 0) {
				last = c;
			}
		}
		return out;
	}

	/** The declaration in {@code text} from {@code start} to its semicolon, or null if it is none this class cares about. Notes structs. */
	private static @Nullable Declaration parse(String text, int start, int end, Map<String, Integer> structs) {
		Matcher token = TOKEN.matcher(text).region(start, end);
		List<String> layout = new ArrayList<>();
		Set<String> qualifiers = new HashSet<>();
		String storage = "";
		String type = null;
		int at = start;
		while (type == null && token.find()) {
			at = token.end();
			if (token.group(1) != null) {
				layout.addAll(Arrays.asList(token.group(1).split(",")));
			} else if (QUALIFIERS.contains(token.group(2))) {
				qualifiers.add(token.group(2));
				storage = STORAGE.contains(token.group(2)) ? token.group(2) : storage;
			} else {
				type = token.group(2);
			}
		}
		if (type == null) {
			return null;
		}
		if (type.equals("struct")) {
			Matcher struct = Pattern.compile("\\s*([A-Za-z_]\\w*)\\s*\\{([^{}]*)}").matcher(text).region(at, end);
			if (struct.lookingAt()) {
				structs.put(struct.group(1), members(struct.group(2), structs));
			}
			return null;
		}
		String rest = text.substring(at, end - 1);
		String block = null;
		StringBuilder typeDimensions = new StringBuilder();
		Matcher dimension = Pattern.compile("\\G\\s*\\[[^]]*]").matcher(rest);
		int names = 0;
		while (dimension.find()) {
			typeDimensions.append(dimension.group());
			names = dimension.end();
		}
		if (rest.stripLeading().startsWith("{")) {
			int close = rest.lastIndexOf('}');
			block = rest.substring(rest.indexOf('{') + 1, close);
			names = close + 1;
		}
		List<String[]> declarators = new ArrayList<>();
		for (String part : split(rest.substring(names))) {
			Matcher m = DECLARATOR.matcher(part);
			if (m.matches()) {
				declarators.add(new String[] {m.group(1), m.group(2), part});
			} else if (!part.isBlank()) {
				return null;
			}
		}
		if (declarators.isEmpty() && block == null) {
			return null;
		}
		return new Declaration(start, end, storage, layout, qualifiers, type, typeDimensions.toString(), at + names, block, declarators);
	}

	/** Splits at the commas that are not inside brackets. */
	private static List<String> split(String names) {
		List<String> out = new ArrayList<>();
		int depth = 0;
		int start = 0;
		for (int i = 0; i < names.length(); i++) {
			switch (names.charAt(i)) {
				case '(', '[', '{' -> depth++;
				case ')', ']', '}' -> depth--;
				case ',' -> {
					if (depth == 0) {
						out.add(names.substring(start, i));
						start = i + 1;
					}
				}
				default -> {
				}
			}
		}
		out.add(names.substring(start));
		return out;
	}
}
