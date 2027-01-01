package io.github.sn4rmy.lumaris.compat.legacy;

import io.github.sn4rmy.lumaris.LumarisClient;
import io.github.sn4rmy.lumaris.entity.EntityTags;
import io.github.sn4rmy.lumaris.pack.PackDefinition;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Blend;
import io.github.sn4rmy.lumaris.pack.PackDefinition.BlendFactor;
import io.github.sn4rmy.lumaris.pack.PackDefinition.BlendOp;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Draw;
import io.github.sn4rmy.lumaris.pack.PackDefinition.GameCategory;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Input;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Mip;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Mipmaps;
import io.github.sn4rmy.lumaris.pack.PackDefinition.ModelPart;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Pass;
import io.github.sn4rmy.lumaris.pack.PackDefinition.PassType;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Program;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Resource;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Setting;
import io.github.sn4rmy.lumaris.pack.PackDefinition.Wrap;
import io.github.sn4rmy.lumaris.pack.PackError;
import io.github.sn4rmy.lumaris.pack.PackParser;
import io.github.sn4rmy.lumaris.pack.TextureFormat;
import io.github.sn4rmy.lumaris.shader.ShaderCompiler.Stage;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

/**
 * The frame of an old pack in one dimension as passes of the runtime. Every buffer has two sides: a program after the world is drawn reads one
 * and writes the other, and then they change places. Which side is meant where is known when the frame is planned, so nothing is copied.
 */
final class FramePlan {
	static final int BUFFERS = 32;
	private static final int SHADOW_COLORS = 8;
	/** What a render pass can write at once on every graphics card. */
	private static final int MAX_TARGETS = 8;
	private static final Draw QUAD = new Draw(6, 1);
	private static final Setting ONE = Setting.ONE;

	private static final String DEPTH_ALL = "depth_all";
	private static final String DEPTH_SOLID = "depth_solid";
	private static final String DEPTH_WORLD = "depth_world";
	/** The land of Distant Horizons alone, as its projection has it: with and without its water. */
	private static final String DEPTH_FAR_ALL = "depth_far_all";
	private static final String DEPTH_FAR_SOLID = "depth_far_solid";
	private static final String CENTER_DEPTH = "center_depth";
	private static final String SCREEN = "screen";
	private static final String NOISE = "noise";

	/** How far the frame is: what has been drawn already, and so what the depth textures hold. */
	private enum Phase { BEFORE, WORLD, DEFERRED, TRANSLUCENT, AFTER }

	/** One colour buffer with its two sides. */
	private static final class Buffer {
		final String name;
		final boolean shadow;
		final int number;
		TextureFormat format = TextureFormat.RGBA8;
		boolean noAlpha;
		boolean clears = true;
		@Nullable List<Double> clearColor;
		boolean mipmaps;
		/** The sides change places from frame to frame: it is not cleared, and an odd number of programs turn it. */
		boolean history;
		/** The side that is read now is the second one. */
		boolean turned;
		int turns;
		final Set<String> used = new LinkedHashSet<>();

		Buffer(int number, boolean shadow) {
			this.name = (shadow ? "shadowcolor" : "colortex") + number;
			this.shadow = shadow;
			this.number = number;
		}

		String side(boolean second) {
			this.used.add(second ? "second" : "first");
			return !second ? this.name : this.history ? PackDefinition.PREV_PREFIX + this.name : this.name + "_b";
		}

		String now() {
			return side(this.turned);
		}
	}

	/** The shaders of a program, taken apart. */
	private record Shaders(String name, ShaderText vertex, ShaderText fragment, @Nullable Shaders instead) {}

	/** A texture or image of the pack's own. */
	private record Custom(String resource, boolean volume, TextureFormat format, boolean nearest) {}

	/** One pass while it is being put together. */
	private final class Step {
		final String name;
		final PassType type;
		final String group;
		final Phase phase;
		final List<Input> inputs = new ArrayList<>();
		final List<String> inputNames = new ArrayList<>();
		final List<String> outputs = new ArrayList<>();
		/** For a step of several programs: how far to the front of its targets one of them has this output. */
		final Map<String, Integer> ranks = new HashMap<>();
		final List<PackDefinition.Storage> storage = new ArrayList<>();
		final List<String> storageNames = new ArrayList<>();
		/** See {@link Pass#far}. */
		@Nullable Program far;
		/** Writes the shaders and makes the pass, once it is known what of it is needed. */
		@Nullable Finish finish;

		Step(String name, PassType type, String group, Phase phase) {
			this.name = name;
			this.type = type;
			this.group = group;
			this.phase = phase;
		}

		boolean writesStorage() {
			return this.storage.stream().anyMatch(PackDefinition.Storage::write);
		}

		int input(Input input, String name) {
			this.inputs.add(input);
			this.inputNames.add(name);
			return this.inputs.size() - 1;
		}

		Pass pass(@Nullable Program program, @Nullable String compute, @Nullable List<Setting> invocations, boolean workgroups, PackDefinition.@Nullable ShadowSettings shadow,
			@Nullable Program entities, @Nullable Program hand, Map<ModelPart, Program> parts, Map<GameCategory, Program> game, PackDefinition.@Nullable Indirect indirect,
			PackDefinition.@Nullable Update update) {
			return new Pass(this.name, this.type, program, compute, List.copyOf(this.inputs), List.copyOf(this.outputs), List.copyOf(this.storage), invocations, workgroups, shadow,
				entities, hand, this.far, parts, game, new PackDefinition.Names(List.copyOf(this.inputNames), List.copyOf(this.outputs), List.copyOf(this.storageNames)),
				this.type == PassType.FULLSCREEN ? QUAD : Draw.TRIANGLE, null, Map.of(), 1, indirect, null, update);
		}
	}

	@FunctionalInterface
	private interface Finish {
		Pass make() throws PackError;
	}

	private final LegacyPack pack;
	private final Properties properties;
	private final Map<String, String> macros;
	private final String folder;
	private final Map<String, LegacyPack.Program> programs = new LinkedHashMap<>();
	final Directives directives = new Directives();
	private final Map<String, ShaderText> texts = new HashMap<>();
	private final Buffer[] colors = new Buffer[BUFFERS];
	private final Buffer[] shadowColors = new Buffer[SHADOW_COLORS];
	private final Map<String, Resource> resources = new LinkedHashMap<>();
	private final Map<String, PackDefinition.Buffer> buffers = new LinkedHashMap<>();
	private final Map<String, Custom> images = new HashMap<>();
	private final Map<String, Custom> imageSamplers = new HashMap<>();
	private final Set<String> unwritten = new HashSet<>();
	private final List<Step> early = new ArrayList<>();
	private final List<Step> late = new ArrayList<>();
	/** Which of {@link #DEPTH_ALL} and its kind somebody reads. */
	private final Set<String> depths = new HashSet<>();
	/** The sources of all shaders by path, for the compiler. */
	final Map<String, String> sources = new LinkedHashMap<>();
	final UniformLayout uniforms;
	/** Files that are not in the pack: the noise nobody gave, textures of the game. */
	final Map<String, byte[]> files = new HashMap<>();
	private boolean drawsWorld;
	/** The pack has programs for the land of Distant Horizons, and the mod is there. */
	private boolean farLand;
	private boolean shadowMap;

	/** See {@link Translator.Use}. */
	private final List<Integer> holders;

	/**
	 * @param dimension its id, null for no world
	 * @param off programs that the profile of the player leaves out
	 */
	FramePlan(LegacyPack pack, @Nullable String dimension, Map<String, String> macros, Set<String> off, UniformLayout uniforms) throws PackError {
		this.pack = pack;
		this.macros = macros;
		this.uniforms = uniforms;
		this.properties = pack.properties("shaders.properties", macros);
		this.folder = pack.folder(dimension);
		for (LegacyPack.Program program : pack.programs(this.folder).values()) {
			if (program.name().startsWith("dh_") && !macros.containsKey(Macros.FAR_LAND)) {
				continue;
			}
			if (!off.contains(program.name()) && !off.contains(this.folder + "/" + program.name()) && pack.enabled(this.properties, this.folder, program.name(), macros)) {
				this.programs.put(program.name(), program);
			}
		}
		for (int i = 0; i < BUFFERS; i++) {
			this.colors[i] = new Buffer(i, false);
		}
		for (int i = 0; i < SHADOW_COLORS; i++) {
			this.shadowColors[i] = new Buffer(i, true);
		}
		Map<Integer, List<String>> entities = IdMap.parse(pack.properties("entity.properties", macros), "entity.").ids();
		this.holders = EntityTags.HOLDERS.stream()
			.map(name -> entities.entrySet().stream().filter(entry -> entry.getValue().contains(name)).map(Map.Entry::getKey).findFirst().orElse(-1)).toList();
		readSettings();
		customImages();
	}

	Properties properties() {
		return this.properties;
	}

	// ---------------------------------------------------------------- settings

	private ShaderText text(Stage stage, String path) throws PackError {
		ShaderText text = this.texts.get(path);
		if (text == null) {
			text = new ShaderText(stage, "shaders/" + path, this.pack.preprocess(path, this.macros));
			this.texts.put(path, text);
		}
		return text;
	}

