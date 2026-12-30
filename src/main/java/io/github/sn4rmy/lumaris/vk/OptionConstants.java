package io.github.sn4rmy.lumaris.vk;

import java.nio.ByteBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkSpecializationInfo;
import org.lwjgl.vulkan.VkSpecializationMapEntry;

/** The values of the pack's options as specialization constants: 4 bytes each, option {@code i} is constant {@code i}. */
record OptionConstants(ByteBuffer data, int count) {
	private static final int CUTOUT = 1000;
	private static final int VERTEX_LAYOUT = 1001;

	VkSpecializationInfo info(MemoryStack stack) {
		return VkSpecializationInfo.calloc(stack).pMapEntries(entries(stack, this.count)).pData(this.data);
	}

	/** Constant 1000 after them: the alpha below which the game leaves pixels out, 0 where it draws all. */
	VkSpecializationInfo info(MemoryStack stack, float cutout) {
		return info(stack, cutout, 0);
	}

	/** And constant 1001: how the vertices of the models lie in the game's buffer ({@code lumaris_entityLayout}). */
	VkSpecializationInfo info(MemoryStack stack, float cutout, int vertexLayout) {
		ByteBuffer all = stack.malloc(4, this.count * 4 + 8);
		MemoryUtil.memCopy(MemoryUtil.memAddress(this.data), MemoryUtil.memAddress(all), this.count * 4L);
		all.putFloat(this.count * 4, cutout).putInt(this.count * 4 + 4, vertexLayout);
		VkSpecializationMapEntry.Buffer entries = entries(stack, this.count + 2);
		entries.get(this.count).constantID(CUTOUT);
		entries.get(this.count + 1).constantID(VERTEX_LAYOUT);
		return VkSpecializationInfo.calloc(stack).pMapEntries(entries).pData(all);
	}

	private static VkSpecializationMapEntry.Buffer entries(MemoryStack stack, int count) {
		VkSpecializationMapEntry.Buffer entries = VkSpecializationMapEntry.calloc(count, stack);
		for (int i = 0; i < count; i++) {
			entries.get(i).constantID(i).offset(i * 4).size(4);
		}
		return entries;
	}
}
