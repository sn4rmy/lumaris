package io.github.sn4rmy.lumaris.shader;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.jspecify.annotations.Nullable;

/**
 * What a compiled shader reads, writes and needs, read straight from the SPIR-V binary. The optimizer has removed what the shader
 * declares but does not use, so everything here matters to the pipeline.
 */
public final class SpirvInfo {
	/** {@code TEXTURE}: an image without a sampler, {@code PLAIN_SAMPLER}: a sampler without an image. */
	public enum Kind { SAMPLER, TEXTURE, PLAIN_SAMPLER, STORAGE_IMAGE, TEXEL_BUFFER, UNIFORM_BUFFER, STORAGE_BUFFER, ACCELERATION_STRUCTURE, OTHER }

	public enum Scalar {
		FLOAT("float", "vec", ""), INT("int", "ivec", "i"), UINT("uint", "uvec", "u"), OTHER("value", "values", "");

		private final String scalar;
		private final String vector;
		private final String prefix;

		Scalar(String scalar, String vector, String prefix) {
			this.scalar = scalar;
			this.vector = vector;
			this.prefix = prefix;
		}

		public String glsl(int components) {
			return components == 1 ? this.scalar : this.vector + components;
		}
	}

	public static final int DIM_2D = 1;
	private static final int DIM_BUFFER = 5;
	private static final int DIM_SUBPASS = 6;

	/** The image type of a sampler, texel buffer or storage image; {@code format} is a SPIR-V image format, 0 for none. */
	public record Image(Scalar sampled, int dim, boolean shadow, boolean arrayed, boolean multisampled, int format) {
		/** The name of the type in GLSL, with {@code base} "sampler" or "image". */
		public String glsl(String base) {
			String dims = switch (this.dim) {
				case 0 -> "1D";
				case DIM_2D -> "2D";
				case 2 -> "3D";
				case 3 -> "Cube";
				case 4 -> "2DRect";
				case DIM_BUFFER -> "Buffer";
				default -> "?";
			};
			return this.sampled.prefix + base + dims + (this.multisampled ? "MS" : "") + (this.arrayed ? "Array" : "") + (this.shadow ? "Shadow" : "");
		}
	}

	/**
	 * A variable with a set and a binding. {@code count} is the array size (1 if it is none, 0 if unknown), {@code size} a uniform or storage
	 * block's bytes (without a runtime array at its end), {@code writable} false for storage declared {@code readonly}. {@code texels}: the
	 * shader reads single texels of the sampler ({@code texelFetch}) or asks for its size or levels, so these matter.
	 */
	public record Resource(int set, int binding, Kind kind, @Nullable Image image, int count, long size, boolean writable, boolean texels) {
		public String glsl() {
			String type = switch (this.kind) {
				case SAMPLER, TEXEL_BUFFER -> this.image.glsl("sampler");
				case TEXTURE -> this.image.glsl("texture");
				case PLAIN_SAMPLER -> "sampler";
				case STORAGE_IMAGE -> this.image.glsl("image");
				case UNIFORM_BUFFER -> "uniform block";
				case STORAGE_BUFFER -> "storage buffer";
				case ACCELERATION_STRUCTURE -> "accelerationStructureEXT";
				case OTHER -> "resource packs cannot use";
			};
			return this.count == 1 ? type : "array of " + type;
		}
	}

	/**
	 * One location of a stage's inputs or outputs. {@code index} is 1 for the second colour of dual-source blending, {@code patch}: one value
	 * per patch, not per vertex.
	 */
	public record Varying(int location, int component, Scalar type, int components, int index, boolean patch) {
		public String glsl() {
			return (this.patch ? "patch " : "") + this.type.glsl(this.components);
		}
	}

	private static final int OP_ENTRY_POINT = 15;
	private static final int OP_EXECUTION_MODE = 16;
	private static final int OP_CAPABILITY = 17;
	private static final int OP_TYPE_INT = 21;
	private static final int OP_TYPE_FLOAT = 22;
	private static final int OP_TYPE_VECTOR = 23;
	private static final int OP_TYPE_MATRIX = 24;
	private static final int OP_TYPE_IMAGE = 25;
	private static final int OP_TYPE_SAMPLER = 26;
	private static final int OP_TYPE_SAMPLED_IMAGE = 27;
	private static final int OP_TYPE_ARRAY = 28;
	private static final int OP_TYPE_RUNTIME_ARRAY = 29;
	private static final int OP_TYPE_STRUCT = 30;
	private static final int OP_TYPE_POINTER = 32;
	private static final int OP_CONSTANT = 43;
	private static final int OP_SPEC_CONSTANT = 50;
	private static final int OP_SPEC_CONSTANT_COMPOSITE = 51;
	private static final int OP_VARIABLE = 59;
	private static final int OP_LOAD = 61;
	private static final int OP_DECORATE = 71;
	private static final int OP_MEMBER_DECORATE = 72;
	private static final int OP_IMAGE_FETCH = 95;
	private static final int OP_IMAGE = 100;
	private static final int OP_IMAGE_QUERY_SIZE_LOD = 103;
	private static final int OP_IMAGE_QUERY_SIZE = 104;
	private static final int OP_IMAGE_QUERY_LOD = 105;
	private static final int OP_IMAGE_QUERY_LEVELS = 106;
	private static final int OP_TYPE_ACCELERATION_STRUCTURE = 5341;