	private void readSettings() throws PackError {
		Map<Integer, Boolean> asked = new HashMap<>();
		for (LegacyPack.Program program : this.programs.values()) {
			for (String compute : program.computes()) {
				this.directives.read(text(Stage.COMPUTE, compute));
			}
			if (program.draws()) {
				this.directives.read(text(Stage.VERTEX, program.vertex()));
				ShaderText fragment = text(Stage.FRAGMENT, program.fragment());
				this.directives.read(fragment);
				for (ShaderText.Variable sampler : fragment.opaque.values()) {
					if (sampler.name().equals("gdepth")) {
						asked.put(1, true);
					}
				}
			}
		}
		for (Buffer[] family : List.of(this.colors, this.shadowColors)) {
			for (Buffer buffer : family) {
				String format = this.directives.format(buffer.number, buffer.shadow);
				// whoever calls it gdepth stores a depth in it
				buffer.format = format != null ? Directives.texture(format) : !buffer.shadow && asked.containsKey(buffer.number) ? TextureFormat.RGBA32F : TextureFormat.RGBA8;
				buffer.noAlpha = Directives.opaque(format);
				buffer.clears = this.directives.clears(buffer.number, buffer.shadow);
				buffer.clearColor = this.directives.clearColor(buffer.number, buffer.shadow);
				if (buffer.clearColor == null) {
					buffer.clearColor = buffer.shadow || buffer.number == 1 ? List.of(1.0, 1.0, 1.0, 1.0) : List.of(0.0, 0.0, 0.0, buffer.noAlpha ? 1.0 : 0.0);
				}
			}
		}
	}

	private @Nullable String property(String key) {
		return this.properties.get(key);
	}

	private boolean isOff(String key) {
		String value = property(key);
		return value != null && (value.strip().equalsIgnoreCase("off") || value.strip().equals("false"));
	}

	/** {@code image.name = sampler format internal type clear relative width height [depth]}. */
	private void customImages() throws PackError {
		for (Properties.Entry entry : this.properties.entries()) {
			String name = entry.after("image.");
			if (name == null) {
				continue;
			}
			List<String> words = entry.words();
			try {
				String sampler = words.get(0);
				TextureFormat format = Directives.texture(words.get(2));
				boolean clears = words.get(4).equals("true");
				boolean relative = words.get(5).equals("true");
				List<Double> size = new ArrayList<>();
				for (String word : words.subList(6, words.size())) {
					size.add(Expression.parse(word, other -> null, () -> 0.0).at(0));
				}
				boolean volume = size.size() > 2;
				if (size.size() == 1) {
					size.add(1.0);
				}
				String resource = "image_" + name;
				this.resources.put(resource, new Resource(resource, format, relative ? new Setting(size.getFirst(), null) : ONE,
					relative ? null : size.stream().map(side -> new Setting(side, null)).toList(), false, clears ? List.of(0.0, 0.0, 0.0, 0.0) : null, false, Mipmaps.NONE, null,
					entry.line()));
				Custom custom = new Custom(resource, volume, format, format.integer());
				this.images.put(name, custom);
				if (!sampler.equals("none")) {
					this.imageSamplers.put(sampler, custom);
				}
			} catch (IndexOutOfBoundsException | Expression.Wrong e) {
				throw new PackError(this.properties.file(), entry.line(), entry.key() + ": expected a sampler, a format, an internal format, a type, clear, relative and the size");
			}
		}
	}

	// ---------------------------------------------------------------- what shaders read

	/** Which group of {@code texture.<group>.<name>} a program is in. */
	private static String group(String program) {
		for (String group : List.of("setup", "begin", "shadowcomp", "prepare", "deferred")) {
			if (program.startsWith(group)) {
				return group;
			}
		}
		return program.startsWith("gbuffers") || program.startsWith("shadow") ? "gbuffers" : "composite";
	}

	private static boolean volume(String type) {
		return type.contains("3D");
	}

	/** The numbers a sampler or image gives: "", "u" or "i". */
	private static String numbers(String type) {
		return type.startsWith("u") ? "u" : type.startsWith("i") && !type.startsWith("image") || type.startsWith("iimage") ? "i" : "";
	}

	private boolean fits(String type, TextureFormat format, boolean volume) {
		return numbers(type).equals(format.numbers().prefix) && volume(type) == volume;
	}

	/** Makes the inputs and the storage of a step hold everything a shader reads; returns new names for those whose name means something else in this pass. */
	private Map<String, String> bind(Step step, ShaderText shader, Translator.Kind kind) throws PackError {
		boolean world = kind.world();
		Map<String, String> renamed = new HashMap<>();
		if (shader.uniforms.containsKey("centerDepthSmooth") && shader.uses("centerDepthSmooth")) {
			this.depths.add(CENTER_DEPTH);
			this.resources.computeIfAbsent(CENTER_DEPTH, name -> new Resource(name, TextureFormat.R32F, ONE, List.of(ONE, ONE), false, null, true, Mipmaps.NONE, null, 1));
			addInput(step, ShaderText.PREFIX + "centerDepth", Input.unfiltered(CENTER_DEPTH), renamed);
		}
		for (ShaderText.Variable variable : shader.opaque.values()) {
			if (!shader.uses(variable.name())) {
				continue;
			}
			String type = variable.type();
			if (type.contains("image")) {
				image(step, shader, variable);
				continue;
			}
			if (world && type.equals("sampler2D") && (Translator.BASE_TEXTURE.contains(variable.name()) && kind != Translator.Kind.FAR || variable.name().equals("lightmap"))) {
				continue;
			}
			if (kind == Translator.Kind.FAR && type.equals("sampler2D") && (Translator.BASE_TEXTURE.contains(variable.name()) || Directives.buffer(variable.name()) >= 0
				&& Directives.buffer(variable.name()) < 4) && customTexture(step.group, variable.name(), type) == null) {
				// this land is drawn without a texture, and the colour of its vertices is all there is
				addInput(step, variable.name(), white(), renamed);
				continue;
			}
			// the first four buffers cannot be read while the world is drawn: their names mean the texture of what is drawn there
			int number = Directives.buffer(variable.name());
			if (world && type.equals("sampler2D") && number >= 0 && number < 4 && customTexture(step.group, variable.name(), type) == null) {
				renamed.put(variable.name(), Translator.DRAWN);
				continue;
			}
			if (kind.entities() && type.equals("sampler2D") && Translator.MATERIAL_MAPS.containsKey(variable.name()) && customTexture(step.group, variable.name(), type) == null) {
				renamed.put(variable.name(), Translator.MATERIAL);
				continue;
			}
			addInput(step, variable.name(), sampler(step, shader, variable, kind.terrain()), renamed);
		}
		for (ShaderText.Block block : shader.buffers) {
			String resource = "buffer_" + block.binding();
			String name = ShaderText.PREFIX + resource;
			boolean write = !block.qualifiers().contains("readonly");
			storageBuffer(block.binding(), resource);
			addStorage(step, name, resource, write);
		}
		return renamed;
	}

	private static void addInput(Step step, String name, Input input, Map<String, String> renamed) {
		String unique = name;
		for (int i = 2; ; i++) {
			int at = -1;
			for (int k = 0; k < step.inputNames.size(); k++) {
				if (step.inputNames.get(k).equals(unique) && step.inputs.get(k).compare() == input.compare()) {
					at = k;
				}
			}
			if (at < 0) {
				step.input(input, unique);
				break;
			}
			if (step.inputs.get(at).equals(input)) {
				break;
			}
			unique = name + "_" + i;
		}
		if (!unique.equals(name)) {
			renamed.put(name, unique);
		}
	}

	private static void addStorage(Step step, String name, String resource, boolean write) {
		int at = step.storageNames.indexOf(name);
		if (at < 0) {
			step.storageNames.add(name);
			step.storage.add(new PackDefinition.Storage(resource, write, Mip.BASE));
		} else if (write) {
			step.storage.set(at, new PackDefinition.Storage(resource, true, Mip.BASE));
		}
	}

	private void image(Step step, ShaderText shader, ShaderText.Variable variable) throws PackError {
		String name = variable.name();
		String resource;
		int number = name.startsWith("colorimg") ? Directives.buffer("colortex" + name.substring(8)) : -1;
		int shadow = name.startsWith("shadowcolorimg") ? Directives.shadowColor("shadowcolor" + name.substring(14)) : -1;
		if (number >= 0) {
			resource = this.colors[number].now();
		} else if (shadow >= 0 && shadow < SHADOW_COLORS) {
			resource = this.shadowColors[shadow].now();
		} else if (this.images.containsKey(name)) {
			resource = this.images.get(name).resource;
		} else {
			resource = nothing(variable.type());
		}
		addStorage(step, name, resource, !variable.qualifiers().contains("readonly"));
	}

