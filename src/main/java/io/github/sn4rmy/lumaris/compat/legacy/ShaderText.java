package io.github.sn4rmy.lumaris.compat.legacy;

import io.github.sn4rmy.lumaris.LumarisClient;
import io.github.sn4rmy.lumaris.shader.ShaderCompiler.Stage;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** One shader of an old pack taken apart: what it declares at the top level, and the rest of its code with words that mean something else today renamed. */
final class ShaderText {
	/** Our names for things that had a {@code gl_} name, and for words of the pack that GLSL 460 keeps for itself. */
	static final String PREFIX = "glold_";

	/** {@code dimensions}: "[4]", or empty. */
	record Variable(String name, String type, String dimensions, Set<String> qualifiers, Map<String, String> layout) {}

	/** @param block the text between the braces */
	record Block(String name, @Nullable String instance, int binding, List<Token> body, List<Token> dimensions, Set<String> qualifiers) {}

	private static final Set<String> QUALIFIERS = Set.of("uniform", "buffer", "in", "out", "inout", "varying", "attribute", "const", "shared", "flat", "smooth", "noperspective",
		"centroid", "sample", "patch", "invariant", "precise", "readonly", "writeonly", "coherent", "volatile", "restrict");
	/** Kept back by every GLSL, though the drivers of OpenGL let packs use some of them. */
	private static final Set<String> RESERVED = Set.of("filter", "input", "output", "common", "partition", "active", "half", "fixed", "superp", "goto", "inline", "noinline", "public",
		"static", "extern", "external", "interface", "long", "short", "unsigned", "class", "union", "enum", "typedef", "template", "this", "asm", "cast", "namespace", "using",
		"sizeof", "resource", "sampler", "samplerShadow", "subpassInput");
	/** Qualifiers since GLSL 400 to 430: before that they were free, and still are where no word follows. */
	private static final Set<String> LATE = Set.of("sample", "buffer", "shared", "patch", "precise", "smooth", "coherent", "volatile", "restrict", "readonly", "writeonly", "subroutine");
	/** They say nothing on a computer, but functions that differ in them only are an error. */
	private static final Set<String> PRECISION = Set.of("highp", "mediump", "lowp");
	/** Types of Vulkan's GLSL that were functions or nothing before. */
	private static final Pattern VULKAN_TYPE = Pattern.compile("[iu]?texture([123]D|Cube|Buffer)(MS)?(Array)?");
	/** Names at the top level of Lumaris's own headers. */
	private static final Set<String> OURS = Set.of("frame", "terrain", "terrainVertex", "terrainAtlas", "terrainLightmap", "terrainAlphaCutout", "entityTexture", "entityOverlayTexture",
		"entityLightmap", "entityNormalMap", "entitySpecularMap", "entityPass", "entityVertex", "entityAlphaCutout", "gameTexture", "gameLightmap", "gamePass", "gameDraw", "gameVertex", "gameElement", "gameHas", "biomeWeight");
	private static final Map<String, String> FUNCTIONS = Map.ofEntries(Map.entry("texture2D", "texture"), Map.entry("texture3D", "texture"), Map.entry("texture1D", "texture"),
		Map.entry("texture2DLod", "textureLod"), Map.entry("texture3DLod", "textureLod"), Map.entry("texture2DLodEXT", "textureLod"), Map.entry("texture2DGrad", "textureGrad"),
		Map.entry("texture2DGradARB", "textureGrad"), Map.entry("texture2DGradEXT", "textureGrad"), Map.entry("texture2DProj", "textureProj"),
		Map.entry("texture2DProjLod", "textureProjLod"), Map.entry("texelFetch2D", "texelFetch"), Map.entry("texelFetch3D", "texelFetch"),
		Map.entry("textureSize2D", "textureSize"), Map.entry("texture2DOffset", "textureOffset"), Map.entry("texture2DLodOffset", "textureLodOffset"),
		Map.entry("shadow2D", PREFIX + "shadow2D"), Map.entry("shadow2DLod", PREFIX + "shadow2DLod"), Map.entry("shadow2DProj", PREFIX + "shadow2DProj"),
		Map.entry("ftransform", PREFIX + "ftransform"), Map.entry("EmitVertex", PREFIX + "emit"));
	/** Built-in names that mean the same in Vulkan GLSL. */
	private static final Set<String> KEPT = Set.of("gl_Position", "gl_PointSize", "gl_PointCoord", "gl_FrontFacing", "gl_WorkGroupID", "gl_WorkGroupSize", "gl_NumWorkGroups",
		"gl_LocalInvocationID", "gl_GlobalInvocationID", "gl_LocalInvocationIndex", "gl_HelperInvocation", "gl_SubgroupSize", "gl_SubgroupInvocationID", "gl_SubgroupID",
		"gl_NumSubgroups", "gl_Layer", "gl_ClipDistance", "gl_CullDistance", "gl_PrimitiveID", "gl_in", "gl_PrimitiveIDIn", "gl_InvocationID");
	static final Pattern OPAQUE = Pattern.compile("[iu]?(sampler|image)\\w+");
	private static final Pattern PLAIN = Pattern.compile("float|int|uint|bool|double|[iubd]?vec[234]|d?mat[234](x[234])?");
	private static final Pattern NUMBERED_OUTPUT = Pattern.compile("outColor(\\d+)");
	/** Settings with values that are no GLSL: {@code const int colortex0Format = RGBA16F;}. */
	private static final Pattern FORMAT_SETTING = Pattern.compile("\\w+Format");