	private static final int EXECUTION_MODE_LOCAL_SIZE = 17;

	/** Execution modes of tessellation and geometry shaders. */
	public static final int MODE_INVOCATIONS = 0;
	public static final int MODE_POINTS = 10;
	public static final int MODE_TRIANGLES = 22;
	public static final int MODE_ISOLINES = 25;
	public static final int MODE_OUTPUT_VERTICES = 26;

	private static final int MODEL_TESS_CONTROL = 1;
	private static final int MODEL_TESS_EVALUATION = 2;
	private static final int MODEL_GEOMETRY = 3;

	private static final int SPEC_ID = 1;
	private static final int BUFFER_BLOCK = 3;
	private static final int NON_WRITABLE = 24;
	private static final int ARRAY_STRIDE = 6;
	private static final int MATRIX_STRIDE = 7;
	private static final int BUILT_IN = 11;
	private static final int PATCH = 15;
	private static final int LOCATION = 30;
	private static final int COMPONENT = 31;
	private static final int INDEX = 32;
	private static final int BINDING = 33;
	private static final int DESCRIPTOR_SET = 34;
	private static final int OFFSET = 35;
	private static final int BUILT_IN_WORKGROUP_SIZE = 25;

	private static final int UNIFORM_CONSTANT = 0;
	private static final int INPUT = 1;
	private static final int UNIFORM = 2;
	private static final int OUTPUT = 3;
	private static final int WORKGROUP = 4;
	private static final int PUSH_CONSTANT = 9;
	private static final int STORAGE_BUFFER = 12;

	/** An instruction that defines a type, constant or variable: its operands without the result id. */
	private record Instruction(int op, int[] operands) {}

	public final Set<Integer> capabilities = new TreeSet<>();
	public final List<Resource> resources = new ArrayList<>();
	public final List<Varying> inputs = new ArrayList<>();
	public final List<Varying> outputs = new ArrayList<>();
	/** Bytes of the push constant block, 0 without one. */
	public int pushConstantSize;
	/** {x, y, z} with specialization constants resolved; null if the shader has none. */
	public int @Nullable [] workgroupSize;
	/** Bytes of compute {@code shared} variables. */
	public long sharedSize;

	/** Execution modes with their first argument, 0 without one. */
	public final Map<Integer, Integer> modes = new HashMap<>();
	private int model;
	private boolean patchVariable;

	private final Map<Integer, Instruction> definitions = new HashMap<>();
	/** The variable a value was loaded from, for samplers and what is made of them. */
	private final Map<Integer, Integer> loaded = new HashMap<>();
	/** Variables with {@link Resource#texels}; 0 for one that could not be told. */
	private final Set<Integer> texels = new HashSet<>();
	/** Decorations with their first argument (0 without one), per id and per struct member ({@code member(id, index)}). */
	private final Map<Long, Map<Integer, Integer>> decorations = new HashMap<>();
	private final @Nullable ByteBuffer specData;