	private void storageBuffer(int binding, String resource) throws PackError {
		if (this.buffers.containsKey(resource)) {
			return;
		}
		Setting size = new Setting(16.0, null);
		int line = 1;
		for (Properties.Entry entry : this.properties.entries()) {
			if (entry.key().equals("bufferObject." + binding)) {
				List<String> words = entry.words();
				line = entry.line();
				try {
					double bytes = Double.parseDouble(words.getFirst());
					size = words.size() > 3 && words.get(1).equals("true")
						? new Setting(0.0, (long) bytes + " * screen_width * " + Double.parseDouble(words.get(2)) + " * screen_height * " + Double.parseDouble(words.get(3)))
						// packs forget the padding at the end of a block, OpenGL lets them
						: new Setting(Math.ceil(bytes / 256.0) * 256.0, null);
				} catch (NumberFormatException e) {
					throw new PackError(this.properties.file(), line, entry.key() + ": the size is no number");
				}
			}
		}
		this.buffers.put(resource, new PackDefinition.Buffer(resource, size, false, line));
	}

	private static Input input(String resource, boolean nearest, Wrap wrap, boolean levels) {
		return new Input(resource, nearest, false, wrap, levels ? Mip.ALL : Mip.BASE);
	}

	/** What a sampler of an old pack reads. */
	private Input sampler(Step step, ShaderText shader, ShaderText.Variable variable, boolean terrain) throws PackError {
		String name = variable.name().equals(ShaderText.PREFIX + "texture") ? "texture" : variable.name();
		String type = variable.type();
		boolean compare = type.endsWith("Shadow");
		Input custom = customTexture(step.group, name, type);
		if (custom != null) {
			return custom;
		}
		if (this.imageSamplers.containsKey(name)) {
			Custom image = this.imageSamplers.get(name);
			return fits(type, image.format, image.volume) ? input(image.resource, image.nearest, Wrap.CLAMP, false) : nothingInput(type);
		}
		switch (name) {
			case "noisetex" -> {
				return fits(type, TextureFormat.RGBA8, false) ? noise() : nothingInput(type);
			}
			case "depthtex0", "gdepthtex" -> {
				return depth(step.phase == Phase.AFTER ? DEPTH_ALL : DEPTH_SOLID, type);
			}
			case "depthtex1" -> {
				return depth(DEPTH_SOLID, type);
			}
			case "depthtex2" -> {
				return depth(DEPTH_WORLD, type);
			}
			case "dhDepthTex", "dhDepthTex0" -> {
				return farDepth(step.phase == Phase.AFTER ? DEPTH_FAR_ALL : DEPTH_FAR_SOLID, type);
			}
			case "dhDepthTex1" -> {
				return farDepth(DEPTH_FAR_SOLID, type);
			}
			case "normals", "specular" -> {
				return material(name, terrain);
			}
			case "lightmap" -> {
				return type.equals("sampler2D") ? input(PackDefinition.GAME_LIGHTMAP, false, Wrap.CLAMP, false) : nothingInput(type);
			}
			default -> {
			}
		}
		boolean hardware = name.startsWith("shadowtex") && name.endsWith("HW");
		int map = switch (hardware ? name.substring(0, name.length() - 2) : name) {
			case "shadowtex0", "watershadow" -> 0;
			case "shadowtex1" -> 1;
			case "shadow" -> shader.opaque.containsKey("watershadow") ? 1 : 0;
			default -> -1;
		};
		if (map >= 0) {
			if (volume(type) || !numbers(type).isEmpty()) {
				return nothingInput(type);
			}
			boolean nearest = this.directives.on("shadowtex" + map + "Nearest", "shadow" + map + "MinMagNearest") || map == 0 && this.directives.on("shadowtexNearest");
			String resource = map == 0 && this.shadowLayer ? PackDefinition.SHADOW_DEPTH_TRANSLUCENT : PackDefinition.SHADOW_DEPTH;
			return new Input(resource, nearest, compare, Wrap.CLAMP, Mip.ALL);
		}
		int shadow = Directives.shadowColor(name);
		int number = step.group.equals("gbuffers") || !Translator.BASE_TEXTURE.contains(variable.name()) ? Directives.buffer(name) : 0;
		Buffer buffer = shadow >= 0 && shadow < SHADOW_COLORS && this.shadowMap ? this.shadowColors[shadow] : number >= 0 ? this.colors[number] : null;
		if (buffer == null || !fits(type, buffer.format, false)) {
			return nothingInput(type);
		}
		boolean levels = !buffer.shadow && step.type != PassType.TERRAIN && step.type != PassType.TRANSLUCENT && Directives.mipmaps(shader, buffer.number);
		buffer.mipmaps |= levels;
		boolean nearest = buffer.format.integer() || buffer.shadow && this.directives.on("shadowcolor" + shadow + "Nearest", "shadowColor" + shadow + "Nearest",
			"shadowColor" + shadow + "MinMagNearest");
		return input(buffer.now(), nearest, Wrap.CLAMP, levels);
	}

	/** Without that land the depth is 1.0 everywhere, as where there is none of it. */
	private Input farDepth(String resource, String type) {
		return this.farLand ? depth(resource, type) : type.equals("sampler2D") ? white() : nothingInput(type);
	}

	private Input depth(String resource, String type) {
		if (!type.equals("sampler2D")) {
			return nothingInput(type);
		}
		this.depths.add(resource);
		this.resources.computeIfAbsent(resource, name -> new Resource(name, TextureFormat.R32F, ONE, null, false, null, false, Mipmaps.NONE, null, 1));
		return input(resource, false, Wrap.CLAMP, false);
	}

	/** The maps of a resource pack for blocks. Models have theirs from the header, particles and what else the game draws has none: flat and dull. */
	private Input material(String name, boolean terrain) {
		boolean normals = name.equals("normals");
		String resource = terrain ? "atlas_" + name : "flat_" + name;
		if (terrain) {
			this.resources.computeIfAbsent(resource, key -> new Resource(key, TextureFormat.RGBA8, ONE, null, false, null, false, Mipmaps.NONE,
				new PackDefinition.FileTexture(normals ? "normal" : "specular", PackDefinition.FileKind.ATLAS, null), 1));
		} else {
			this.resources.computeIfAbsent(resource, key -> new Resource(key, TextureFormat.RGBA8, ONE, List.of(ONE, ONE), false,
				normals ? List.of(128.0 / 255.0, 128.0 / 255.0, 1.0, 1.0) : List.of(0.0, 0.0, 0.0, 0.0), false, Mipmaps.NONE, null, 1));
			this.unwritten.add(resource);
		}
		return input(resource, true, Wrap.CLAMP, false);
	}

	private Input white() {
		this.resources.computeIfAbsent("white", key -> new Resource(key, TextureFormat.RGBA8, ONE, List.of(ONE, ONE), false, List.of(1.0, 1.0, 1.0, 1.0), false, Mipmaps.NONE, null, 1));
		this.unwritten.add("white");
		return input("white", true, Wrap.CLAMP, false);
	}

	private Input noise() throws PackError {
		String path = property("texture.noise");
		if (path != null) {
			Input given = file("noise", path.strip(), Wrap.REPEAT, "sampler2D");
			if (given != null) {
				return given;
			}
		}
		if (!this.resources.containsKey(NOISE)) {
			int size = (int) Math.clamp(this.directives.number("noiseTextureResolution", 256.0), 1, 4096);
			byte[] texels = new byte[size * size * 4];
			new java.util.Random(0).nextBytes(texels);
			this.files.put("lumaris/noise.raw", texels);
			Setting side = new Setting(size, null);
			this.resources.put(NOISE, new Resource(NOISE, TextureFormat.RGBA8, ONE, List.of(side, side), false, null, false, Mipmaps.NONE,
				new PackDefinition.FileTexture("lumaris/noise.raw", PackDefinition.FileKind.RAW, null), 1));
		}
		return input(NOISE, false, Wrap.REPEAT, false);
	}

	/** Something that is not there reads as black, as it did in OpenGL: textures of other mods, for example. */
	private String nothing(String type) {
		TextureFormat format = numbers(type).equals("u") ? TextureFormat.R32UI : numbers(type).equals("i") ? TextureFormat.R32I : TextureFormat.RGBA8;
		boolean volume = volume(type);
		String name = "nothing_" + format.id() + (volume ? "_3d" : "");
		this.resources.computeIfAbsent(name, key -> new Resource(key, format, ONE, volume ? List.of(ONE, ONE, ONE) : List.of(ONE, ONE), false, List.of(0.0, 0.0, 0.0, 0.0), false,
			Mipmaps.NONE, null, 1));
		this.unwritten.add(name);
		return name;
	}

	private Input nothingInput(String type) {
		if (type.endsWith("Shadow")) {
			return new Input(PackDefinition.SHADOW_DEPTH, false, true, Wrap.CLAMP, Mip.ALL);
		}
		return input(nothing(type), true, Wrap.CLAMP, false);
	}

	/** {@code texture.<group>.<name>} and {@code customTexture.<name>}. The first kind hides a buffer only until a program of the chain writes the buffer. */
	private @Nullable Input customTexture(String group, String name, String type) throws PackError {
		int buffer = Directives.buffer(name);
		List<String> names = buffer < 0 ? List.of(name) : Directives.names(buffer, false);
		Input found = null;
		for (Properties.Entry entry : this.properties.entries()) {
			String key = entry.after("texture." + group + ".");
			String own = entry.after("customTexture.");
			if (key != null && !group.equals("gbuffers") && this.written.contains(buffer)) {
				continue;
			}
			if (key == null && own == null || !names.contains((key != null ? key : own).replaceFirst("\\.\\d+$", ""))) {
				continue;
			}
			Input input = file(entry.key(), entry.value().strip(), null, type);
			found = input != null ? input : found;
		}
		return found;
	}