	final Stage stage;
	final String path;
	final Preprocessor.Result source;
	/** Loose uniforms with plain types. */
	final Map<String, Variable> uniforms = new LinkedHashMap<>();
	/** Samplers and images. */
	final Map<String, Variable> opaque = new LinkedHashMap<>();
	final List<Block> buffers = new ArrayList<>();
	/** What it gets from the stage before, or the attributes of a vertex shader. */
	final Map<String, Variable> inputs = new LinkedHashMap<>();
	/** What it hands on. The outputs of a fragment shader are in {@link #colors}. */
	final Map<String, Variable> outputs = new LinkedHashMap<>();
	/** The outputs of a fragment shader by their number in its DRAWBUFFERS. */
	final Map<Integer, Variable> colors = new LinkedHashMap<>();
	/** Numbers of {@code gl_FragData} that are written. */
	final Set<Integer> fragData = new HashSet<>();
	/** Global constants, as text: the settings of a pack are among them. */
	final Map<String, String> constants = new HashMap<>();
	/** Every word of the code, after renaming. */
	final Set<String> words = new HashSet<>();
	/** The code that is left. */
	final List<Token> code = new ArrayList<>();

	private final Set<String> functions = new HashSet<>();
	/** Functions of the pack that have the name of a built-in one, with the types of their parameters. */
	private final Map<String, Set<String>> replaced = new LinkedHashMap<>();

	ShaderText(Stage stage, String path, Preprocessor.Result source) {
		this.stage = stage;
		this.path = path;
		this.source = source;
		findReplaced(source.tokens());
		List<Function> bodies = new ArrayList<>();
		for (List<Token> item : items(rename(source.tokens()))) {
			if (!declaration(item)) {
				String function = function(item);
				if (function != null) {
					bodies.add(new Function(function, this.code.size(), this.code.size() + item.size()));
				}
				this.code.addAll(item);
			}
		}
		dropUnused(bodies);
		for (Token token : this.code) {
			if (token.word()) {
				this.words.add(token.text());
			}
		}
		findFragData();
	}

	/** A function or its prototype in {@link #code}. */
	private record Function(String name, int from, int to) {}

	private static @Nullable String function(List<Token> item) {
		for (int i = 0; i < item.size(); i++) {
			if (item.get(i).is("(")) {
				return i > 1 && item.get(i - 1).word() && item.get(i - 2).word() && (item.getLast().is("}") || item.get(i + 1).word() || item.get(i + 1).is(")")) ? item.get(i - 1).text() : null;
			}
			if (item.get(i).is("=") || item.get(i).is("{")) {
				return null;
			}
		}
		return null;
	}

