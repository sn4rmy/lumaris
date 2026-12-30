package io.github.sn4rmy.lumaris.shader;

import io.github.sn4rmy.lumaris.PlayerState;
import io.github.sn4rmy.lumaris.pack.PackDefinition;
import io.github.sn4rmy.lumaris.pack.PackError;
import io.github.sn4rmy.lumaris.pack.TextureFormat;
import io.github.sn4rmy.lumaris.shader.SpirvInfo.Kind;
import io.github.sn4rmy.lumaris.shader.SpirvInfo.Resource;
import io.github.sn4rmy.lumaris.shader.SpirvInfo.Scalar;
import io.github.sn4rmy.lumaris.shader.SpirvInfo.Varying;
import java.nio.ByteBuffer;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.IntConsumer;
import java.util.function.ObjLongConsumer;
import org.jspecify.annotations.Nullable;

import static org.lwjgl.vulkan.VK10.*;

/**
 * What a program of a pass can use: its bindings, vertex attributes and colour outputs. Compiled shaders are checked against it, because
 * Vulkan does not: a shader that does not fit its pipeline is undefined behaviour, from wrong colours to a lost device.
 */
public final class ShaderInterface {
	/**
	 * {@code type} as {@link Resource#glsl()} names it; {@code size} of a uniform block or storage buffer in bytes; {@code access} for storage:
	 * 1 read only, 2 read and write, 0 for anything else.
	 */
	private record Slot(String name, String type, @Nullable TextureFormat format, long size, boolean vertexOnly, int access, int spirvFormat) {
		Slot(String name, String type, @Nullable TextureFormat format, long size, boolean vertexOnly) {
			this(name, type, format, size, vertexOnly, 0, format != null ? format.spirvFormat() : 0);
		}
	}

	/** A compiled shader of a program. */
	public record Shader(ShaderCompiler.Stage stage, String path, ByteBuffer spirv) {}

	/** What the GPU allows in geometry and tessellation shaders; the components are those of all vertices together. */
	public record StageLimits(int geometryVertices, int geometryComponents, int geometryInvocations, int patchVertices, int subgroupOperations) {}

	/** Something a shader can ask for that the game's Vulkan device does not enable, and what it looks like in GLSL. */
	private record Feature(String name, String pattern, String gpuFeature) {
		Feature(String name, String pattern) {
			this(name, pattern, "");
		}
	}