	/**
	 * A texture from a file: {@code path}, or {@code path TEXTURE_3D internal width height depth format type} for one without a header.
	 *
	 * @param wrap null for what its .mcmeta says
	 * @return null if it is of another kind than the sampler
	 */
	private @Nullable Input file(String key, String value, @Nullable Wrap wrap, String type) throws PackError {
		List<String> words = List.of(value.split("\\s+"));
		String path = words.getFirst();
		String name = "file_" + Integer.toHexString(value.hashCode());
		boolean raw = words.size() > 1;
		boolean volume = raw && words.get(1).equals("TEXTURE_3D");
		if (volume(type) != volume || type.endsWith("Shadow")) {
			return null;
		}
		boolean blur = raw;
		boolean clamp = raw;
		String file;
		if (path.contains(":")) {
			file = "lumaris/" + path.replace(':', '/');
			byte[] bytes = GameTextures.read(path);
			if (bytes == null) {
				return nothingInput(type);
			}
			this.files.put(file, bytes);
		} else {
			file = "shaders/" + (path.startsWith("/") ? path.substring(1) : path);
			if (!this.pack.source().exists(file)) {
				return nothingInput(type);
			}
			if (this.pack.source().exists(file + ".mcmeta")) {
				String meta = this.pack.source().read(file + ".mcmeta").replaceAll("\\s", "");
				blur = meta.contains("\"blur\":true");
				clamp = meta.contains("\"clamp\":true");
			}
		}
		if (!raw) {
			if (!numbers(type).isEmpty()) {
				return nothingInput(type);
			}
			this.resources.computeIfAbsent(name, k -> new Resource(k, TextureFormat.RGBA8, ONE, null, false, null, false, Mipmaps.NONE,
				new PackDefinition.FileTexture(file, PackDefinition.FileKind.PNG, null), 1));
			return input(name, !blur && !key.equals("noise"), wrap != null ? wrap : clamp ? Wrap.CLAMP : Wrap.REPEAT, false);
		}
		try {
			int sides = volume ? 3 : words.get(1).equals("TEXTURE_1D") ? 1 : 2;
			List<Setting> size = new ArrayList<>();
			for (int i = 0; i < sides; i++) {
				size.add(new Setting(Integer.parseInt(words.get(3 + i)), null));
			}
			if (sides == 1) {
				size.add(ONE);
			}
			RawTexture texture = RawTexture.of(words.get(2), words.get(3 + sides), words.get(4 + sides));
			if (!numbers(type).equals(texture.format().numbers().prefix)) {
				return nothingInput(type);
			}
			String converted = "lumaris/" + name + ".raw";
			this.files.put(converted, texture.convert(this.pack.source().readBinary(file, 256 << 20)));
			this.resources.computeIfAbsent(name, k -> new Resource(k, texture.format(), ONE, List.copyOf(size), false, null, false, Mipmaps.NONE,
				new PackDefinition.FileTexture(converted, PackDefinition.FileKind.RAW, null), 1));
			return input(name, texture.format().integer(), wrap != null ? wrap : clamp ? Wrap.CLAMP : Wrap.REPEAT, false);
		} catch (IndexOutOfBoundsException | IllegalArgumentException e) {
			throw new PackError(this.properties.file(), key + ": " + (e.getMessage() != null ? e.getMessage() : "cannot be read"));
		}
	}

	// ---------------------------------------------------------------- the frame

	/** There is water in the shadow map: shadowtex0 has it, shadowtex1 does not. */
	private boolean shadowLayer;

	private List<LegacyPack.Program> chain(String name) {
		return this.programs.values().stream().filter(program -> program.name().matches(name + "\\d*")).toList();
	}

	/** Which buffers change sides after a program, by its targets and the {@code flip.} lines about it. */
	private Set<Buffer> turned(LegacyPack.Program program, boolean shadow) throws PackError {
		Set<Buffer> out = new LinkedHashSet<>();
		if (program.draws()) {
			targets(text(Stage.FRAGMENT, program.fragment()), shadow).values().forEach(out::add);
		}
		flips(program.name(), out);
		return out;
	}

	private void flips(String place, Set<Buffer> out) {
		for (Properties.Entry entry : this.properties.entries()) {
			String name = entry.after("flip." + place + ".");
			int number = name == null ? -1 : Directives.buffer(name);
			if (number >= 0 && entry.value().strip().equals("true")) {
				out.add(this.colors[number]);
			} else if (number >= 0) {
				out.remove(this.colors[number]);
			}
		}
	}

	/** The buffer behind every output that a fragment shader writes, by the number of the output. */
	private Map<Integer, Buffer> targets(ShaderText fragment, boolean shadow) {
		int[] listed = Directives.targets(fragment);
		Set<Integer> written = new java.util.TreeSet<>(fragment.fragData);
		fragment.colors.forEach((number, variable) -> {
			if (fragment.uses(variable.name())) {
				written.add(number);
			}
		});
		Map<Integer, Buffer> out = new LinkedHashMap<>();
		for (int number : written) {
			int target = listed == null ? number : number < listed.length ? listed[number] : -1;
			Buffer[] family = shadow ? this.shadowColors : this.colors;
			if (target >= 0 && target < family.length && !out.containsValue(family[target])) {
				out.put(number, family[target]);
			}
		}
		return out;
	}

	private static final List<String> BEFORE_WORLD = List.of("begin", "shadowcomp", "prepare");
	private static final List<String> AFTER_WORLD = List.of("deferred", "composite", "final");

	/** Counts the turns of the whole frame first: a buffer that is not cleared has to start the next frame with the side it ended on. */
	private void countTurns() throws PackError {
		for (List<String> chains : List.of(BEFORE_WORLD, AFTER_WORLD)) {
			for (String chain : chains) {
				if (chain.equals("shadowcomp") && !this.shadowMap || chain.equals("final")) {
					continue;
				}
				for (LegacyPack.Program program : chain(chain)) {
					turned(program, chain.equals("shadowcomp")).forEach(buffer -> buffer.turns++);
				}
			}
		}
		for (Buffer[] family : List.of(this.colors, this.shadowColors)) {
			for (Buffer buffer : family) {
				buffer.history = !buffer.clears && buffer.turns % 2 == 1;
			}
		}
	}

	void build() throws PackError {
		LegacyPack.Program terrain = ProgramNames.find(this.programs, "gbuffers_terrain");
		LegacyPack.Program shadow = ProgramNames.find(this.programs, "shadow_solid");
		this.drawsWorld = terrain != null;
		this.farLand = this.drawsWorld && ProgramNames.find(this.programs, ProgramNames.FAR_TERRAIN) != null;
		this.shadowMap = shadow != null && !isOff("shadow.enabled");
		this.shadowLayer = this.shadowMap && !isOff("shadowTranslucent");
		countTurns();

		computes("setup", this.early, Phase.BEFORE, true);
		clearToFog();
		fullscreen("begin", this.early, Phase.BEFORE);
		if (this.shadowMap) {
			shadowPass();
			fullscreen("shadowcomp", this.early, Phase.BEFORE);
		}
		fullscreen("prepare", this.early, Phase.BEFORE);
		int afterWorld;
		if (this.drawsWorld) {
			skyPass();
			terrainPass();
			afterWorld = this.early.size();
		} else {
			afterWorld = this.early.size();
			copyGame();
		}
		int beforeDeferred = this.late.size();
		fullscreen("deferred", this.late, Phase.DEFERRED);
		int beforeTranslucent = this.late.size();
		if (this.drawsWorld) {
			translucentPass();
		}
		int beforeComposite = this.late.size();
		fullscreen("composite", this.late, Phase.AFTER);
		finalPass();

		// from the back, so that the places stay right
		if (this.depths.contains(DEPTH_FAR_ALL)) {
			this.depths.add(DEPTH_FAR_SOLID);
			depth(DEPTH_FAR_SOLID, "sampler2D");
			this.late.add(beforeComposite, farDepthStep(DEPTH_FAR_ALL, PackDefinition.TRANSLUCENT_DEPTH, true));
		}
		if (this.depths.contains(CENTER_DEPTH)) {
			this.depths.add(DEPTH_SOLID);
			depth(DEPTH_SOLID, "sampler2D");
			this.late.add(beforeDeferred, centerDepth());
		}
		if (this.depths.contains(DEPTH_ALL)) {
			this.late.add(beforeComposite + (this.depths.contains(CENTER_DEPTH) ? 1 : 0), depthStep(DEPTH_ALL, this.drawsWorld ? PackDefinition.TRANSLUCENT_DEPTH : PackDefinition.SCENE_DEPTH, true));
		}
		if (this.depths.contains(DEPTH_SOLID)) {
			if (this.drawsWorld) {
				// not the game's depth: by now that has the beams and names the game draws over the picture
				this.depths.add(DEPTH_WORLD);
				depth(DEPTH_WORLD, "sampler2D");
			}
			this.late.add(beforeDeferred, depthStep(DEPTH_SOLID, this.drawsWorld ? DEPTH_WORLD : PackDefinition.SCENE_DEPTH, true));
		}
		if (this.depths.contains(DEPTH_WORLD)) {
			if (this.drawsWorld) {
				this.early.add(afterWorld, depthStep(DEPTH_WORLD, PackDefinition.SCENE_DEPTH, false));
			} else {
				this.late.addFirst(depthStep(DEPTH_WORLD, PackDefinition.SCENE_DEPTH, false));
			}
		}
		if (this.depths.contains(DEPTH_FAR_SOLID)) {
			this.early.add(afterWorld, farDepthStep(DEPTH_FAR_SOLID, PackDefinition.SCENE_DEPTH, false));
		}
	}