	/** Functions nobody calls go: packs have some with mistakes in them, and what only they read need not be there. */
	private void dropUnused(List<Function> functions) {
		Map<String, List<Function>> byName = new HashMap<>();
		functions.forEach(function -> byName.computeIfAbsent(function.name, name -> new ArrayList<>()).add(function));
		List<Token> outside = new ArrayList<>();
		int at = 0;
		for (Function function : functions) {
			outside.addAll(this.code.subList(at, function.from));
			at = function.to;
		}
		outside.addAll(this.code.subList(at, this.code.size()));
		Set<String> called = new HashSet<>(Set.of(PREFIX + "main"));
		List<String> open = new ArrayList<>(called);
		call(outside, byName, called, open);
		for (int i = 0; i < open.size(); i++) {
			for (Function function : byName.getOrDefault(open.get(i), List.of())) {
				call(this.code.subList(function.from, function.to), byName, called, open);
			}
		}
		for (int i = functions.size() - 1; i >= 0; i--) {
			Function function = functions.get(i);
			if (!called.contains(function.name)) {
				this.code.subList(function.from, function.to).clear();
			}
		}
	}

	private static void call(List<Token> code, Map<String, List<Function>> byName, Set<String> called, List<String> open) {
		for (Token token : code) {
			if (token.word() && byName.containsKey(token.text()) && called.add(token.text())) {
				open.add(token.text());
			}
		}
	}

	/** In {@link #code}, where a declaration was that is written anew: what follows is the name. */
	static final char MARK = '\1';

	private void mark(String name, Token place) {
		this.code.add(new Token(Token.Kind.SIGN, MARK + name, false, place.file(), place.line()));
	}

	/** Whether the pack uses this name of the newer versions of the game without declaring it, which Iris lets it do. */
	boolean assumes(String name) {
		if (!uses(name) || this.uniforms.containsKey(name) || this.inputs.containsKey(name) || this.outputs.containsKey(name)) {
			return false;
		}
		for (int i = 1; i < this.code.size(); i++) {
			if (this.code.get(i).is(name) && this.code.get(i - 1).word() && !this.code.get(i - 1).is("return")) {
				return false;
			}
		}
		return true;
	}

	boolean uses(String word) {
		return this.words.contains(word);
	}

	// ---------------------------------------------------------------- words

	private List<Token> rename(List<Token> tokens) {
		// a pack may have a function of its own with the name of an old built-in one
		for (int i = 1; i + 1 < tokens.size(); i++) {
			if (tokens.get(i + 1).is("(") && tokens.get(i).word() && tokens.get(i - 1).word() && !tokens.get(i - 1).is("return") && !tokens.get(i - 1).is("else")) {
				this.functions.add(tokens.get(i).text());
			}
		}
		List<Token> out = new ArrayList<>(tokens.size());
		for (int i = 0; i < tokens.size(); i++) {
			Token token = tokens.get(i);
			if (!token.word() || i > 0 && tokens.get(i - 1).is(".")) {
				out.add(token);
				continue;
			}
			if (PRECISION.contains(token.text())) {
				continue;
			}
			Token next = i + 1 < tokens.size() ? tokens.get(i + 1) : null;
			String text = token.text();
			String renamed = rename(text, next);
			if (text.equals("gl_TextureMatrix") && next != null && next.is("[")) {
				// an array in OpenGL, a function here
				int depth = 0;
				int close = i + 1;
				do {
					depth += tokens.get(close).is("[") ? 1 : tokens.get(close).is("]") ? -1 : 0;
					close++;
				} while (depth > 0 && close < tokens.size());
				out.add(token.with(renamed));
				out.add(next.with("("));
				out.addAll(rename(tokens.subList(i + 2, close - 1)));
				out.add(tokens.get(close - 1).with(")"));
				i = close - 1;
				continue;
			}
			if (text.equals("gl_PositionIn") && next != null && next.is("[")) {
				// geometry shaders before GLSL 150
				int close = close(tokens, i + 1);
				out.add(token.with("gl_in"));
				out.addAll(rename(tokens.subList(i + 1, close + 1)));
				out.add(tokens.get(close).with(".gl_Position"));
				i = close;
				continue;
			}
			if (OFFSET.containsKey(renamed) && next != null && next.is("(") && !constant(tokens, i + 1, OFFSET.get(renamed))) {
				renamed = PREFIX + renamed;
			}
			out.add(renamed.equals(text) ? token : token.with(renamed));
		}
		return out;
	}

