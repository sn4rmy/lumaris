package io.github.sn4rmy.lumaris.compat.legacy;

import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** Where in the frame block each uniform of a pack is (std140). One place for the whole pack, filled once per frame. */
final class UniformLayout {
	/** @param count 0 for a single value, else the length of an array */
	record Entry(String name, String type, int count, int offset) {}

	private record Shape(int align, int size) {}

	private static final Map<String, Shape> SHAPES = Map.ofEntries(Map.entry("float", new Shape(4, 4)), Map.entry("int", new Shape(4, 4)), Map.entry("uint", new Shape(4, 4)),
		Map.entry("bool", new Shape(4, 4)), Map.entry("vec2", new Shape(8, 8)), Map.entry("ivec2", new Shape(8, 8)), Map.entry("uvec2", new Shape(8, 8)),
		Map.entry("bvec2", new Shape(8, 8)), Map.entry("vec3", new Shape(16, 12)), Map.entry("ivec3", new Shape(16, 12)), Map.entry("uvec3", new Shape(16, 12)),
		Map.entry("bvec3", new Shape(16, 12)), Map.entry("vec4", new Shape(16, 16)), Map.entry("ivec4", new Shape(16, 16)), Map.entry("uvec4", new Shape(16, 16)),
		Map.entry("bvec4", new Shape(16, 16)), Map.entry("mat2", new Shape(16, 32)), Map.entry("mat3", new Shape(16, 48)), Map.entry("mat4", new Shape(16, 64)));

	private final Map<String, Entry> entries = new LinkedHashMap<>();
	private final int start;
	private int end;

	/** @param start the first free byte of the block, a multiple of 16 */
	UniformLayout(int start) {
		this.start = start;
		this.end = start;
	}

	/** Null for a type no uniform here can have. */
	@Nullable Entry place(String name, String type, int count) {
		Shape shape = SHAPES.get(type);
		if (shape == null) {
			return null;
		}
		return this.entries.computeIfAbsent(name + " " + type + " " + count, key -> {
			int align = count > 0 ? 16 : shape.align;
			int offset = (this.end + align - 1) / align * align;
			this.end = offset + (count > 0 ? count * ((shape.size + 15) / 16 * 16) : shape.size);
			return new Entry(name, type, count, offset);
		});
	}

	Iterable<Entry> entries() {
		return this.entries.values();
	}

	int bytes() {
		return (this.end + 15) / 16 * 16 - this.start;
	}
}