	// ---------------------------------------------------------------- passes of ours

	/** A fullscreen pass with a fragment shader of ours; its inputs have to be added. */
	private Step own(String name, Phase phase, String output, String fragment, Map<String, Blend> blend) {
		Step step = new Step(name, PassType.FULLSCREEN, "composite", phase);
		step.outputs.add(output);
		String path = "<" + name + ">";
		this.sources.put(path, "#version 460\n" + fragment);
		Program program = new Program(null, null, null, null, path, null, blend);
		step.finish = () -> step.pass(program, null, null, false, null, null, null, Map.of(), Map.of(), null, null);
		return step;
	}

	/** Buffer 0 starts as the colour of the fog. */
	private void clearToFog() {
		Buffer first = this.colors[0];
		if (first.clears && this.directives.clearColor(0, false) == null) {
			this.early.add(own("fog_colour", Phase.BEFORE, first.now(), """
				#include <lumaris.glsl>
				layout(location = 0) out vec4 color;
				void main() {
				    color = vec4(frame.fogColor.rgb, 1.0);
				}
				""", Map.of()));
		}
	}

	/** A pack without programs for the world works on the picture of the game. */
	private void copyGame() {
		Step step = own("game_picture", Phase.DEFERRED, this.colors[0].now(), """
			uniform sampler2D scene;
			layout(location = 0) out vec4 color;
			void main() {
			    color = texelFetch(scene, ivec2(gl_FragCoord.xy), 0);
			}
			""", Map.of());
		step.input(Input.unfiltered(PackDefinition.SCENE_COLOR), "scene");
		this.late.add(step);
	}

	/** The depth of OpenGL: 0 near, 1 far, and the hand squeezed into the front of it. */
	private Step depthStep(String output, String from, boolean hand) {
		Step step = own(output, Phase.DEFERRED, output, """
			uniform sampler2D world;
			%s
			layout(location = 0) out float depth;
			void main() {
			    ivec2 at = ivec2(gl_FragCoord.xy);
			    depth = texelFetch(world, at, 0).r;
			    %s
			    %s
			}
			""".formatted(hand ? "uniform sampler2D hand;" : "", from.equals(DEPTH_WORLD) ? "" : "depth = 1.0 - depth;", hand ? """
			float near = texelFetch(hand, at, 0).r;
			    if (near > 0.0) {
			        depth = 0.5 + %s * (0.5 - near);
			    }""".formatted(HAND_DEPTH) : ""), Map.of());
		step.input(Input.unfiltered(from), "world");
		if (hand) {
			step.input(Input.unfiltered(PackDefinition.HAND_DEPTH), "hand");
		}
		return step;
	}

	/**
	 * The depth of the land of Distant Horizons out of the one depth there is, where it is behind everything else ({@link PackDefinition#FAR_BEHIND}).
	 * {@code water}: where something near is in front, at least the land without water is known.
	 */
	private Step farDepthStep(String output, String from, boolean water) {
		Step step = own(output, Phase.DEFERRED, output, """
			uniform sampler2D world;
			%s
			layout(location = 0) out float depth;
			void main() {
			    ivec2 at = ivec2(gl_FragCoord.xy);
			    float land = texelFetch(world, at, 0).r * %s;
			    depth = land <= 1.0 ? 1.0 - land : %s;
			}
			""".formatted(water ? "uniform sampler2D solid;" : "", 1.0 / PackDefinition.FAR_BEHIND, water ? "texelFetch(solid, at, 0).r" : "1.0"), Map.of());
		step.input(Input.unfiltered(from), "world");
		if (water) {
			step.input(Input.unfiltered(DEPTH_FAR_SOLID), "solid");
		}
		return step;
	}

	/** {@code MC_HAND_DEPTH}. */
	static final double HAND_DEPTH = 0.125;

	private Step centerDepth() {
		Step step = own("centre_depth", Phase.DEFERRED, CENTER_DEPTH, """
			#include <lumaris.glsl>
			uniform sampler2D world;
			uniform sampler2D last;
			layout(location = 0) out float depth;
			void main() {
			    float now = texelFetch(world, textureSize(world, 0) / 2, 0).r;
			    float before = texelFetch(last, ivec2(0), 0).r;
			    depth = frame.historyValid == 0 || before <= 0.0 ? now : mix(now, before, exp2(-frame.deltaTime / %s));
			}
			""".formatted(Math.max(0.001, this.directives.number("centerDepthHalflife", 1.0) / 10.0)), Map.of());
		step.input(Input.unfiltered(DEPTH_SOLID), "world");
		step.input(Input.unfiltered(PackDefinition.PREV_PREFIX + CENTER_DEPTH), "last");
		return step;
	}

	// ---------------------------------------------------------------- chains

	/** Buffers the chain at hand has written so far. */
	private final Set<Integer> written = new HashSet<>();

	private void fullscreen(String chain, List<Step> steps, Phase phase) throws PackError {
		boolean shadow = chain.equals("shadowcomp");
		this.written.clear();
		Set<Buffer> before = new LinkedHashSet<>();
		flips(chain + "_pre", before);
		before.forEach(buffer -> buffer.turned = !buffer.turned);
		for (LegacyPack.Program program : chain(chain)) {
			computes(program, steps, phase, false);
			if (!program.draws()) {
				turn(program, shadow);
				continue;
			}
			ShaderText vertex = text(Stage.VERTEX, program.vertex());
			ShaderText fragment = text(Stage.FRAGMENT, program.fragment());
			Step step = new Step(program.name(), PassType.FULLSCREEN, group(program.name()), phase);
			Map<String, String> names = new HashMap<>(bind(step, vertex, Translator.Kind.FULLSCREEN));
			names.putAll(bind(step, fragment, Translator.Kind.FULLSCREEN));
			Map<Integer, Integer> locations = new HashMap<>();
			Set<Integer> opaque = new HashSet<>();
			Map<String, Blend> blend = new HashMap<>();
			targets(fragment, shadow).forEach((number, buffer) -> {
				String target = buffer.side(!buffer.turned);
				locations.put(number, step.outputs.size());
				step.outputs.add(target);
				Blend rule = blend(List.of(program.name()), buffer);
				blend.put(target, rule != null ? rule : Blend.OFF);
				if (buffer.noAlpha && !blend.get(target).enabled()) {
					opaque.add(number);
				}
			});
			String scale = property("scale." + program.name());
			step.finish = () -> step.pass(translate(program, vertex, fragment, "", new Translator.Use(Translator.Kind.FULLSCREEN, locations, null, "0", 1.0, Translator.Models.ALL, null, names, opaque, scale, List.of()),
				null, blend), null, null, false, null, null, null, Map.of(), Map.of(), null, null);
			if (!step.outputs.isEmpty() || step.writesStorage()) {
				steps.add(step);
			}
			turn(program, shadow);
		}
	}

	private void turn(LegacyPack.Program program, boolean shadow) throws PackError {
		for (Buffer buffer : turned(program, shadow)) {
			buffer.turned = !buffer.turned;
			if (!shadow) {
				this.written.add(buffer.number);
			}
		}
	}

	private Program translate(LegacyPack.Program program, ShaderText vertex, ShaderText fragment, String what, Translator.Use use, @Nullable List<String> writes, Map<String, Blend> blend) {
		Translator.Shaders out = Translator.graphics(vertex, null, fragment, this.uniforms, use);
		String v = vertex.path + what;
		String f = fragment.path + what;
		this.sources.put(v, out.vertex());
		this.sources.put(f, out.fragment());
		return new Program(v, null, null, null, f, writes, Map.copyOf(blend));
	}

	private void computes(String chain, List<Step> steps, Phase phase, boolean once) throws PackError {
		for (LegacyPack.Program program : chain(chain)) {
			computes(program, steps, phase, once);
		}
	}

	private void computes(LegacyPack.Program program, List<Step> steps, Phase phase, boolean once) throws PackError {
		for (String path : program.computes()) {
			ShaderText text = text(Stage.COMPUTE, path);
			String name = path.substring(path.lastIndexOf('/') + 1, path.length() - ".csh".length());
			Step step = new Step(name + "_compute", PassType.COMPUTE, group(program.name()), phase);
			Map<String, String> names = bind(step, text, Translator.Kind.FULLSCREEN);
			if (!step.writesStorage()) {
				continue;
			}
			double[] groups = Directives.vector(text, "workGroups", 3);
			double[] share = Directives.vector(text, "workGroupsRender", 2);
			List<Setting> invocations = groups != null
				? Arrays.stream(groups).mapToObj(count -> new Setting(count, null)).toList()
				: List.of(new Setting(0.0, "screen_width * " + (share != null ? share[0] : 1.0)), new Setting(0.0, "screen_height * " + (share != null ? share[1] : 1.0)), ONE);
			PackDefinition.Indirect indirect = indirect(name, step);
			step.finish = () -> {
				this.sources.put(text.path, Translator.compute(text, this.uniforms, names));
				return step.pass(null, text.path, indirect == null ? invocations : null, indirect != null || groups != null, null, null, null, Map.of(), Map.of(), indirect,
					once ? new PackDefinition.Update(null, null, null, null, null, false) : null);
			};
			steps.add(step);
		}
	}