	/** SPIR-V capabilities every Vulkan device has, or that the game enables (DrawParameters). */
	private static final Set<Integer> CAPABILITIES = Set.of(
		0, 1, // Matrix, Shader
		43, 44, 46, 47, 49, 50, 51, // Sampled1D, Image1D, SampledBuffer, ImageBuffer, StorageImageExtendedFormats, ImageQuery, DerivativeControl
		4427 // DrawParameters
	);
	private static final int CAPABILITY_GROUP_NON_UNIFORM = 61;
	private static final int CAPABILITY_GROUP_NON_UNIFORM_QUAD = 68;
	private static final Map<Integer, Feature> FEATURES = Map.ofEntries(
		Map.entry(2, new Feature("geometry shaders", "(?!)", "geometry_shaders")),
		Map.entry(3, new Feature("tessellation shaders", "(?!)", "tessellation")),
		Map.entry(9, new Feature("16-bit floats", "\\b(float16_t|f16\\w+)\\b", "float16")),
		Map.entry(10, new Feature("double precision", "\\b(double|dvec[234]|dmat\\w+)\\b", "float64")),
		Map.entry(11, new Feature("64-bit integers", "\\b(u?int64_t|[iu]64vec[234])\\b", "int64")),
		Map.entry(22, new Feature("16-bit integers", "\\b(u?int16_t|[iu]16vec[234])\\b", "int16")),
		Map.entry(25, new Feature("textureGather with several or non-constant offsets", "\\btextureGatherOffsets?\\b", "image_gather_extended")),
		Map.entry(32, new Feature("gl_ClipDistance", "\\bgl_ClipDistance\\b", "clip_distance")),
		Map.entry(33, new Feature("gl_CullDistance", "\\bgl_CullDistance\\b", "cull_distance")),
		Map.entry(35, new Feature("per-sample shading", "\\b(sample|gl_SampleID|gl_SamplePosition)\\b")),
		Map.entry(39, new Feature("8-bit integers", "\\b(u?int8_t|[iu]8vec[234])\\b", "int8")),
		Map.entry(40, new Feature("subpass inputs", "\\b[iu]?subpassInput\\w*\\b")),
		Map.entry(52, new Feature("interpolateAt functions", "\\binterpolateAt\\w+\\b")),
		Map.entry(55, new Feature("reading images without a format qualifier", "\\b[iu]?image[123]D\\w*\\b", "storage_read_without_format")),
		Map.entry(56, new Feature("writing images without a format qualifier", "\\b[iu]?image[123]D\\w*\\b", "storage_write_without_format")),
		Map.entry(4433, new Feature("16-bit values in buffers", "\\b(float16_t|u?int16_t|f16\\w+|[iu]16vec[234])\\b", "storage_16bit")),
		Map.entry(4448, new Feature("8-bit values in buffers", "\\b(u?int8_t|[iu]8vec[234])\\b", "storage_8bit")),
		Map.entry(4439, new Feature("gl_ViewIndex", "\\bgl_ViewIndex\\b")),
		Map.entry(4472, new Feature("ray queries", "\\brayQueryEXT\\b", "ray_query")),
		Map.entry(5347, new Feature("buffer addresses", "\\bbuffer_reference\\b", "ray_query")),
		Map.entry(5301, new Feature("descriptor indexing", "\\bnonuniformEXT\\b")),
		Map.entry(5379, new Feature("demote", "\\bdemote\\b"))
	);

	private final String pass;
	/** By set and binding. */
	private final Map<Integer, Map<Integer, Slot>> sets = new TreeMap<>();
	private final Map<Integer, Scalar> attributes = new TreeMap<>();
	private List<String> outputs = List.of();
	private List<Scalar> outputTypes = List.of();
	/** The outputs the program being checked writes; null for all. */
	private @Nullable List<String> written;
	private int pushConstantSize;
	/** VkSubgroupFeatureFlagBits usable in every stage a pack can write. */
	private final int subgroupOperations;
	/** Locations that can be passed from the vertex to the fragment shader. */
	private final int varyingLocations;
	/** SPIR-V capabilities of the optional GPU features the device has turned on (docs/FORMAT.md §6.5), with the feature names. */
	private final Map<Integer, String> featureCapabilities;
	/** Ids of the optional GPU features the device has turned on. */
	private final Set<String> features;
	private final StageLimits stageLimits;
	private ShaderNames names;
	private final Set<Integer> used = new HashSet<>();
	private IntConsumer texels = binding -> {
	};
	private ObjLongConsumer<Integer> blocks = (binding, bytes) -> {
	};
	private Runnable player = () -> {
	};

	public ShaderInterface(String pass, int subgroupOperations, int varyingLocations, StageLimits stageLimits, Map<Integer, String> featureCapabilities, Set<String> features) {
		this.pass = pass;
		this.subgroupOperations = subgroupOperations;
		this.varyingLocations = varyingLocations;
		this.featureCapabilities = featureCapabilities;
		this.features = features;
		this.stageLimits = stageLimits;
	}

	/** What the pass's shaders may declare by name; set before anything is checked. */
	public ShaderInterface names(ShaderNames names) {
		this.names = names;
		return this;
	}

	public ShaderNames names() {
		return this.names;
	}

	/** Whether a checked shader uses this. */
	public boolean used(int set, int binding) {
		return this.used.contains(set << 16 | binding);
	}

	/** {@code taker} gets the bindings in set 1 whose size matters to a shader that is checked ({@link Resource#texels}). */
	public ShaderInterface texels(IntConsumer taker) {
		this.texels = taker;
		return this;
	}