	/** {@code specData} holds the pack's option values, 4 bytes for each constant_id from 0; null for the defaults in the shader. */
	public SpirvInfo(ByteBuffer spirv, @Nullable ByteBuffer specData) {
		this.specData = specData;
		ByteBuffer words = spirv.duplicate().order(ByteOrder.LITTLE_ENDIAN);
		List<Integer> variables = new ArrayList<>();
		int[] literalSize = null;
		for (int offset = 5 * 4; offset + 4 <= words.limit(); ) {
			int count = words.getInt(offset) >>> 16;
			int op = words.getInt(offset) & 0xFFFF;
			if (count == 0) {
				break;
			}
			int[] w = new int[count - 1];
			for (int i = 0; i < w.length; i++) {
				w[i] = words.getInt(offset + 4 + i * 4);
			}
			offset += count * 4;
			switch (op) {
				case OP_CAPABILITY -> this.capabilities.add(w[0]);
				case OP_ENTRY_POINT -> this.model = w[0];
				case OP_EXECUTION_MODE -> {
					this.modes.put(w[1], w.length > 2 ? w[2] : 0);
					if (w[1] == EXECUTION_MODE_LOCAL_SIZE) {
						literalSize = new int[] {w[2], w[3], w[4]};
					}
				}
				case OP_DECORATE -> decorate(w[0], w[1], w.length > 2 ? w[2] : 0);
				case OP_MEMBER_DECORATE -> decorate(member(w[0], w[1]), w[2], w.length > 3 ? w[3] : 0);
				case OP_TYPE_INT, OP_TYPE_FLOAT, OP_TYPE_VECTOR, OP_TYPE_MATRIX, OP_TYPE_IMAGE, OP_TYPE_SAMPLER, OP_TYPE_SAMPLED_IMAGE, OP_TYPE_ARRAY, OP_TYPE_RUNTIME_ARRAY,
					OP_TYPE_STRUCT, OP_TYPE_POINTER, OP_TYPE_ACCELERATION_STRUCTURE -> this.definitions.put(w[0], new Instruction(op, Arrays.copyOfRange(w, 1, w.length)));
				// {type, result id, ...}: kept as {type, ...}
				case OP_CONSTANT, OP_SPEC_CONSTANT, OP_SPEC_CONSTANT_COMPOSITE, OP_VARIABLE -> {
					int[] operands = new int[w.length - 1];
					operands[0] = w[0];
					System.arraycopy(w, 2, operands, 1, w.length - 2);
					this.definitions.put(w[1], new Instruction(op, operands));
					if (op == OP_VARIABLE) {
						variables.add(w[1]);
					}
				}
				case OP_LOAD -> {
					Instruction from = this.definitions.get(w[2]);
					if (from != null && from.op == OP_VARIABLE && from.operands[1] == UNIFORM_CONSTANT) {
						this.loaded.put(w[1], w[2]);
					}
				}
				case OP_IMAGE -> {
					if (this.loaded.containsKey(w[2])) {
						this.loaded.put(w[1], this.loaded.get(w[2]));
					}
				}
				case OP_IMAGE_FETCH, OP_IMAGE_QUERY_SIZE_LOD, OP_IMAGE_QUERY_SIZE, OP_IMAGE_QUERY_LOD, OP_IMAGE_QUERY_LEVELS ->
					this.texels.add(this.loaded.getOrDefault(w[2], 0));
				default -> {
				}
			}
		}
		this.workgroupSize = literalSize;
		for (Map.Entry<Integer, Instruction> e : this.definitions.entrySet()) {
			// local_size_x_id and the like: gl_WorkGroupSize is made of specialization constants and wins over the literal size
			if (e.getValue().op == OP_SPEC_CONSTANT_COMPOSITE && decoration(e.getKey(), BUILT_IN, -1) == BUILT_IN_WORKGROUP_SIZE) {
				int[] c = e.getValue().operands;
				this.workgroupSize = new int[] {constant(c[1]), constant(c[2]), constant(c[3])};
			}
		}
		for (int id : variables) {
			readVariable(id);
		}
	}

	/** The constant_id of every specialization constant the module declares. */
	public static int[] specIds(ByteBuffer spirv) {
		ByteBuffer words = spirv.duplicate().order(ByteOrder.LITTLE_ENDIAN);
		List<Integer> ids = new ArrayList<>();
		for (int offset = 5 * 4; offset + 4 <= words.limit(); ) {
			int count = words.getInt(offset) >>> 16;
			if (count == 0) {
				break;
			}
			if ((words.getInt(offset) & 0xFFFF) == OP_DECORATE && count >= 4 && words.getInt(offset + 8) == SPEC_ID) {
				ids.add(words.getInt(offset + 12));
			}
			offset += count * 4;
		}
		return ids.stream().mapToInt(Integer::intValue).toArray();
	}

	/**
	 * Changes, in place, the format of storage image types with a format in {@code changes} (SPIR-V image formats, old to new). The new
	 * format must have the same kind of numbers; a shader may write more channels than a format has.
	 */
	public static void patchStorageFormats(ByteBuffer spirv, Map<Integer, Integer> changes) {
		ByteBuffer copy = spirv.duplicate().order(ByteOrder.LITTLE_ENDIAN);
		for (int offset = 5 * 4; offset + 4 <= copy.limit(); ) {
			int count = copy.getInt(offset) >>> 16;
			if (count == 0) {
				break;
			}
			// OpTypeImage: result id, sampled type, dim, depth, arrayed, multisampled, sampled (2 for storage), format
			if ((copy.getInt(offset) & 0xFFFF) == OP_TYPE_IMAGE && count >= 9 && copy.getInt(offset + 7 * 4) == 2) {
				Integer format = changes.get(copy.getInt(offset + 8 * 4));
				if (format != null) {
					copy.putInt(offset + 8 * 4, format);
				}
			}
			offset += count * 4;
		}
	}