	/** {@code indirect.<program> = <buffer> <offset>}: the counts are workgroups. */
	private PackDefinition.@Nullable Indirect indirect(String program, Step step) throws PackError {
		String value = property("indirect." + program);
		if (value == null) {
			return null;
		}
		String[] words = value.strip().split("\\s+");
		try {
			String resource = "buffer_" + Integer.parseInt(words[0]);
			storageBuffer(Integer.parseInt(words[0]), resource);
			Setting most = new Setting(65535.0, null);
			return new PackDefinition.Indirect(resource, Integer.parseInt(words[1]), List.of(most, most, most));
		} catch (NumberFormatException | ArrayIndexOutOfBoundsException e) {
			throw new PackError(this.properties.file(), "indirect." + program + ": expected a buffer object and an offset");
		}
	}

	/** Buffer 0 or what {@code final} makes of it, with what the game drew by itself on top. */
	private void finalPass() throws PackError {
		this.resources.put(SCREEN, new Resource(SCREEN, TextureFormat.RGBA8, ONE, null, false, null, false, Mipmaps.NONE, null, 1));
		LegacyPack.Program program = this.programs.get("final");
		if (program != null) {
			computes(program, this.late, Phase.AFTER, false);
		}
		if (program != null && program.draws()) {
			ShaderText vertex = text(Stage.VERTEX, program.vertex());
			ShaderText fragment = text(Stage.FRAGMENT, program.fragment());
			Step step = new Step("final", PassType.FULLSCREEN, "composite", Phase.AFTER);
			Map<String, String> names = new HashMap<>(bind(step, vertex, Translator.Kind.FULLSCREEN));
			names.putAll(bind(step, fragment, Translator.Kind.FULLSCREEN));
			step.outputs.add(SCREEN);
			step.finish = () -> step.pass(translate(program, vertex, fragment, "", new Translator.Use(Translator.Kind.FULLSCREEN, Map.of(0, 0), null, "0", 1.0, Translator.Models.ALL, null, names,
				Set.of(0), property("scale.final"), List.of()), null, Map.of()), null, null, false, null, null, null, Map.of(), Map.of(), null, null);
			this.late.add(step);
		} else {
			Step step = own("to_screen", Phase.AFTER, SCREEN, """
				uniform sampler2D picture;
				layout(location = 0) out vec4 color;
				void main() {
				    color = vec4(texelFetch(picture, ivec2(gl_FragCoord.xy), 0).rgb, 1.0);
				}
				""", Map.of());
			step.input(Input.unfiltered(this.colors[0].now()), "picture");
			this.late.add(step);
		}
		if (this.drawsWorld) {
			// name tags, the outline of the block and whatever else no program of the pack takes
			Step step = own("game_overlay", Phase.AFTER, SCREEN, """
				uniform sampler2D scene;
				layout(location = 0) out vec4 color;
				void main() {
				    color = texelFetch(scene, ivec2(gl_FragCoord.xy), 0);
				    if (color == vec4(0.0)) {
				        discard;
				    }
				}
				""", Map.of(SCREEN, Blend.OVER));
			step.input(Input.unfiltered(PackDefinition.SCENE_COLOR), "scene");
			this.late.add(step);
		}
	}

	// ---------------------------------------------------------------- blending and alpha tests

	/** {@code blend.<program>} and {@code blend.<program>.<buffer>}; null if the pack says nothing. */
	private @Nullable Blend blend(List<String> programs, Buffer buffer) {
		for (String program : programs) {
			for (Properties.Entry entry : this.properties.entries()) {
				String key = entry.after("blend." + program + ".");
				if (key != null && (buffer.shadow ? Directives.shadowColor(key) : Directives.buffer(key)) == buffer.number) {
					return blend(entry.words());
				}
			}
			String all = property("blend." + program);
			if (all != null) {
				return blend(List.of(all.strip().split("\\s+")));
			}
		}
		return null;
	}

	private static Blend blend(List<String> words) {
		if (words.size() < 4) {
			return Blend.OFF;
		}
		BlendFactor[] factors = new BlendFactor[4];
		for (int i = 0; i < 4; i++) {
			factors[i] = BlendFactor.byId(words.get(i).toLowerCase(java.util.Locale.ROOT));
			if (factors[i] == null) {
				return Blend.OFF;
			}
		}
		return new Blend(true, BlendOp.ADD, factors[0], factors[1], factors[2], factors[3]);
	}

	/** {@code usual}: for a pack that says nothing. */
	private Translator.@Nullable AlphaTest alphaTest(List<String> programs, Translator.@Nullable AlphaTest usual) {
		for (String program : programs) {
			String value = property("alphaTest." + program);
			if (value == null) {
				continue;
			}
			String[] words = value.strip().split("\\s+");
			String reference = words.length > 1 ? words[1] : "0.1";
			try {
				reference = Double.toString(Double.parseDouble(reference));
			} catch (NumberFormatException e) {
				return usual;
			}
			String test = switch (words[0]) {
				case "NEVER" -> "true";
				case "LESS" -> "!(alpha() < " + reference + ")";
				case "EQUAL" -> "alpha() != " + reference;
				case "LEQUAL" -> "!(alpha() <= " + reference + ")";
				case "GREATER" -> "!(alpha() > " + reference + ")";
				case "NOTEQUAL" -> "alpha() == " + reference;
				case "GEQUAL" -> "!(alpha() >= " + reference + ")";
				default -> null;
			};
			return test == null ? null : new Translator.AlphaTest(test, reference);
		}
		return usual;
	}

	// ---------------------------------------------------------------- the world

	private static final Blend TRANSLUCENT = Blend.PRESETS.get("alpha");
	private static final Blend GLOW = new Blend(true, BlendOp.ADD, BlendFactor.SRC_ALPHA, BlendFactor.ONE, BlendFactor.ZERO, BlendFactor.ONE);

	/** How one program draws a part of the world. */
	private record Part(String wanted, Translator.Kind kind, String stage, Translator.@Nullable AlphaTest alphaTest, @Nullable Blend blend, Translator.Models models,
		@Nullable String hidden) {
		Part(String wanted, Translator.Kind kind, String stage, Translator.@Nullable AlphaTest alphaTest, @Nullable Blend blend) {
			this(wanted, kind, stage, alphaTest, blend, Translator.Models.ALL, null);
		}
	}

	private static String stage(String name) {
		return Integer.toString(Macros.STAGES.indexOf(name));
	}

	/** The program for a part of the world as a program of the step, which gets the inputs and targets it needs. Null if there is none. */
	private @Nullable World world(Step step, Part part, boolean shadow) throws PackError {
		LegacyPack.Program program = ProgramNames.find(this.programs, part.wanted);
		ShaderText vertex;
		ShaderText geometry = null;
		ShaderText fragment;
		if (program != null) {
			vertex = text(Stage.VERTEX, program.vertex());
			geometry = program.geometry() == null || part.kind == Translator.Kind.FAR ? null : text(Stage.GEOMETRY, program.geometry());
			fragment = text(Stage.FRAGMENT, program.fragment());
		} else {
			boolean textured = !part.wanted.equals("gbuffers_skybasic");
			vertex = DefaultShaders.vertex();
			fragment = DefaultShaders.fragment(textured);
		}
		Map<String, String> names = new HashMap<>(bind(step, vertex, part.kind));
		if (geometry != null) {
			names.putAll(bind(step, geometry, part.kind));
		}
		names.putAll(bind(step, fragment, part.kind));
		Map<Integer, Buffer> targets = targets(fragment, shadow);
		targets.values().forEach(buffer -> {
			if (!step.outputs.contains(buffer.now())) {
				step.outputs.add(buffer.now());
			}
		});
		int rank = 0;
		for (Buffer buffer : targets.values()) {
			step.ranks.merge(buffer.now(), rank++, Math::min);
		}
		Map<Buffer, String> sides = new HashMap<>();
		targets.values().forEach(buffer -> sides.put(buffer, buffer.now()));
		return new World(step, part, program, vertex, geometry, fragment, names, targets, sides);
	}

	/** @param sides the side of each target at this point of the frame: when the shaders are written, all buffers have made their turns */
	private record World(Step step, Part part, LegacyPack.@Nullable Program program, ShaderText vertex, @Nullable ShaderText geometry, ShaderText fragment, Map<String, String> names,
		Map<Integer, Buffer> targets, Map<Buffer, String> sides) {}

