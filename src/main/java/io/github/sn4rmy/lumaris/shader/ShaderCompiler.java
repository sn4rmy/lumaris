package io.github.sn4rmy.lumaris.shader;


import io.github.sn4rmy.lumaris.pack.PackDefinition;
import io.github.sn4rmy.lumaris.pack.PackError;
import io.github.sn4rmy.lumaris.pack.PackNames;
import io.github.sn4rmy.lumaris.pack.PackSource;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.shaderc.ShadercIncludeResolve;
import org.lwjgl.util.shaderc.ShadercIncludeResult;
import org.lwjgl.util.shaderc.ShadercIncludeResultRelease;

import static org.lwjgl.util.shaderc.Shaderc.*;

/**
 * Compiles pack GLSL to SPIR-V with shaderc (shipped with the game through LWJGL).
 */
public final class ShaderCompiler {
	/** In pipeline order. */
	public enum Stage {
		VERTEX(shaderc_vertex_shader),
		TESS_CONTROL(shaderc_tess_control_shader),
		TESS_EVALUATION(shaderc_tess_evaluation_shader),
		GEOMETRY(shaderc_geometry_shader),
		FRAGMENT(shaderc_fragment_shader),
		COMPUTE(shaderc_compute_shader);

		final int kind;

		Stage(int kind) {
			this.kind = kind;
		}

		/** For messages: "tess control", "vertex"... */
		public String text() {
			return this.name().toLowerCase(Locale.ROOT).replace('_', ' ');
		}
	}

	/** The end of {@link #injectPreamble}'s part in preprocessed text: the first '#line' that names no file. */
	private static final Pattern PREAMBLE_END = Pattern.compile("(?m)^#line \\d+$");
	private static final Pattern PREAMBLE_CONSTANT = Pattern.compile("(?:layout\\(constant_id = \\d+\\) )?const \\w+ (\\w+) = .*;");
	private static final Pattern WORD = Pattern.compile("[A-Za-z_]\\w*");

	/** After a fragment shader for the land beyond the chunks: where the chunks are drawn there is none of it. */
	private static final String FAR_MAIN = """

		#ifdef LUMARIS_TERRAIN_GLSL
		#undef main
		void main() {
		    lumaris_leaveToChunks();
		    lumaris_packMain();
		}
		#else
		#error "a 'far' program needs #include <lumaris_terrain.glsl> in its fragment shader"
		#endif
		""";

	private static final int MAX_INCLUDE_DEPTH = 32;
	private static final int MAX_INCLUDES = 4096;
	private static final long MAX_INCLUDED_CHARACTERS = 16L << 20;

	/** What the SPIR-V of a shader depends on, apart from the files it includes. Options are specialization constants: not in the text. */
	private record CacheKey(String name, Stage stage, String text, String terrainHeader, boolean preprocess) {}

	private static final class CacheEntry {
		/** SPIR-V, or the preprocessed text. */
		final byte[] result;
		/** The pack files the shader included, with the text they had. */
		final Map<String, String> includes;
		/** The load that last used it. */
		int load;

		CacheEntry(byte[] result, Map<String, String> includes, int load) {
			this.result = result;
			this.includes = includes;
			this.load = load;
		}
	}

	/**
	 * SPIR-V of earlier loads, so that a reload (F6, an option, a profile) compiles only shaders whose text or included files changed.
	 * Entries that none of the last {@link #CACHED_LOADS} loads used are dropped: a pack with shaders of its own for some dimensions is
	 * loaded again at every portal.
	 */
	private static final int CACHED_LOADS = 6;
	private static final Map<CacheKey, CacheEntry> CACHE = new HashMap<>();
	private static int loads;

	private final @Nullable PackSource source;
	private final String preamble;
	private final String terrainHeader;
	/** Variables start at zero, as the shaders of another format expect. */
	private final boolean zeroes;
	private Map<Integer, Integer> storageFormats = Map.of();

	/** The pack's files; null only for the built-in shaders. */
	public @Nullable PackSource source() {
		return this.source;
	}