	private static long member(int id, int index) {
		return (long) (index + 1) << 32 | id;
	}

	private void decorate(long target, int decoration, int value) {
		this.decorations.computeIfAbsent(target, k -> new HashMap<>()).put(decoration, value);
	}

	private int decoration(long target, int decoration, int fallback) {
		return this.decorations.getOrDefault(target, Map.of()).getOrDefault(decoration, fallback);
	}

	/** The value of a 32-bit constant, 0 if it is computed from specialization constants. */
	private int constant(int id) {
		Instruction c = this.definitions.get(id);
		if (c == null || c.op != OP_CONSTANT && c.op != OP_SPEC_CONSTANT) {
			return 0;
		}
		int specId = decoration(id, SPEC_ID, -1);
		if (c.op == OP_SPEC_CONSTANT && this.specData != null && specId >= 0 && specId * 4 + 4 <= this.specData.limit()) {
			return this.specData.getInt(specId * 4);
		}
		return c.operands[1];
	}

	private void readVariable(int id) {
		int[] variable = this.definitions.get(id).operands;
		int storage = variable[1];
		int type = this.definitions.get(variable[0]).operands[1];
		switch (storage) {
			case INPUT, OUTPUT -> {
				if (decoration(id, BUILT_IN, -1) < 0) {
					Instruction t = this.definitions.get(type);
					this.patchVariable = decoration(id, PATCH, -1) >= 0 || t.op == OP_TYPE_STRUCT && decoration(member(type, 0), PATCH, -1) >= 0;
					boolean perVertex = storage == INPUT ? this.model == MODEL_GEOMETRY || this.model == MODEL_TESS_CONTROL || this.model == MODEL_TESS_EVALUATION
						: this.model == MODEL_TESS_CONTROL;
					// an array with the value of every vertex
					addVaryings(storage == INPUT ? this.inputs : this.outputs, id, perVertex && !this.patchVariable && t.op == OP_TYPE_ARRAY ? t.operands[0] : type);
				}
			}
			case PUSH_CONSTANT -> this.pushConstantSize = (int) size(type);
			case WORKGROUP -> this.sharedSize += size(type);
			case UNIFORM_CONSTANT, UNIFORM, STORAGE_BUFFER -> addResource(id, type, storage);
			default -> {
			}
		}
	}

	private void addResource(int id, int type, int storage) {
		int count = 1;
		Instruction t = this.definitions.get(type);
		while (t != null && (t.op == OP_TYPE_ARRAY || t.op == OP_TYPE_RUNTIME_ARRAY)) {
			count *= t.op == OP_TYPE_ARRAY ? constant(t.operands[1]) : 0;
			type = t.operands[0];
			t = this.definitions.get(type);
		}
		Kind kind = Kind.OTHER;
		Image image = null;
		long size = 0;
		boolean writable = decoration(id, NON_WRITABLE, -1) < 0;
		if (storage == STORAGE_BUFFER || storage == UNIFORM && decoration(type, BUFFER_BLOCK, -1) >= 0) {
			kind = Kind.STORAGE_BUFFER;
			size = size(type);
			if (writable && t != null && t.op == OP_TYPE_STRUCT) {
				writable = false;
				for (int i = 0; i < t.operands.length; i++) {
					writable |= decoration(member(type, i), NON_WRITABLE, -1) < 0;
				}
			}
		} else if (storage == UNIFORM) {
			kind = Kind.UNIFORM_BUFFER;
			size = size(type);
		} else if (t != null && t.op == OP_TYPE_ACCELERATION_STRUCTURE) {
			kind = Kind.ACCELERATION_STRUCTURE;
		} else if (t != null && t.op == OP_TYPE_SAMPLER) {
			kind = Kind.PLAIN_SAMPLER;
		} else if (t != null && (t.op == OP_TYPE_SAMPLED_IMAGE || t.op == OP_TYPE_IMAGE)) {
			// image: {sampled type, dim, depth, arrayed, multisampled, sampled (1) or storage (2), format}
			int[] i = t.op == OP_TYPE_SAMPLED_IMAGE ? this.definitions.get(t.operands[0]).operands : t.operands;
			image = new Image(scalar(i[0]), i[1], i[2] == 1, i[3] == 1, i[4] == 1, i[6]);
			if (i[1] == DIM_SUBPASS) {
				kind = Kind.OTHER;
			} else if (i[5] == 2) {
				kind = Kind.STORAGE_IMAGE;
			} else if (i[1] == DIM_BUFFER) {
				kind = Kind.TEXEL_BUFFER;
			} else {
				kind = t.op == OP_TYPE_SAMPLED_IMAGE ? Kind.SAMPLER : Kind.TEXTURE;
			}
		}
		this.resources.add(new Resource(decoration(id, DESCRIPTOR_SET, 0), decoration(id, BINDING, 0), kind, image, count, size, writable,
			this.texels.contains(id) || this.texels.contains(0)));
	}