	/** {@code taker} gets the storage buffers in set 3 that a checked shader declares, with the bytes its block takes without a last array of open length. */
	public ShaderInterface blocks(ObjLongConsumer<Integer> taker) {
		this.blocks = taker;
		return this;
	}

	/** The block of {@code <lumaris_player.glsl>}; {@code taker} runs when a checked shader reads it. */
	public ShaderInterface player(Runnable taker) {
		this.player = taker;
		return uniforms(0, PlayerState.BINDING, "the state of the player", PlayerState.SIZE);
	}

	private ShaderInterface slot(int set, int binding, Slot slot) {
		this.sets.computeIfAbsent(set, k -> new TreeMap<>()).put(binding, slot);
		return this;
	}

	/** One of the game's textures. */
	public ShaderInterface texture(int set, int binding, String name) {
		return texture(set, binding, name, "2D", false, TextureFormat.Numbers.FLOAT);
	}

	/** {@code dims}: 2D, 2DArray or 3D. */
	public ShaderInterface texture(int set, int binding, String name, String dims, boolean compare, TextureFormat.Numbers numbers) {
		return slot(set, binding, new Slot(name, numbers.prefix + "sampler" + dims + (compare ? "Shadow" : ""), null, 0, false));
	}

	/**
	 * {@code dims}: 2D, 2DArray or 3D. {@code format} is the pack's, {@code used} the one this GPU has for it (docs/FORMAT.md §3): the
	 * compiler has already changed the shader's format qualifiers to it.
	 */
	public ShaderInterface storageImage(int set, int binding, String name, String dims, TextureFormat format, TextureFormat used) {
		return slot(set, binding, new Slot(name, format.numbers().prefix + "image" + dims, format, 0, false, 2, used.spirvFormat()));
	}

	/** A storage image of the pass's {@code storage} (set 3), as {@link #storageImage}; {@code write}: the pass may write it. */
	public ShaderInterface storage(int set, int binding, String name, String dims, TextureFormat format, TextureFormat used, boolean write) {
		return slot(set, binding, new Slot(name, format.numbers().prefix + "image" + dims, format, 0, false, write ? 2 : 1, used.spirvFormat()));
	}

	/** A storage buffer of {@code size} bytes; {@code write}: the pass may write it. */
	public ShaderInterface storageBuffer(int set, int binding, String name, long size, boolean write) {
		return slot(set, binding, new Slot(name, "storage buffer", null, size, false, write ? 2 : 1, 0));
	}

	public ShaderInterface uniforms(int set, int binding, String name, int size) {
		return slot(set, binding, new Slot(name, "uniform block", null, size, false));
	}

	/** The scene of {@code world_rays}. */
	public ShaderInterface accelerationStructure(int set, int binding, String name) {
		return slot(set, binding, new Slot(name, "accelerationStructureEXT", null, 0, false));
	}

	/** An array of 2D textures and the sampler for them, at the next binding. */
	public ShaderInterface textures(int set, int binding, String name) {
		return slot(set, binding, new Slot(name, "array of texture2D", null, 0, false)).slot(set, binding + 1, new Slot("the sampler of " + name, "sampler", null, 0, false));
	}

	/** {@code type}: samplerBuffer, isamplerBuffer or usamplerBuffer. */
	public ShaderInterface texelBuffer(int set, int binding, String name, String type, boolean vertexOnly) {
		return slot(set, binding, new Slot(name, type, null, 0, vertexOnly));
	}

	public ShaderInterface attribute(int location, int vkFormat) {
		this.attributes.put(location, switch (vkFormat) {
			case VK_FORMAT_R16G16_SINT, VK_FORMAT_R32G32_SINT, VK_FORMAT_R32G32B32_SINT, VK_FORMAT_R32G32B32A32_SINT -> Scalar.INT;
			case VK_FORMAT_R8G8B8A8_UINT, VK_FORMAT_R16G16_UINT, VK_FORMAT_R32G32_UINT, VK_FORMAT_R32G32B32_UINT -> Scalar.UINT;
			default -> Scalar.FLOAT;
		});
		return this;
	}

