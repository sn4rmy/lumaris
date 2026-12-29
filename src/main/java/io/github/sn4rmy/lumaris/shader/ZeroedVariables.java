package io.github.sn4rmy.lumaris.shader;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.lwjgl.system.MemoryUtil;

/**
 * Lets the variables of a shader start at zero. A shader that reads one before it writes it gets garbage in Vulkan, while the OpenGL
 * drivers old packs were written on gave it a zero, so their authors never noticed.
 */
final class ZeroedVariables {
	private static final int HEADER = 5;
	private static final int BOUND = 3;
	private static final int OP_UNDEF = 1;
	private static final int OP_TYPE_FIRST = 19;
	private static final int OP_TYPE_LAST = 39;
	private static final int OP_TYPE_POINTER = 32;
	private static final int OP_CONSTANT_NULL = 46;
	private static final int OP_VARIABLE = 59;
	private static final int PRIVATE = 6;
	private static final int FUNCTION = 7;

	private ZeroedVariables() {}

	/** Frees {@code spirv} and returns what to use in its place, also allocated with MemoryUtil. */
	static ByteBuffer apply(ByteBuffer spirv) {
		spirv.order(ByteOrder.LITTLE_ENDIAN);
		int words = spirv.remaining() / 4;
		Set<Integer> plain = new HashSet<>();
		Map<Integer, Integer> pointees = new HashMap<>();
		// the zeros to define, by type: the ids of undefined values, and one for the variables of the type
		Map<Integer, List<Integer>> zeros = new HashMap<>();
		Map<Integer, Integer> starts = new HashMap<>();
		int bound = spirv.getInt(BOUND * 4);
		int added = 0;
		for (int at = HEADER; at < words; at += count(spirv, at)) {
			int op = spirv.getInt(at * 4) & 0xFFFF;
			if (op >= OP_TYPE_FIRST && op <= OP_TYPE_LAST) {
				plain.add(spirv.getInt((at + 1) * 4));
			}
			if (op == OP_TYPE_POINTER) {
				pointees.put(spirv.getInt((at + 1) * 4), spirv.getInt((at + 3) * 4));
			} else if (op == OP_UNDEF) {
				zeros.computeIfAbsent(spirv.getInt((at + 1) * 4), type -> new ArrayList<>()).add(spirv.getInt((at + 2) * 4));
			} else if (startless(spirv, at, op)) {
				int type = pointees.get(spirv.getInt((at + 1) * 4));
				if (plain.contains(type)) {
					added++;
					if (!starts.containsKey(type)) {
						starts.put(type, bound);
						zeros.computeIfAbsent(type, t -> new ArrayList<>()).add(bound++);
					}
				}
			}
		}
		if (zeros.isEmpty()) {
			return spirv;
		}
		ByteBuffer out = MemoryUtil.memAlloc((words + added + starts.size() * 3) * 4).order(ByteOrder.LITTLE_ENDIAN);
		for (int i = 0; i < HEADER; i++) {
			out.putInt(i == BOUND ? bound : spirv.getInt(i * 4));
		}
		for (int at = HEADER; at < words; at += count(spirv, at)) {
			int op = spirv.getInt(at * 4) & 0xFFFF;
			int count = count(spirv, at);
			if (op == OP_UNDEF) {
				continue;
			}
			Integer start = startless(spirv, at, op) ? starts.get(pointees.get(spirv.getInt((at + 1) * 4))) : null;
			out.putInt(start != null ? count + 1 << 16 | op : spirv.getInt(at * 4));
			for (int i = 1; i < count; i++) {
				out.putInt(spirv.getInt((at + i) * 4));
			}
			if (start != null) {
				out.putInt(start);
			}
			if (op >= OP_TYPE_FIRST && op <= OP_TYPE_LAST) {
				int type = spirv.getInt((at + 1) * 4);
				for (int id : zeros.getOrDefault(type, List.of())) {
					out.putInt(3 << 16 | OP_CONSTANT_NULL).putInt(type).putInt(id);
				}
			}
		}
		MemoryUtil.memFree(spirv);
		return out.flip();
	}

	private static int count(ByteBuffer spirv, int at) {
		return Math.max(1, spirv.getInt(at * 4) >>> 16);
	}

	/** A variable of a function or of the whole shader that is given no value. */
	private static boolean startless(ByteBuffer spirv, int at, int op) {
		if (op != OP_VARIABLE || count(spirv, at) != 4) {
			return false;
		}
		int storage = spirv.getInt((at + 3) * 4);
		return storage == PRIVATE || storage == FUNCTION;
	}
}