	private Program make(World world, Map<String, Program> others) {
		Part part = world.part;
		List<String> rules = world.program == null ? List.of(part.wanted) : List.of(part.wanted, world.program.name());
		Map<Integer, Integer> locations = new HashMap<>();
		Map<String, Blend> blend = new HashMap<>();
		Set<Integer> opaque = new HashSet<>();
		List<String> writes = new ArrayList<>();
		world.targets.forEach((number, buffer) -> {
			String name = world.sides.get(buffer);
			int at = world.step.outputs.indexOf(name);
			if (at < 0) {
				return;
			}
			locations.put(number, at);
			writes.add(name);
			Blend rule = blend(rules, buffer);
			if (rule == null) {
				rule = part.blend;
			}
			if (rule != null || buffer.format.integer()) {
				blend.put(name, buffer.format.integer() ? Blend.OFF : rule);
			}
			if (buffer.noAlpha && (rule == null || !rule.enabled())) {
				opaque.add(number);
			}
		});
		Translator.Use use = new Translator.Use(part.kind, locations, alphaTest(rules, part.alphaTest), part.stage, aoShare(), part.models, part.hidden, world.names, opaque, null, this.holders);
		String what = " (" + part.wanted + (part.models == Translator.Models.BLOCK_ENTITIES ? ", block entities" : "")
			+ (world.step.type == PassType.TRANSLUCENT ? ", translucent" : "") + ")";
		Translator.Shaders out = Translator.graphics(world.vertex, world.geometry, world.fragment, this.uniforms, use);
		this.sources.put(world.vertex.path + what, out.vertex());
		this.sources.put(world.fragment.path + what, out.fragment());
		if (out.geometry() != null) {
			this.sources.put(world.geometry.path + what, out.geometry());
		}
		return new Program(world.vertex.path + what, null, null, out.geometry() == null ? null : world.geometry.path + what, world.fragment.path + what, List.copyOf(writes), Map.copyOf(blend), Map.copyOf(others));
	}

	/** How much of the darkness in corners of blocks is kept; negative: it goes into the alpha of the colour. */
	private double aoShare() {
		double level = Math.clamp(this.directives.number("ambientOcclusionLevel", 1.0), 0.0, 1.0);
		return "true".equals(property("separateAo")) ? -level : level;
	}

	/** GLSL: of sun and moon it is the moon that is drawn. The matrix of the draw has the middle of the quad. */
	private static final String MOON = "dot(gameDraw.modelView[3].xyz, moonPosition) > 0.0";

	private void skyPass() throws PackError {
		Step step = new Step("sky", PassType.SKY, "gbuffers", Phase.WORLD);
		String stages = "gameElement() == GAME_SUNRISE ? " + stage("SUNSET") + " : gameElement() == GAME_STARS ? " + stage("STARS") + " : gameElement() == GAME_CELESTIAL ? ("
			+ MOON + " ? " + stage("MOON") + " : " + stage("SUN") + ") : " + stage("SKY");
		String stars = isOff("stars") ? "gameElement() == GAME_STARS" : null;
		String sunAndMoon = !isOff("sun") && !isOff("moon") ? null
			: "gameElement() == GAME_CELESTIAL" + (isOff("sun") && isOff("moon") ? "" : isOff("moon") ? " && " + MOON : " && !(" + MOON + ")");
		World basic = world(step, new Part("gbuffers_skybasic", Translator.Kind.GAME, stages, null, null, Translator.Models.ALL, stars), false);
		World textured = world(step, new Part("gbuffers_skytextured", Translator.Kind.GAME, stages, null, null, Translator.Models.ALL, sunAndMoon), false);
		step.finish = () -> {
			Program texturedProgram = make(textured, Map.of());
			return step.pass(make(basic, Map.of("celestial", texturedProgram, "end_sky", texturedProgram)), null, null, false, null, null, null, Map.of(), Map.of(), null, null);
		};
		this.early.add(step);
	}

	/** What draws models: one program for all, or one for entities and one for block entities. */
	private record ModelPrograms(@Nullable World entities, @Nullable World blockEntities) {}

	/** @param entities the name of the program for entities, null if they are not drawn; {@code blocks}: the same for block entities */
	private ModelPrograms models(Step step, @Nullable String entities, @Nullable String blocks, Translator.Kind kind, Blend blend) throws PackError {
		boolean all = entities != null && blocks != null && ProgramNames.find(this.programs, entities) == ProgramNames.find(this.programs, blocks);
		World first = entities == null ? null
			: world(step, new Part(entities, kind, stage("ENTITIES"), CUTOUT, blend, all ? Translator.Models.ALL : Translator.Models.ENTITIES, null), kind.shadow());
		World second = blocks == null || all ? null : world(step, new Part(blocks, kind, stage("BLOCK_ENTITIES"), CUTOUT, blend, Translator.Models.BLOCK_ENTITIES, null), kind.shadow());
		return new ModelPrograms(first, second);
	}

	private @Nullable Program make(ModelPrograms models) {
		Program blocks = models.blockEntities == null ? null : make(models.blockEntities, Map.of());
		if (models.entities == null) {
			return blocks;
		}
		return make(models.entities, blocks == null ? Map.of() : Map.of(Program.BLOCK_ENTITIES, blocks));
	}

	private static final Translator.AlphaTest CUTOUT = cutout("entityAlphaCutout");
	private static final Translator.AlphaTest TERRAIN_CUTOUT = cutout("terrainAlphaCutout");
	private static final Translator.AlphaTest TENTH = new Translator.AlphaTest("alpha() < 0.1", "0.1");

	private static Translator.AlphaTest cutout(String limit) {
		return new Translator.AlphaTest(limit + " > 0.0 && alpha() < " + limit, limit);
	}

	private void terrainPass() throws PackError {
		Step step = new Step("gbuffers", PassType.TERRAIN, "gbuffers", Phase.WORLD);
		World terrain = world(step, new Part("gbuffers_terrain", Translator.Kind.TERRAIN, "terrainAlphaCutout > 0.0 ? " + stage("TERRAIN_CUTOUT") + " : " + stage("TERRAIN_SOLID"),
			TERRAIN_CUTOUT, Blend.OFF), false);
		ModelPrograms models = models(step, "gbuffers_entities", "gbuffers_block", Translator.Kind.ENTITIES, Blend.OFF);
		World beams = world(step, new Part("gbuffers_beaconbeam", Translator.Kind.ENTITIES, stage("BLOCK_ENTITIES"), null, Blend.OFF), false);
		World land = this.farLand ? world(step, new Part(ProgramNames.FAR_TERRAIN, Translator.Kind.FAR, stage("TERRAIN_SOLID"), null, Blend.OFF), false) : null;
		World hand = world(step, new Part("gbuffers_hand", Translator.Kind.HAND, stage("HAND_SOLID"), CUTOUT, Blend.OFF), false);
		step.finish = () -> {
			Program entities = make(models);
			step.far = land == null ? null : make(land, Map.of());
			Program portals = entities.others().getOrDefault(Program.BLOCK_ENTITIES, entities);
			return step.pass(make(terrain, Map.of()), null, null, false, null, entities, make(hand, Map.of()), Map.of(ModelPart.END_PORTALS, portals, ModelPart.BEAMS, make(beams, Map.of())), Map.of(), null, null);
		};
		this.early.add(step);
	}

	private void translucentPass() throws PackError {
		Step step = new Step("gbuffers_translucent", PassType.TRANSLUCENT, "gbuffers", Phase.TRANSLUCENT);
		World water = world(step, new Part("gbuffers_water", Translator.Kind.TERRAIN, stage("TERRAIN_TRANSLUCENT"), null, TRANSLUCENT), false);
		World farWater = this.farLand ? world(step, new Part(ProgramNames.FAR_WATER, Translator.Kind.FAR, stage("TERRAIN_TRANSLUCENT"), null, TRANSLUCENT), false) : null;
		ModelPrograms models = models(step, "gbuffers_entities_translucent", "gbuffers_block_translucent", Translator.Kind.ENTITIES, TRANSLUCENT);
		World eyes = world(step, new Part("gbuffers_spidereyes", Translator.Kind.ENTITIES, stage("ENTITIES"), CUTOUT, GLOW), false);
		World beams = world(step, new Part("gbuffers_beaconbeam", Translator.Kind.ENTITIES, stage("BLOCK_ENTITIES"), null, TRANSLUCENT), false);
		World hand = world(step, new Part("gbuffers_hand_water", Translator.Kind.HAND, stage("HAND_TRANSLUCENT"), CUTOUT, TRANSLUCENT), false);
		Map<GameCategory, World> game = new EnumMap<>(GameCategory.class);
		game.put(GameCategory.PARTICLES, world(step, new Part("gbuffers_particles_translucent", Translator.Kind.GAME, stage("PARTICLES"), TENTH, TRANSLUCENT), false));
		if (!isOff("weather")) {
			game.put(GameCategory.WEATHER, world(step, new Part("gbuffers_weather", Translator.Kind.GAME, stage("RAIN_SNOW"), TENTH, TRANSLUCENT), false));
		}
		if (!isOff("clouds")) {
			game.put(GameCategory.CLOUDS, world(step, new Part("gbuffers_clouds", Translator.Kind.GAME, stage("CLOUDS"), TENTH, TRANSLUCENT), false));
		}
		step.finish = () -> {
			Map<GameCategory, Program> programs = new EnumMap<>(GameCategory.class);
			for (Map.Entry<GameCategory, World> entry : game.entrySet()) {
				programs.put(entry.getKey(), make(entry.getValue(), Map.of()));
			}
			step.far = farWater == null ? null : make(farWater, Map.of());
			// the depth is no colour: the programs do not list it
			step.outputs.add(PackDefinition.TRANSLUCENT_DEPTH);
			return step.pass(make(water, Map.of()), null, null, false, null, make(models), make(hand, Map.of()),
				Map.of(ModelPart.EYES, make(eyes, Map.of()), ModelPart.BEAMS, make(beams, Map.of())), programs, null, null);
		};
		this.late.add(step);
	}