	/** A program without vertex data: it makes its vertices from gl_VertexIndex and the pass's resources. */
	public ShaderInterface noAttributes() {
		this.attributes.clear();
		return this;
	}

	/** The colour outputs by location, with what each takes. */
	public ShaderInterface outputs(List<String> outputs, List<TextureFormat.Numbers> numbers) {
		this.outputs = outputs;
		this.outputTypes = numbers.stream().map(n -> switch (n) {
			case FLOAT -> Scalar.FLOAT;
			case UINT -> Scalar.UINT;
			case INT -> Scalar.INT;
		}).toList();
		return this;
	}

	/** The program that is checked next: the outputs it does not write need no value. */
	public ShaderInterface program(PackDefinition.Program program) {
		this.written = program.writes();
		return this;
	}

	public ShaderInterface pushConstants(int size) {
		this.pushConstantSize = size;
		return this;
	}

	/** Refuses a stage this GPU does not have. */
	public void checkStage(ShaderCompiler.Stage stage, String path) throws PackError {
		String feature = switch (stage) {
			case GEOMETRY -> "geometry_shaders";
			case TESS_CONTROL, TESS_EVALUATION -> "tessellation";
			default -> null;
		};
		if (feature != null && !this.features.contains(feature)) {
			throw new PackError(path, 1, where() + "this GPU or its driver does not offer " + stage.text() + " shaders (feature '" + feature + "': give the pass \"enabled\": \"feature."
				+ feature + "\" and another one for GPUs without it, or list the feature in \"requires\")");
		}
	}

	/** Checks the shaders of a program, in pipeline order, against the pass and against each other. */
	public void checkGraphics(ShaderCompiler compiler, List<Shader> shaders) throws PackError {
		SpirvInfo previous = null;
		Shader before = null;
		for (Shader shader : shaders) {
			SpirvInfo info = new SpirvInfo(shader.spirv(), null);
			checkCommon(compiler, shader.path(), shader.stage(), info);
			if (previous == null) {
				checkAttributes(compiler, shader, info);
			} else {
				checkVaryings(compiler, before, previous, shader, info);
			}
			switch (shader.stage()) {
				case TESS_CONTROL -> checkCount(compiler, shader, info, "layout(vertices = ...)", SpirvInfo.MODE_OUTPUT_VERTICES, this.stageLimits.patchVertices);
				case GEOMETRY -> checkGeometry(compiler, shader, info, before.stage() == ShaderCompiler.Stage.TESS_EVALUATION ? previous : null);
				case FRAGMENT -> checkOutputs(compiler, shader.path(), info);
				default -> {
				}
			}
			if (shader.stage() != ShaderCompiler.Stage.FRAGMENT) {
				for (Varying out : info.outputs) {
					if (out.location() >= this.varyingLocations) {
						throw compiler.declarations(shader.path(), shader.stage()).atLocation("out", out.location(), where() + "the " + shader.stage().text()
							+ " shader writes location " + out.location() + ", this GPU allows 0 to " + (this.varyingLocations - 1));
					}
				}
			}
			previous = info;
			before = shader;
		}
	}

	private void checkAttributes(ShaderCompiler compiler, Shader vertex, SpirvInfo info) throws PackError {
		for (Varying in : info.inputs) {
			Scalar expected = this.attributes.get(in.location());
			if (expected == null || expected != in.type()) {
				throw compiler.declarations(vertex.path(), vertex.stage()).atLocation("in", in.location(), where() + "the vertex shader reads "
					+ in.glsl() + " from location " + in.location() + ", but " + (this.attributes.isEmpty() ? "this pass has no vertex data (use gl_VertexIndex)"
					: expected == null ? "the vertices have only locations " + numbers(this.attributes.keySet())
					: "the vertices have " + expected.glsl(1) + " values there") + (this.attributes.isEmpty() ? "" : "; read them with the built-in header"));
			}
		}
	}