	/** Functions that take a constant offset, and which parameter it is. The drivers of OpenGL take others too. */
	private static final Map<String, Integer> OFFSET = Map.of("textureOffset", 2, "textureLodOffset", 3, "texelFetchOffset", 3);

	/** Whether this argument of a call is a number or a vector of numbers. */
	private static boolean constant(List<Token> tokens, int open, int argument) {
		int close = close(tokens, open);
		int depth = 0;
		int at = 0;
		for (int i = open + 1; i < close; i++) {
			Token token = tokens.get(i);
			if (depth == 0 && token.is(",")) {
				at++;
			} else if (at == argument && token.word() && !token.is("ivec2") && !token.is("ivec3") && !token.is("int")) {
				return false;
			}
			depth += token.is("(") || token.is("[") ? 1 : token.is(")") || token.is("]") ? -1 : 0;
		}
		return true;
	}

	private String rename(String text, @Nullable Token next) {
		boolean call = next != null && next.is("(");
		if (call && this.replaced.containsKey(text)) {
			return PREFIX + text;
		}
		if (text.startsWith("gl_")) {
			return KEPT.contains(text) || text.startsWith("gl_Max") ? text : PREFIX + text.substring(3);
		}
		if (call && FUNCTIONS.containsKey(text) && !this.functions.contains(text)) {
			return FUNCTIONS.get(text);
		}
		if (RESERVED.contains(text) || OURS.contains(text) || LATE.contains(text) && (next == null || !next.word()) || text.equals("texture") && !call
			|| VULKAN_TYPE.matcher(text).matches()) {
			return PREFIX + text;
		}
		return text;
	}

	/** Built-in functions of numbers and vectors by their number of parameters: packs written for old versions bring some of their own. */
	private static final Map<String, Integer> BUILT_IN = Map.ofEntries(Map.entry("round", 1), Map.entry("roundEven", 1), Map.entry("trunc", 1), Map.entry("sinh", 1),
		Map.entry("cosh", 1), Map.entry("tanh", 1), Map.entry("asinh", 1), Map.entry("acosh", 1), Map.entry("atanh", 1), Map.entry("exp2", 1), Map.entry("log2", 1),
		Map.entry("inversesqrt", 1), Map.entry("sign", 1), Map.entry("abs", 1), Map.entry("floor", 1), Map.entry("ceil", 1), Map.entry("fract", 1), Map.entry("sin", 1),
		Map.entry("cos", 1), Map.entry("tan", 1), Map.entry("asin", 1), Map.entry("acos", 1), Map.entry("atan", 1), Map.entry("sqrt", 1), Map.entry("exp", 1), Map.entry("log", 1),
		Map.entry("radians", 1), Map.entry("degrees", 1), Map.entry("normalize", 1), Map.entry("transpose", 1), Map.entry("inverse", 1), Map.entry("pow", 2), Map.entry("mod", 2),
		Map.entry("min", 2), Map.entry("max", 2), Map.entry("step", 2), Map.entry("reflect", 2), Map.entry("fma", 3), Map.entry("clamp", 3), Map.entry("mix", 3), Map.entry("smoothstep", 3));

	private void findReplaced(List<Token> tokens) {
		int depth = 0;
		for (int i = 0; i < tokens.size(); i++) {
			Token token = tokens.get(i);
			if (depth == 0 && token.is("(") && i > 1 && tokens.get(i - 1).word() && tokens.get(i - 2).word() && BUILT_IN.containsKey(tokens.get(i - 1).text())) {
				int close = close(tokens, i);
				if (close + 1 < tokens.size() && tokens.get(close + 1).is("{")) {
					List<String> types = new ArrayList<>();
					for (int k = i + 1; k < close; k++) {
						if (PLAIN.matcher(tokens.get(k).text()).matches() && (tokens.get(k - 1).word() || tokens.get(k - 1).is("(") || tokens.get(k - 1).is(","))) {
							types.add(tokens.get(k).text());
						}
					}
					this.replaced.computeIfAbsent(tokens.get(i - 1).text(), k -> new HashSet<>()).add(String.join(",", types));
				}
			}
			depth += token.is("{") ? 1 : token.is("}") ? -1 : 0;
		}
	}

