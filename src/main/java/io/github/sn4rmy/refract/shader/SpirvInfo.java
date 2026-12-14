package io.github.sn4rmy.refract.shader;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Reads the few facts Refract needs straight from a SPIR-V binary. */
public final class SpirvInfo {
	private static final int MAGIC = 0x07230203;
	private static final int OP_EXECUTION_MODE = 16;
	private static final int EXECUTION_MODE_LOCAL_SIZE = 17;

	private SpirvInfo() {
	}

	/** Returns {x, y, z} from {@code OpExecutionMode LocalSize}, or null if the module has none. */
	public static int[] localSize(ByteBuffer spirv) {
		ByteBuffer words = spirv.duplicate().order(ByteOrder.LITTLE_ENDIAN);
		if (words.remaining() < 20 || words.getInt(0) != MAGIC) {
			return null;
		}
		int offset = 5 * 4;
		while (offset + 4 <= words.limit()) {
			int instruction = words.getInt(offset);
			int wordCount = instruction >>> 16;
			int opcode = instruction & 0xFFFF;
			if (wordCount == 0) {
				return null;
			}
			if (opcode == OP_EXECUTION_MODE && wordCount >= 6 && words.getInt(offset + 8) == EXECUTION_MODE_LOCAL_SIZE) {
				return new int[] {words.getInt(offset + 12), words.getInt(offset + 16), words.getInt(offset + 20)};
			}
			offset += wordCount * 4;
		}
		return null;
	}
}