	private void checkVaryings(ShaderCompiler compiler, Shader from, SpirvInfo fromInfo, Shader to, SpirvInfo toInfo) throws PackError {
		for (Varying in : toInfo.inputs) {
			Varying out = fromInfo.outputs.stream().filter(v -> v.location() == in.location() && v.component() == in.component()).findFirst().orElse(null);
			String unknown = this.names.unknownVarying(in.location());
			if (unknown != null) {
				throw compiler.declarations(to.path(), to.stage()).atLocation("in", in.location(), where() + "the " + to.stage().text() + " shader reads '" + unknown
					+ "', but the " + from.stage().text() + " shader " + from.path() + " has no output of that name");
			}
			if (out == null || out.type() != in.type() || out.components() != in.components() || out.patch() != in.patch()) {
				throw compiler.declarations(to.path(), to.stage()).atLocation("in", in.location(), where() + "the " + to.stage().text() + " shader reads "
					+ in.glsl() + " from location " + in.location() + ", but the " + from.stage().text() + " shader " + from.path() + " writes "
					+ (out == null ? "nothing there" : out.glsl() + " there"));
			}
		}
	}

	private void checkCount(ShaderCompiler compiler, Shader shader, SpirvInfo info, String what, int mode, int limit) throws PackError {
		int count = info.modes.getOrDefault(mode, 1);
		if (count > limit) {
			throw compiler.declarations(shader.path(), shader.stage()).at("\\blayout\\s*\\(", where() + what + " is " + count + ", this GPU allows " + limit);
		}
	}

	/** {@code tessellation}: the evaluation shader before it, null without tessellation. */
	private void checkGeometry(ShaderCompiler compiler, Shader shader, SpirvInfo info, @Nullable SpirvInfo tessellation) throws PackError {
		String problem = null;
		if (!info.modes.containsKey(SpirvInfo.MODE_TRIANGLES)) {
			problem = "a geometry shader gets triangles: declare layout(triangles) in";
		} else if (tessellation != null && (tessellation.modes.containsKey(SpirvInfo.MODE_ISOLINES) || tessellation.modes.containsKey(SpirvInfo.MODE_POINTS))) {
			problem = "the tessellation evaluation shader makes lines or points, but the geometry shader reads triangles";
		}
		if (problem != null) {
			throw compiler.declarations(shader.path(), shader.stage()).at("\\blayout\\s*\\(", where() + problem);
		}
		checkCount(compiler, shader, info, "layout(max_vertices = ...)", SpirvInfo.MODE_OUTPUT_VERTICES, this.stageLimits.geometryVertices);
		checkCount(compiler, shader, info, "layout(invocations = ...)", SpirvInfo.MODE_INVOCATIONS, this.stageLimits.geometryInvocations);
		int components = 4 + info.outputs.stream().mapToInt(Varying::components).sum();
		int vertices = info.modes.getOrDefault(SpirvInfo.MODE_OUTPUT_VERTICES, 0);
		if ((long) components * vertices > this.stageLimits.geometryComponents) {
			throw compiler.declarations(shader.path(), shader.stage()).at("\\bmax_vertices\\b", where() + "max_vertices " + vertices + " with " + components
				+ " values per vertex (gl_Position is 4 of them) makes " + components * vertices + ", this GPU allows " + this.stageLimits.geometryComponents);
		}
	}