	/** The pack's version of such a function has another name now: the built-in ones for the types it leaves out go by that name too. */
	String forwards() {
		StringBuilder out = new StringBuilder();
		this.replaced.forEach((name, own) -> {
			boolean matrix = name.equals("transpose") || name.equals("inverse");
			int count = BUILT_IN.get(name);
			for (String type : matrix ? List.of("mat2", "mat3", "mat4") : List.of("float", "vec2", "vec3", "vec4")) {
				forward(out, name, own, type, java.util.Collections.nCopies(count, type));
				if (type.equals("float") || matrix) {
					continue;
				}
				switch (name) {
					case "mod", "min", "max" -> forward(out, name, own, type, List.of(type, "float"));
					case "step" -> forward(out, name, own, type, List.of("float", type));
					case "clamp" -> forward(out, name, own, type, List.of(type, "float", "float"));
					case "mix" -> forward(out, name, own, type, List.of(type, type, "float"));
					case "smoothstep" -> forward(out, name, own, type, List.of("float", "float", type));
					default -> {
					}
				}
			}
			if (name.equals("atan")) {
				List.of("float", "vec2", "vec3", "vec4").forEach(type -> forward(out, name, own, type, List.of(type, type)));
			}
		});
		return out.toString();
	}

	private static void forward(StringBuilder out, String name, Set<String> own, String type, List<String> types) {
		if (own.contains(String.join(",", types))) {
			return;
		}
		List<String> parameters = new ArrayList<>();
		List<String> names = new ArrayList<>();
		for (int i = 0; i < types.size(); i++) {
			names.add("abc".substring(i, i + 1));
			parameters.add(types.get(i) + " " + names.get(i));
		}
		out.append(type).append(' ').append(PREFIX).append(name).append('(').append(String.join(", ", parameters)).append(") { return ").append(name).append('(')
			.append(String.join(", ", names)).append("); }\n");
	}

	// ---------------------------------------------------------------- declarations

	/** The statements of the top level: declarations with their semicolon, functions with their body. */
	private static List<List<Token>> items(List<Token> tokens) {
		List<List<Token>> out = new ArrayList<>();
		List<Token> item = new ArrayList<>();
		int depth = 0;
		boolean function = false;
		for (Token token : tokens) {
			if (item.isEmpty() && token.is(";")) {
				continue;
			}
			if (token.is("{") && depth == 0) {
				function = !item.isEmpty() && item.getLast().is(")");
			}
			item.add(token);
			if (token.is("(") || token.is("[") || token.is("{")) {
				depth++;
			} else if (token.is(")") || token.is("]") || token.is("}")) {
				depth--;
			}
			if (depth == 0 && (token.is(";") || token.is("}") && function)) {
				out.add(item);
				item = new ArrayList<>();
				function = false;
			}
		}
		if (!item.isEmpty()) {
			out.add(item);
		}
		return out;
	}