	/**
	 * One compiler per pack load. {@code features}: ids of the optional GPU features the device has turned on; {@code optionValues}: the
	 * configured value of each option, for those the preprocessor sees.
	 */
	public ShaderCompiler(PackSource source, PackDefinition pack, String terrainHeader, Collection<String> features, List<Object> optionValues) {
		this.source = source;
		this.zeroes = pack.foreign() != null;
		this.preamble = Preamble.of(pack, features, optionValues);
		if (pack.reads(PackDefinition.MOTION)) {
			MotionShaders.install(this);
		}
		this.terrainHeader = terrainHeader;
		synchronized (CACHE) {
			int load = ++loads;
			CACHE.values().removeIf(entry -> entry.load <= load - CACHED_LOADS);
		}
	}

	/**
	 * Format qualifiers of storage images to change in what {@link #compile} returns (SPIR-V image formats, old to new): the formats this GPU
	 * uses instead of the pack's (docs/FORMAT.md §3), for the pass whose shaders are being compiled.
	 */
	public void storageFormats(Map<Integer, Integer> changes) {
		this.storageFormats = changes;
	}

	private final Map<String, String> internal = new HashMap<>();

	public void internal(String path, String source) {
		this.internal.put(path, source);
	}

	private String shaderText(String path) throws PackError {
		String own = OwnShaders.shader(path);
		if (own != null) {
			return own;
		}
		return this.internal.containsKey(path) ? this.internal.get(path) : read(path);
	}

	/** What {@link #read} has read: many shaders include the same files. */
	private final Map<String, String> files = new HashMap<>();

	/** A text file of the pack, as it was when this load first asked for it. */
	private String read(String path) throws PackError {
		String text = this.files.get(path);
		if (text == null) {
			text = this.source.read(path);
			this.files.put(path, text);
		}
		return text;
	}

	/** The text shaders are compiled from: preprocessed, declarations by name with their numbers. For {@link #declarations}. */
	private final Map<String, String> resolved = new HashMap<>();

	/**
	 * Compiles a shader of the pack. {@code names}: what it may declare without numbers. The returned buffer is allocated with MemoryUtil
	 * and must be freed by the caller.
	 */
	public ByteBuffer compile(String path, Stage stage, ShaderNames names) throws PackError {
		String text = text(path, stage, names);
		this.resolved.put(stage + path, text);
		ByteBuffer spirv = compileSource(path, text, stage);
		if (!this.storageFormats.isEmpty()) {
			SpirvInfo.patchStorageFormats(spirv, this.storageFormats);
		}
		return this.zeroes ? ZeroedVariables.apply(spirv) : spirv;
	}

	/** What {@link #compile} gives to the compiler: macros and includes expanded, declarations by name with their numbers. */
	private String text(String path, Stage stage, ShaderNames names) throws PackError {
		String whole = injectPreamble(path, shaderText(path), stage, names);
		return names.resolve(stage, path, new String(cached(path, whole, stage, true), StandardCharsets.UTF_8));
	}

	/** Shaders that other threads compile for {@link #compile}. */
	private final Map<CacheKey, Future<byte[]>> ahead = new HashMap<>();

	/**
	 * Starts compiling all shaders of the pack on {@code threads}; {@link #compile} then waits for the one it is asked for. Only the
	 * compiler proper runs there: shaderc calls Java for every include, and such calls from other threads have crashed the JVM in the game.
	 */
	public void compileAhead(PackDefinition pack, ExecutorService threads) {
		for (PackDefinition.Pass pass : pack.schedule()) {
			if (pass.type() == PackDefinition.PassType.UPSCALE) {
				// no shaders of the pack
				continue;
			}
			ShaderNames names = new ShaderNames(pack, pass);
			if (pass.compute() != null) {
				names.program(null);
				compileAhead(pass.compute(), Stage.COMPUTE, names, threads);
			}
			for (PackDefinition.PassProgram used : pass.programs()) {
				names.program(used.program()).generated(pass.generated() != null && used.program() == pass.generated().program());
				names.far(used.program() == pass.far());
				for (Stage stage : Stage.values()) {
					String path = used.program().shader(stage);
					if (path != null) {
						compileAhead(path, stage, names, threads);
					}
				}
				if (pass.type() == PackDefinition.PassType.TERRAIN && used.program() == pass.program() && pack.rays() != null && pack.rays().moving() != null) {
					names.program(used.program()).rayGeometry(true);
					compileAhead(used.program().vertex(), Stage.VERTEX, names, threads);
					names.rayGeometry(false);
				}
			}
		}
	}