	/** A square map around the camera. */
	private PackDefinition.ShadowSettings shadowSettings(@Nullable Program water, boolean onlySeen) {
		double resolution = Math.clamp(this.directives.number("shadowMapResolution", 1024.0), PackParser.MIN_SHADOW_RESOLUTION, PackParser.MAX_SHADOW_RESOLUTION);
		return new PackDefinition.ShadowSettings(new Setting(resolution, null), new Setting(shadowReach(), null), new Setting(0.0, null), null,
			new PackDefinition.Choice(PackDefinition.CASCADE_FIT_CAMERA, null), List.of(), new Setting(0.0, null), List.of(), null, water, true, onlySeen);
	}

	/** Leaves an empty map behind for shaders that look at it in a dimension without shadows. */
	private Pass noShadows() {
		return new Step("shadow", PassType.SHADOW, "gbuffers", Phase.WORLD).pass(null, null, null, false, shadowSettings(null, false), null, null, Map.of(), Map.of(), null, null);
	}

	private void shadowPass() throws PackError {
		Step step = new Step("shadow", PassType.SHADOW, "gbuffers", Phase.WORLD);
		World terrain = world(step, new Part("shadow_cutout", Translator.Kind.SHADOW_TERRAIN, stage("TERRAIN_SOLID"), TERRAIN_CUTOUT, Blend.OFF), true);
		World water = this.shadowLayer
			? world(step, new Part("shadow_water", Translator.Kind.SHADOW_TERRAIN, stage("TERRAIN_TRANSLUCENT"), null, Blend.OFF), true) : null;
		ModelPrograms models = models(step, isOff("shadowEntities") ? null : "shadow_entities", isOff("shadowBlockEntities") ? null : "shadow_block",
			Translator.Kind.SHADOW_ENTITIES, Blend.OFF);
		// a pack that notes down the world while it draws the map wants all of it
		boolean onlySeen = !isOff("shadow.culling") && !step.writesStorage();
		step.finish = () -> {
			step.outputs.add(PackDefinition.SHADOW_DEPTH);
			if (water != null) {
				step.outputs.add(PackDefinition.SHADOW_DEPTH_TRANSLUCENT);
			}
			PackDefinition.ShadowSettings settings = shadowSettings(water != null ? make(water, Map.of()) : null, onlySeen);
			return step.pass(make(terrain, Map.of()), null, null, false, settings, make(models), null, Map.of(), Map.of(), null, null);
		};
		this.early.add(step);
	}

	/** {@code sunPathRotation} in degrees. */
	double tilt() {
		return Math.clamp(this.directives.number("sunPathRotation", 0.0), -PackParser.MAX_SUN_TILT, PackParser.MAX_SUN_TILT);
	}

	/** How far from the camera things are drawn into the shadow map. */
	double shadowReach() {
		double distance = this.directives.number("shadowDistance", 160.0);
		double share = this.directives.number("shadowDistanceRenderMul", -1.0);
		return Math.clamp(share > 0.0 ? distance * share : distance, PackParser.MIN_SHADOW_DISTANCE, PackParser.MAX_SHADOW_DISTANCE);
	}

	// ---------------------------------------------------------------- the definition

	/** @param foreign asked when every shader is written */
	PackDefinition definition(String id, String name, List<PackDefinition.BlockGroup> blocks, List<PackDefinition.EntityGroup> entities,
		List<PackDefinition.DimensionGroup> dimensions, String dimension, Supplier<PackDefinition.Foreign> foreign) throws PackError {
		List<Step> steps = new ArrayList<>(this.early);
		steps.addAll(this.late);
		Set<Step> needed = needed(steps);
		steps.removeIf(step -> !needed.contains(step));
		List<Pass> passes = new ArrayList<>();
		Set<String> worldSlot = new LinkedHashSet<>();
		for (Step step : steps) {
			while (step.outputs.size() > MAX_TARGETS) {
				// each of its programs has few enough, but they draw together: the data at the far end of the lists matter least
				String last = step.outputs.stream().max(Comparator.comparingInt(output -> step.ranks.getOrDefault(output, 0))).orElseThrow();
				LumarisClient.LOGGER.info("[Lumaris] The programs of '{}' write more than {} buffers together: '{}' is left out", step.name, MAX_TARGETS, last);
				step.outputs.remove(last);
			}
			passes.add(step.finish.make());
			if (this.early.contains(step)) {
				worldSlot.add(step.name);
			}
		}
		addBuffers();
		Set<String> hide = new HashSet<>();
		if (isOff("clouds")) {
			hide.add("clouds");
		}
		if (isOff("weather")) {
			hide.add("weather");
		}
		// the other way round: Iris has none unless the pack asks for it
		if (property("vignette") == null || isOff("vignette")) {
			hide.add("vignette");
		}
		if (isOff("underwaterOverlay")) {
			hide.add("water_overlay");
		}
		if (this.shadowMap) {
			hide.add("entity_shadows");
		}
		return new PackDefinition(id, name, "", List.of(), List.of(), List.copyOf(this.resources.values()), List.copyOf(passes), List.copyOf(passes), List.of(), SCREEN, null, blocks,
			entities, List.of(), List.of(), Set.copyOf(hide), Set.copyOf(worldSlot), List.of(), List.copyOf(this.buffers.values()), null, null, false, "true".equals(property("oldLighting")), false,
			PackDefinition.DEFAULT_WETNESS_TIME, List.of(), new Setting(tilt(), null), false,
			dimensions, dimension, passes.stream().anyMatch(pass -> pass.type() == PassType.SHADOW) ? List.of() : List.of(noShadows()), Set.copyOf(this.unwritten), List.of(), false, null, Set.of(), foreign.get());
	}

	private static String base(String name) {
		String side = name.startsWith(PackDefinition.PREV_PREFIX) ? name.substring(PackDefinition.PREV_PREFIX.length()) : name;
		return side.endsWith("_b") ? side.substring(0, side.length() - 2) : side;
	}

	/** The steps whose results reach the screen, now or in a later frame; and of those that draw the world, only the targets somebody reads. */
	private static Set<Step> needed(List<Step> steps) {
		Set<String> read = new HashSet<>(Set.of(SCREEN));
		Set<Step> out = new HashSet<>();
		boolean more = true;
		while (more) {
			more = false;
			for (Step step : steps) {
				// the depth is no colour, so the shadow step does not list it yet
				boolean shadows = step.type == PassType.SHADOW && (read.contains(PackDefinition.SHADOW_DEPTH) || read.contains(PackDefinition.SHADOW_DEPTH_TRANSLUCENT));
				if (!out.contains(step) && (shadows || step.writesStorage() || step.type == PassType.TERRAIN || step.outputs.stream().anyMatch(output -> read.contains(base(output))))) {
					out.add(step);
					step.inputs.forEach(input -> read.add(base(input.baseName())));
					step.storage.forEach(storage -> read.add(base(storage.resource())));
					more = true;
				}
			}
		}
		for (Step step : out) {
			if (step.type != PassType.FULLSCREEN && step.type != PassType.COMPUTE) {
				step.outputs.removeIf(output -> !read.contains(base(output)));
			}
		}
		return out;
	}

	private void addBuffers() {
		for (Buffer[] family : List.of(this.colors, this.shadowColors)) {
			for (Buffer buffer : family) {
				if (buffer.used.isEmpty()) {
					continue;
				}
				Setting scale = ONE;
				List<Setting> size = null;
				String asked = buffer.shadow ? null : size(buffer);
				if (asked != null) {
					String[] words = asked.strip().split("\\s+");
					if (words.length == 2 && !words[0].contains(".") && !words[1].contains(".")) {
						size = List.of(new Setting(Double.parseDouble(words[0]), null), new Setting(Double.parseDouble(words[1]), null));
					} else {
						scale = new Setting(Double.parseDouble(words[0]), null);
					}
				}
				for (boolean second : new boolean[] {false, true}) {
					if (second && (buffer.history || !buffer.used.contains("second"))) {
						continue;
					}
					String name = second ? buffer.name + "_b" : buffer.name;
					this.resources.put(name, new Resource(name, buffer.format, scale, size, buffer.shadow, buffer.clears ? buffer.clearColor : null, buffer.history,
						buffer.mipmaps ? Mipmaps.AUTO : Mipmaps.NONE, null, 1));
				}
			}
		}
	}

	private @Nullable String size(Buffer buffer) {
		for (Properties.Entry entry : this.properties.entries()) {
			String name = entry.after("size.buffer.");
			if (name != null && Directives.buffer(name) == buffer.number && entry.value().strip().matches("[\\d.]+(\\s+[\\d.]+)?")) {
				return entry.value();
			}
		}
		return null;
	}
}