	/** Notes what a statement declares. Returns false if it belongs into the code as it is (it may have been changed). */
	private boolean declaration(List<Token> item) {
		if (item.getFirst().is("precision") || item.getFirst().is("precise") && item.size() < 3) {
			return true;
		}
		Map<String, String> layout = new HashMap<>();
		Set<String> qualifiers = new HashSet<>();
		int at = 0;
		while (at < item.size()) {
			Token token = item.get(at);
			if (token.is("layout") && at + 1 < item.size() && item.get(at + 1).is("(")) {
				at = layout(item, at + 2, layout);
			} else if (token.word() && QUALIFIERS.contains(token.text())) {
				qualifiers.add(token.text());
				at++;
			} else {
				break;
			}
		}
		if (at >= item.size() || !item.get(at).word()) {
			// layout(local_size_x = 8) in;   invariant gl_Position;
			return qualifiers.contains("invariant");
		}
		if (!item.getLast().is(";") || qualifiers.isEmpty() && layout.isEmpty() && !PLAIN.matcher(item.get(at).text()).matches()) {
			main(item, at);
			return false;
		}
		String type = item.get(at++).text();
		if (qualifiers.contains("invariant") && type.startsWith("gl_")) {
			return true;
		}
		if (at < item.size() && item.get(at).is("{")) {
			return block(item, at, type, layout, qualifiers);
		}
		List<Token> typeDimensions = new ArrayList<>();
		at = dimensions(item, at, typeDimensions);
		if (at < item.size() && item.get(at).word() && at + 1 < item.size() && item.get(at + 1).is("(")) {
			// a prototype
			return false;
		}
		boolean kept = !Set.of("uniform", "in", "out", "varying", "attribute").stream().anyMatch(qualifiers::contains);
		boolean dropped = false;
		int start = at;
		for (int i = at; i <= item.size(); i++) {
			if (i == item.size() || item.get(i).is(";") || item.get(i).is(",")) {
				if (i > start) {
					dropped |= variable(item.subList(start, i), type, typeDimensions, layout, qualifiers);
				}
				start = i + 1;
			} else if (item.get(i).is("(") || item.get(i).is("{") || item.get(i).is("[")) {
				i = close(item, i);
			}
		}
		if (kept && !dropped) {
			zero(item, at, type, qualifiers);
		}
		return !kept || dropped;
	}

	private static int close(List<Token> tokens, int open) {
		int depth = 0;
		for (int i = open; i < tokens.size(); i++) {
			Token token = tokens.get(i);
			if (token.is("(") || token.is("[") || token.is("{")) {
				depth++;
			} else if ((token.is(")") || token.is("]") || token.is("}")) && --depth == 0) {
				return i;
			}
		}
		return tokens.size() - 1;
	}

	private static int layout(List<Token> item, int at, Map<String, String> layout) {
		int i = at;
		while (i < item.size() && !item.get(i).is(")")) {
			String key = item.get(i).text();
			StringBuilder value = new StringBuilder();
			i++;
			if (i < item.size() && item.get(i).is("=")) {
				i++;
				while (i < item.size() && !item.get(i).is(",") && !item.get(i).is(")")) {
					value.append(item.get(i++).text());
				}
			}
			layout.put(key, value.toString());
			if (i < item.size() && item.get(i).is(",")) {
				i++;
			}
		}
		return i + 1;
	}

	private static int dimensions(List<Token> item, int at, List<Token> into) {
		int i = at;
		while (i < item.size() && item.get(i).is("[")) {
			int close = close(item, i);
			into.addAll(item.subList(i, close + 1));
			i = close + 1;
		}
		return i;
	}

	/** The pack's {@code main} becomes a function that ours calls. */
	private static void main(List<Token> item, int at) {
		if (item.get(at).is("void") && at + 1 < item.size() && item.get(at + 1).is("main")) {
			item.set(at + 1, item.get(at + 1).with(PREFIX + "main"));
		}
	}

	private boolean block(List<Token> item, int open, String name, Map<String, String> layout, Set<String> qualifiers) {
		int close = close(item, open);
		if (name.equals(PREFIX + "PerVertex")) {
			// says again that there is a gl_Position
			return true;
		}
		if (!qualifiers.contains("buffer")) {
			return false;
		}
		String instance = null;
		List<Token> dimensions = new ArrayList<>();
		if (close + 1 < item.size() && item.get(close + 1).word()) {
			instance = item.get(close + 1).text();
			dimensions(item, close + 2, dimensions);
		}
		int binding = number(layout, "binding", 0, item.getFirst());
		this.buffers.add(new Block(name, instance, binding, List.copyOf(item.subList(open + 1, close)), dimensions, qualifiers));
		mark(name, item.getFirst());
		return true;
	}