	private void compileAhead(String path, Stage stage, ShaderNames names, ExecutorService threads) {
		String text;
		try {
			text = text(path, stage, names);
		} catch (PackError e) {
			// compile() comes across it again when it is this shader's turn
			return;
		}
		CacheKey key = new CacheKey(path, stage, digest(text), this.terrainHeader, false);
		synchronized (CACHE) {
			if (CACHE.containsKey(key)) {
				return;
			}
		}
		this.ahead.computeIfAbsent(key, k -> threads.submit(() -> build(k, text, null)));
	}

	/** The result of work on another thread, or what went wrong there. */
	public static <T> T await(Future<T> work) throws PackError {
		try {
			return work.get();
		} catch (ExecutionException e) {
			switch (e.getCause()) {
				case PackError error -> throw error;
				case RuntimeException error -> throw error;
				case Error error -> throw error;
				default -> throw new IllegalStateException(e.getCause());
			}
		} catch (InterruptedException e) {
			throw new IllegalStateException("interrupted while loading a pack", e);
		}
	}

	/** Compiles one of Lumaris's own shaders: no pack options or includes. Free the result with MemoryUtil. */
	public static ByteBuffer compileInternal(String name, String text, Stage stage) throws PackError {
		return new ShaderCompiler(null, "", "").compileSource(name, text, stage);
	}

	private ShaderCompiler(@Nullable PackSource source, String preamble, String terrainHeader) {
		this.zeroes = false;
		this.source = source;
		this.preamble = preamble;
		this.terrainHeader = terrainHeader;
	}

	private String injectPreamble(String path, String text, Stage stage, ShaderNames names) throws PackError {
		int start = firstStatement(text);
		if (start == text.length()) {
			throw new PackError(path, 1, "empty shader, expected '#version 460'");
		}
		int line = 1 + (int) text.substring(0, start).chars().filter(c -> c == '\n').count();
		if (!text.startsWith("#version", start)) {
			throw new PackError(path, line, "the first statement must be '#version 460'");
		}
		int newline = text.indexOf('\n', start);
		int end = newline < 0 ? text.length() : newline;
		StringBuilder out = new StringBuilder();
		out.append(text, 0, end).append('\n');
		out.append("#define LUMARIS_").append(stage.name()).append("_SHADER\n");
		if (names.generated) {
			out.append("#define LUMARIS_GENERATED 1\n");
		}
		if (names.rayGeometry) {
			out.append("#define LUMARIS_RAY_GEOMETRY 1\n");
		}
		if (names.far) {
			out.append("#define LUMARIS_FAR 1\n");
		}
		out.append(this.preamble);
		if (names.repeated) {
			out.append("layout(push_constant) uniform LumarisRepeat { int lumaris_iteration; int lumaris_repeat; };\n");
		}
		out.append("#line ").append(line + 1).append('\n');
		out.append(text, Math.min(end + 1, text.length()), text.length());
		if (names.far && stage == Stage.FRAGMENT) {
			// the header has renamed the pack's main
			out.append(FAR_MAIN);
		}
		return out.toString();
	}

	/** Where the first thing that is not a space or a comment starts; the length of the text if there is none. */
	private static int firstStatement(String text) {
		int i = 0;
		while (i < text.length()) {
			if (text.charAt(i) <= ' ') {
				i++;
				continue;
			}
			String close = text.startsWith("//", i) ? "\n" : text.startsWith("/*", i) ? "*/" : null;
			if (close == null) {
				return i;
			}
			int closed = text.indexOf(close, i + 2);
			i = closed < 0 ? text.length() : closed + close.length();
		}
		return i;
	}