	private void checkOutputs(ShaderCompiler compiler, String fragmentPath, SpirvInfo fragment) throws PackError {
		Set<Integer> written = new HashSet<>();
		for (Varying out : fragment.outputs) {
			written.add(out.location());
			String problem = null;
			if (out.location() >= this.outputs.size()) {
				problem = "the fragment shader writes location " + out.location() + ", but the pass has " + (this.outputs.isEmpty() ? "no colour outputs"
					: this.outputs.size() + " colour output" + (this.outputs.size() == 1 ? "" : "s") + " (locations from 0: " + String.join(", ", this.outputs) + ")");
			} else if (out.type() != this.outputTypes.get(out.location())) {
				problem = "output '" + this.outputs.get(out.location()) + "' takes " + this.outputTypes.get(out.location()).glsl(1)
					+ " values, but the fragment shader writes " + out.glsl();
			} else if (out.index() != 0) {
				problem = "layout(index = ...) on outputs is not supported";
			}
			if (problem != null) {
				throw compiler.declarations(fragmentPath, ShaderCompiler.Stage.FRAGMENT).atLocation("out", out.location(), where() + problem);
			}
		}
		for (int i = 0; i < this.outputs.size(); i++) {
			if (!written.contains(i) && (this.written == null || this.written.contains(this.outputs.get(i)))) {
				throw compiler.declarations(fragmentPath, ShaderCompiler.Stage.FRAGMENT).atLocation("out", i, where() + "the fragment shader does not write location "
					+ i + " (output '" + this.outputs.get(i) + "'); without it the contents are undefined (a program that leaves it alone lists the others in \"writes\")");
			}
		}
	}

	public void checkCompute(ShaderCompiler compiler, String path, SpirvInfo info) throws PackError {
		checkCommon(compiler, path, ShaderCompiler.Stage.COMPUTE, info);
	}

	/**
	 * Checks the size of a compute shader's workgroup, with the pack's options applied, against the GPU's limits. {@code volume}: the pass
	 * dispatches over the depth of a 3D resource, so local_size_z may be more than 1.
	 */
	public void checkWorkgroup(ShaderCompiler compiler, String path, SpirvInfo info, int[] maxSize, int maxInvocations, int maxSharedBytes, boolean volume)
		throws PackError {
		int[] size = info.workgroupSize;
		long invocations = 1;
		String problem = null;
		for (int i = 0; i < 3; i++) {
			invocations *= size[i];
			if (size[i] < 1 || size[i] > maxSize[i]) {
				problem = "local_size_" + "xyz".charAt(i) + " is " + size[i] + ", this GPU allows 1 to " + maxSize[i];
			}
		}
		if (problem == null && size[2] != 1 && !volume) {
			problem = "local_size_z must be 1, not " + size[2] + " (it can be more when the pass's first output is 3D or it has 'invocations')";
		}
		if (problem == null && invocations > maxInvocations) {
			problem = "local_size " + size[0] + "x" + size[1] + " is " + invocations + " invocations per workgroup, this GPU allows " + maxInvocations;
		}
		if (problem != null) {
			throw compiler.declarations(path, ShaderCompiler.Stage.COMPUTE).at("\\blayout\\s*\\([^)]*local_size_", where() + problem);
		}
		if (info.sharedSize > maxSharedBytes) {
			throw compiler.declarations(path, ShaderCompiler.Stage.COMPUTE).at("\\bshared\\b", where() + "shared variables take " + info.sharedSize
				+ " bytes, this GPU allows " + maxSharedBytes);
		}
	}

	private void checkCommon(ShaderCompiler compiler, String path, ShaderCompiler.Stage stage, SpirvInfo info) throws PackError {
		for (int capability : info.capabilities) {
			int subgroupOperations = switch (stage) {
				case TESS_CONTROL, TESS_EVALUATION, GEOMETRY -> this.stageLimits.subgroupOperations;
				default -> this.subgroupOperations;
			};
			boolean subgroup = capability >= CAPABILITY_GROUP_NON_UNIFORM && capability <= CAPABILITY_GROUP_NON_UNIFORM_QUAD;
			if (CAPABILITIES.contains(capability) || this.featureCapabilities.containsKey(capability)
				|| subgroup && (subgroupOperations & 1 << capability - CAPABILITY_GROUP_NON_UNIFORM) != 0) {
				continue;
			}
			Feature feature = subgroup ? new Feature("these subgroup operations", "\\bsubgroup\\w+\\b")
				: FEATURES.getOrDefault(capability, new Feature("SPIR-V capability " + capability, "(?!)"));
			throw compiler.declarations(path, stage).at(feature.pattern, where() + "the shader needs " + feature.name
				+ (subgroup ? ", which this GPU does not support" : ", which this GPU or its driver does not offer"
					+ (feature.gpuFeature.isEmpty() ? "" : " (feature '" + feature.gpuFeature + "': test LUMARIS_FEATURE_" + feature.gpuFeature.toUpperCase(java.util.Locale.ROOT) + ")")));
		}
		if (info.pushConstantSize > this.pushConstantSize) {
			throw compiler.declarations(path, stage).at("\\bpush_constant\\b", where() + "push constants are not available to packs (use an option or a uniform)");
		}
		for (Resource r : info.resources) {
			this.used.add(r.set() << 16 | r.binding());
			if (r.set() == 0 && r.binding() == PlayerState.BINDING) {
				this.player.run();
			}
			if (r.set() == 1 && r.texels()) {
				this.texels.accept(r.binding());
			}
			if (r.set() == 3 && r.kind() == Kind.STORAGE_BUFFER) {
				this.blocks.accept(r.binding(), r.size());
			}
			String problem = problem(r, stage);
			if (problem != null) {
				throw compiler.declarations(path, stage).atBinding(r.set(), r.binding(), where() + problem);
			}
		}
	}