	/** Returns whether the declaration must go from the code though its kind usually stays. */
	private boolean variable(List<Token> declarator, String type, List<Token> typeDimensions, Map<String, String> layout, Set<String> qualifiers) {
		String name = declarator.getFirst().text();
		List<Token> dimensions = new ArrayList<>();
		int at = dimensions(declarator, 1, dimensions);
		dimensions.addAll(typeDimensions);
		Variable variable = new Variable(name, type, text(dimensions), Set.copyOf(qualifiers), Map.copyOf(layout));
		if (qualifiers.contains("const")) {
			this.constants.put(name, at + 1 < declarator.size() ? text(declarator.subList(at + 1, declarator.size())) : "");
			return FORMAT_SETTING.matcher(name).matches() && type.equals("int");
		}
		if (qualifiers.contains("uniform")) {
			(OPAQUE.matcher(type).matches() ? this.opaque : this.uniforms).putIfAbsent(name, variable);
			return false;
		}
		boolean varying = qualifiers.contains("varying") && !qualifiers.contains("in") && !qualifiers.contains("out");
		boolean in = qualifiers.contains("in") || qualifiers.contains("attribute") || varying && this.stage != Stage.VERTEX;
		boolean out = qualifiers.contains("out") || varying && this.stage == Stage.VERTEX;
		if (in && this.inputs.putIfAbsent(name, variable) == null) {
			mark(name, declarator.getFirst());
		} else if (out && this.stage == Stage.FRAGMENT) {
			this.colors.put(color(name, layout, declarator.getFirst()), variable);
			mark(name, declarator.getFirst());
		} else if (out && this.outputs.putIfAbsent(name, variable) == null) {
			mark(name, declarator.getFirst());
		}
		return false;
	}

	/** Which of its outputs {@code layout(location = 1) out vec4 a} or {@code out vec4 outColor1} is. */
	private int color(String name, Map<String, String> layout, Token place) {
		Matcher numbered = NUMBERED_OUTPUT.matcher(name);
		int number = numbered.matches() ? Integer.parseInt(numbered.group(1)) : 0;
		while (this.colors.containsKey(number)) {
			number++;
		}
		return number(layout, "location", number, place);
	}

	/** {@code otherwise} if the layout does not say, or has a calculation there: none of the packs known does, so the log tells about it. */
	private static int number(Map<String, String> layout, String key, int otherwise, Token place) {
		String value = layout.get(key);
		if (value == null) {
			return otherwise;
		}
		try {
			return Integer.parseInt(value);
		} catch (NumberFormatException e) {
			LumarisClient.LOGGER.warn("[Lumaris] {}:{}: '{} = {}' is no plain number, {} is used", place.file(), place.line(), key, value, otherwise);
			return otherwise;
		}
	}

	/** A global without a value is zero in OpenGL as every driver has it; in Vulkan it is whatever was there. */
	private static void zero(List<Token> item, int names, String type, Set<String> qualifiers) {
		if (qualifiers.contains("shared") || qualifiers.contains("const") || !PLAIN.matcher(type).matches()) {
			return;
		}
		for (int i = names + 1; i < item.size(); i++) {
			Token token = item.get(i);
			if (token.is("(") || token.is("{")) {
				i = close(item, i);
			} else if ((token.is(";") || token.is(",")) && item.get(i - 1).word() && (i - 2 < names || item.get(i - 2).is(","))) {
				item.set(i, token.with(" = " + type + "(0)" + token.text()));
			}
		}
	}

	static String text(List<Token> tokens) {
		StringBuilder out = new StringBuilder();
		for (Token token : tokens) {
			out.append(token.space() && !out.isEmpty() ? " " : "").append(token.text());
		}
		return out.toString();
	}

	private void findFragData() {
		if (uses(PREFIX + "FragColor")) {
			this.fragData.add(0);
		}
		for (int i = 0; i + 2 < this.code.size(); i++) {
			if (this.code.get(i).is(PREFIX + "FragData") && this.code.get(i + 1).is("[")) {
				Token index = this.code.get(i + 2);
				if (index.kind() == Token.Kind.NUMBER) {
					this.fragData.add((int) Preprocessor.number(index));
				} else {
					for (int all = 0; all < 8; all++) {
						this.fragData.add(all);
					}
				}
			}
		}
	}
}