	/**
	 * A preprocessed shader without what it does not use of its preamble, which is the same for the whole pack. Left in, a constant like the
	 * dimension or the extensions for rays would make every shader a new one for the caches here and in the driver, not only those that look at it.
	 * Lumaris's own shaders look at none of the pack's constants, but may have a variable that is called like one.
	 */
	private static String trimPreamble(String path, String text) {
		boolean own = path.startsWith(OwnShaders.PREFIX);
		Matcher end = PREAMBLE_END.matcher(text);
		if (!end.find()) {
			return text;
		}
		Set<String> words = new HashSet<>();
		Matcher word = WORD.matcher(text).region(end.end(), text.length());
		while (word.find()) {
			words.add(word.group());
		}
		StringBuilder out = new StringBuilder(text.length());
		for (String line : text.substring(0, end.start()).split("\n")) {
			Matcher constant = PREAMBLE_CONSTANT.matcher(line);
			boolean used = constant.matches() ? !own && words.contains(constant.group(1)) : line.startsWith("#extension GL_EXT_") ? RayShaders.usedBy(words) : !line.isBlank();
			if (used) {
				out.append(line).append('\n');
			}
		}
		return out.append(text, end.start(), text.length()).toString();
	}

	/** The declarations of a shader that compiled, to say where a problem found later is. */
	Declarations declarations(String path, Stage stage) {
		return new Declarations(path, this.resolved.get(stage + path));
	}

	/** Whether a shader that compiled calls {@code function}, which a header defines, anywhere. */
	public boolean calls(String path, Stage stage, String function) {
		return Pattern.compile("\\b" + function + "\\s*\\(").matcher(this.resolved.get(stage + path)).results().limit(2).count() == 2;
	}

	private ByteBuffer compileSource(String name, String text, Stage stage) throws PackError {
		byte[] spirv = cached(name, text, stage, false);
		return MemoryUtil.memAlloc(spirv.length).put(0, spirv);
	}

	private byte[] cached(String name, String text, Stage stage, boolean preprocess) throws PackError {
		CacheKey key = new CacheKey(name, stage, digest(text), this.terrainHeader, preprocess);
		CacheEntry entry;
		synchronized (CACHE) {
			entry = CACHE.get(key);
		}
		if (entry != null && unchanged(entry.includes)) {
			synchronized (CACHE) {
				entry.load = loads;
			}
			return entry.result;
		}
		Future<byte[]> started = this.ahead.remove(key);
		return started != null ? await(started) : build(key, text, preprocess || text.contains("#include") ? new Includes() : null);
	}

	/** Fills in what the cache lacks. {@code includes} is null for a text without any, the only kind for other threads than the game's. */
	private byte[] build(CacheKey key, String text, @Nullable Includes includes) throws PackError {
		ByteBuffer result = run(key.name, text, key.stage, key.preprocess, includes);
		byte[] bytes = new byte[result.remaining()];
		result.get(0, bytes);
		MemoryUtil.memFree(result);
		if (key.preprocess) {
			bytes = trimPreamble(key.name, new String(bytes, StandardCharsets.UTF_8)).getBytes(StandardCharsets.UTF_8);
		}
		synchronized (CACHE) {
			CACHE.put(key, new CacheEntry(bytes, includes == null ? Map.of() : Map.copyOf(includes.read), loads));
		}
		return bytes;
	}