	/** Adds one entry per location; blocks and arrays of them have their locations on the members or counted from the variable's. */
	private void addVaryings(List<Varying> out, int id, int type) {
		Instruction t = this.definitions.get(type);
		int location = decoration(id, LOCATION, 0);
		if (t.op != OP_TYPE_STRUCT) {
			addVarying(out, location, decoration(id, COMPONENT, 0), decoration(id, INDEX, 0), type);
			return;
		}
		for (int i = 0; i < t.operands.length; i++) {
			if (decoration(member(type, i), BUILT_IN, -1) >= 0) {
				return;
			}
			location = decoration(member(type, i), LOCATION, location);
			location = addVarying(out, location, decoration(member(type, i), COMPONENT, 0), 0, t.operands[i]);
		}
	}

	/** Returns the location after the variable's last one. */
	private int addVarying(List<Varying> out, int location, int component, int index, int type) {
		Instruction t = this.definitions.get(type);
		switch (t.op) {
			case OP_TYPE_ARRAY, OP_TYPE_MATRIX -> {
				int count = t.op == OP_TYPE_ARRAY ? constant(t.operands[1]) : t.operands[1];
				for (int i = 0; i < count; i++) {
					location = addVarying(out, location, component, index, t.operands[0]);
				}
				return location;
			}
			case OP_TYPE_STRUCT -> {
				for (int field : t.operands) {
					location = addVarying(out, location, 0, index, field);
				}
				return location;
			}
			case OP_TYPE_VECTOR -> out.add(new Varying(location, component, scalar(t.operands[0]), t.operands[1], index, this.patchVariable));
			default -> out.add(new Varying(location, component, scalar(type), 1, index, this.patchVariable));
		}
		return location + 1;
	}

	private Scalar scalar(int type) {
		Instruction t = this.definitions.get(type);
		if (t != null && t.op == OP_TYPE_FLOAT) {
			return Scalar.FLOAT;
		}
		return t != null && t.op == OP_TYPE_INT ? t.operands[1] == 1 ? Scalar.INT : Scalar.UINT : Scalar.OTHER;
	}

	/** Bytes of a type: by its offsets and strides where it has them (blocks), otherwise packed with vec3 as vec4. */
	private long size(int type) {
		Instruction t = this.definitions.get(type);
		if (t == null) {
			return 4;
		}
		return switch (t.op) {
			case OP_TYPE_INT, OP_TYPE_FLOAT -> t.operands[0] / 8;
			case OP_TYPE_VECTOR -> size(t.operands[0]) * (t.operands[1] == 3 ? 4 : t.operands[1]);
			case OP_TYPE_MATRIX -> size(t.operands[0]) * t.operands[1];
			case OP_TYPE_ARRAY -> {
				int stride = decoration(type, ARRAY_STRIDE, 0);
				yield (stride != 0 ? stride : size(t.operands[0])) * Math.max(0L, constant(t.operands[1]));
			}
			case OP_TYPE_STRUCT -> {
				long end = 0;
				for (int i = 0; i < t.operands.length; i++) {
					end = Math.max(end, decoration(member(type, i), OFFSET, (int) end) + memberSize(type, i, t.operands[i]));
				}
				yield end;
			}
			default -> 0;
		};
	}

	/** Like {@link #size}, but a vec3 at the end of a block takes 12 bytes and matrices have their stride on the member. */
	private long memberSize(int struct, int index, int type) {
		Instruction t = this.definitions.get(type);
		if (t != null && t.op == OP_TYPE_VECTOR) {
			return size(t.operands[0]) * t.operands[1];
		}
		if (t != null && t.op == OP_TYPE_MATRIX) {
			return (long) decoration(member(struct, index), MATRIX_STRIDE, 16) * t.operands[1];
		}
		return size(type);
	}
}