	private @Nullable String problem(Resource r, ShaderCompiler.Stage stage) {
		String at = "set = " + r.set() + ", binding = " + r.binding();
		Map<Integer, Slot> set = this.sets.getOrDefault(r.set(), Map.of());
		Slot slot = set.get(r.binding());
		String unknown = this.names.unknown(r.set(), r.binding());
		if (unknown != null) {
			return this.names.explain(r.set(), unknown);
		}
		if (slot == null) {
			return "the shader uses " + at + " (" + r.glsl() + "), but " + (set.isEmpty() ? "this pass has nothing in set " + r.set()
				: "set " + r.set() + " has only " + String.join(", ", set.entrySet().stream().map(e -> e.getKey() + ": " + e.getValue().name).toList()));
		}
		if (!slot.type.equals(r.glsl())) {
			return at + " is " + slot.name + ", " + withArticle(slot.type) + ", but the shader declares " + withArticle(r.glsl());
		}
		if (slot.vertexOnly && stage != ShaderCompiler.Stage.VERTEX) {
			return at + " (" + slot.name + ") can only be read in the vertex shader";
		}
		// format 0: declared without one, which only compiles into a module that needs the features checked above
		if (r.kind() == Kind.STORAGE_IMAGE && slot.format != null && r.image().format() != 0 && r.image().format() != slot.spirvFormat) {
			return at + " is " + slot.name + " with format " + slot.format.id() + ": declare it with layout(" + slot.format.glsl() + ")";
		}
		if ((r.kind() == Kind.UNIFORM_BUFFER || r.kind() == Kind.STORAGE_BUFFER) && r.size() > slot.size) {
			return at + " is " + slot.name + " with " + slot.size + " bytes, but the shader declares a block of " + r.size() + " bytes";
		}
		if (slot.access == 1 && r.writable()) {
			return at + " is " + slot.name + ", which this pass only reads: declare it readonly (or give it \"access\": \"read_write\")";
		}
		String feature = stage == ShaderCompiler.Stage.COMPUTE ? null : stage == ShaderCompiler.Stage.FRAGMENT ? "fragment_stores" : "vertex_stores";
		if (slot.access == 2 && r.writable() && feature != null && !this.features.contains(feature)) {
			return at + " is " + slot.name + ": writing storage in a " + stage.text() + " shader needs the GPU feature '"
				+ feature + "', which this GPU or its driver does not offer (test LUMARIS_FEATURE_" + feature.toUpperCase(java.util.Locale.ROOT)
				+ "; declare it readonly to only read it)";
		}
		return null;
	}

	private String where() {
		return "pass '" + this.pass + "': ";
	}

	private static String withArticle(String type) {
		return ("aeio".indexOf(type.charAt(0)) >= 0 ? "an " : "a ") + type;
	}

	private static String numbers(Set<Integer> numbers) {
		return String.join(", ", numbers.stream().map(String::valueOf).toList());
	}
}