	/** Preprocessed shaders are long: the cache keeps only this of them. */
	private static String digest(String text) {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

	/** The included files still have the text they had when the shader was compiled. */
	private boolean unchanged(Map<String, String> includes) {
		for (Map.Entry<String, String> include : includes.entrySet()) {
			try {
				if (!read(include.getKey()).equals(include.getValue())) {
					return false;
				}
			} catch (PackError e) {
				return false;
			}
		}
		return true;
	}

	/** Compiles to SPIR-V, or only expands macros and includes ({@code preprocess}: the result is text). */
	private ByteBuffer run(String name, String text, Stage stage, boolean preprocess, @Nullable Includes includes) throws PackError {
		long compiler = shaderc_compiler_initialize();
		long options = shaderc_compile_options_initialize();
		if (compiler == 0L || options == 0L) {
			throw new PackError(name, "cannot initialize shaderc");
		}
		ShadercIncludeResultRelease release = includes == null ? null : ShadercIncludeResultRelease.create((userData, resultPtr) -> {
			// by address: LWJGL's getters look for a terminating zero, and these strings have none (shaderc takes their lengths)
			MemoryUtil.nmemFree(MemoryUtil.memGetAddress(resultPtr + ShadercIncludeResult.SOURCE_NAME));
			MemoryUtil.nmemFree(MemoryUtil.memGetAddress(resultPtr + ShadercIncludeResult.CONTENT));
			MemoryUtil.nmemFree(resultPtr);
		});
		ShadercIncludeResolve resolve = includes == null ? null : ShadercIncludeResolve.create((userData, requestedSource, type, requestingSource, includeDepth) -> {
			String resolvedName;
			String content;
			try {
				String[] include = includes.resolve(MemoryUtil.memUTF8(requestedSource), (int) includeDepth);
				resolvedName = include[0];
				content = include[1];
			} catch (Throwable e) {
				// native code calls this: nothing may be thrown through it. An empty source name signals an error, the content is the message
				resolvedName = "";
				content = e instanceof PackError error ? error.detail() : e.toString();
			}
			ShadercIncludeResult result = ShadercIncludeResult.calloc();
			result.source_name(MemoryUtil.memUTF8(resolvedName, false));
			result.content(MemoryUtil.memUTF8(content, false));
			return result.address();
		});
		ByteBuffer sourceBuffer = MemoryUtil.memUTF8(text, false);
		ByteBuffer nameBuffer = MemoryUtil.memUTF8(name);
		ByteBuffer entryBuffer = MemoryUtil.memUTF8("main");
		long result = 0L;
		try {
			shaderc_compile_options_set_target_env(options, shaderc_target_env_vulkan, shaderc_env_version_vulkan_1_2);
			shaderc_compile_options_set_optimization_level(options, shaderc_optimization_level_performance);
			if (includes != null) {
				shaderc_compile_options_set_include_callbacks(options, resolve, release, 0L);
			}
			result = preprocess ? shaderc_compile_into_preprocessed_text(compiler, sourceBuffer, stage.kind, nameBuffer, entryBuffer, options)
				: shaderc_compile_into_spv(compiler, sourceBuffer, stage.kind, nameBuffer, entryBuffer, options);
			if (result == 0L) {
				throw new PackError(name, "shaderc returned no result");
			}
			if (shaderc_result_get_compilation_status(result) != shaderc_compilation_status_success) {
				String message = shaderc_result_get_error_message(result);
				throw firstError(name, message == null ? "unknown compile error" : message);
			}
			ByteBuffer spirv = shaderc_result_get_bytes(result);
			if (spirv == null) {
				throw new PackError(name, "shaderc produced no SPIR-V");
			}
			ByteBuffer copy = MemoryUtil.memAlloc(spirv.remaining());
			MemoryUtil.memCopy(spirv, copy);
			return copy;
		} finally {
			if (result != 0L) {
				shaderc_result_release(result);
			}
			shaderc_compile_options_release(options);
			shaderc_compiler_release(compiler);
			if (includes != null) {
				resolve.free();
				release.free();
			}
			MemoryUtil.memFree(sourceBuffer);
			MemoryUtil.memFree(nameBuffer);
			MemoryUtil.memFree(entryBuffer);
		}
	}

	/** Resolves the includes of one shader, within limits: a file that includes itself would otherwise never end. */
	private final class Includes {
		private final List<String> chain = new ArrayList<>();
		private int count;
		private long characters;
		/** After the first error nothing more is included: the compile fails anyway, and a cycle would go on at every level. */
		private @Nullable PackError error;
		private String failedRequest = "";
		/** The pack files read, with their text. */
		final Map<String, String> read = new LinkedHashMap<>();

		/** Returns the name shaderc reports errors with and the text. {@code depth} is 1 for an include in the shader itself. */
		String[] resolve(String requested, int depth) throws PackError {
			if (this.error != null) {
				// shaderc asks twice for a file it did not get (as "local", then as <system>) and shows the second answer
				throw requested.equals(this.failedRequest) ? this.error : new PackError(null, "skipped after an earlier error");
			}
			try {
				return find(requested, depth);
			} catch (PackError e) {
				this.error = e;
				this.failedRequest = requested;
				throw e;
			}
		}

		private String[] find(String requested, int depth) throws PackError {
			String name = "<" + requested + ">";
			String text = requested.equals(OwnShaders.TERRAIN_HEADER) ? ShaderCompiler.this.terrainHeader : OwnShaders.header(requested);
			if (text == null) {
				if (PackNames.reservedForLumaris(requested)) {
					throw new PackError(null, "cannot include '" + requested + "': this Lumaris has no such header, and files of a pack cannot "
						+ "have names that start with 'lumaris' (if the header is new, set min_lumaris to the version that has it)");
				}
				try {
					name = PackSource.normalize(requested);
					text = ShaderCompiler.this.read(name);
					this.read.put(name, text);
				} catch (PackError e) {
					throw new PackError(null, "cannot include '" + requested + "': " + e.detail());
				}
			}
			while (this.chain.size() >= Math.max(depth, 1)) {
				this.chain.removeLast();
			}
			int previous = this.chain.lastIndexOf(name);
			this.chain.add(name);
			if (depth > MAX_INCLUDE_DEPTH) {
				throw new PackError(null, previous < 0 ? "includes are nested more than " + MAX_INCLUDE_DEPTH + " deep"
					: "files include each other in a cycle: " + String.join(" -> ", this.chain.subList(previous, this.chain.size()))
						+ " (remove one of the includes, or guard the file with #ifndef / #define / #endif)");
			}
			this.count++;
			this.characters += text.length();
			if (this.count > MAX_INCLUDES || this.characters > MAX_INCLUDED_CHARACTERS) {
				throw new PackError(null, "one shader may include at most " + MAX_INCLUDES + " files and " + (MAX_INCLUDED_CHARACTERS >> 20)
					+ " MB of text in total, counting repeated includes");
			}
			return new String[] {name, text};
		}
	}

	/**
	 * Turns shaderc output ("file:line: error: ...", possibly several lines) into an error pointing at the first problem.
	 * The full message is kept as detail so the log shows every error.
	 */
	static PackError firstError(String fallbackFile, String message) {
		String trimmed = message.strip();
		for (String line : trimmed.split("\n")) {
			int colon = findLineSeparator(line);
			if (colon > 0) {
				String file = line.substring(0, colon);
				int end = line.indexOf(':', colon + 1);
				if (end > colon) {
					try {
						int lineNumber = Integer.parseInt(line.substring(colon + 1, end).trim());
						String text = line.substring(end + 1).strip();
						String rest = trimmed.equals(line.strip()) ? "" : "\n" + trimmed;
						return new PackError(file, lineNumber, text + rest);
					} catch (NumberFormatException ignored) {
						// not a file:line: prefix, keep looking
					}
				}
			}
		}
		if (trimmed.contains("Missing entry point")) {
			return new PackError(fallbackFile, "the shader has no 'void main()'");
		}
		String prefix = fallbackFile + ": ";
		return new PackError(fallbackFile, trimmed.startsWith(prefix) ? trimmed.substring(prefix.length()) : trimmed);
	}

	private static int findLineSeparator(String line) {
		// file names never contain ':' (absolute paths are rejected), so the first ':' ends the file name
		int colon = line.indexOf(':');
		if (colon <= 0 || colon + 1 >= line.length() || !Character.isDigit(line.charAt(colon + 1))) {
			return -1;
		}
		return colon;
	}
}
