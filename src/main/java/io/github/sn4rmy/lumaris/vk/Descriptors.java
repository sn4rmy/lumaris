package io.github.sn4rmy.lumaris.vk;

import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import java.nio.LongBuffer;
import java.util.List;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import static org.lwjgl.vulkan.VK10.*;

/** Layouts, pools and sets of descriptors, and what is written into them. Images are in VK_IMAGE_LAYOUT_GENERAL, like everywhere. */
final class Descriptors {
	private Descriptors() {
	}

	/** Binding {@code i} is one descriptor of {@code types[i]}. */
	static long setLayout(VkDevice vk, List<Runnable> destroyers, int stages, int... types) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkDescriptorSetLayoutBinding.Buffer bindings = VkDescriptorSetLayoutBinding.calloc(types.length, stack);
			for (int i = 0; i < types.length; i++) {
				bindings.get(i).binding(i).descriptorType(types[i]).descriptorCount(1).stageFlags(stages);
			}
			return setLayout(vk, destroyers, bindings);
		}
	}

	static long setLayout(VkDevice vk, List<Runnable> destroyers, VkDescriptorSetLayoutBinding.Buffer bindings) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			LongBuffer out = stack.mallocLong(1);
			VkBridge.check(vkCreateDescriptorSetLayout(vk, VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default().pBindings(bindings), null, out),
				"vkCreateDescriptorSetLayout");
			long layout = out.get(0);
			destroyers.add(() -> vkDestroyDescriptorSetLayout(vk, layout, null));
			return layout;
		}
	}

	/** {@code pushBytes} of push constants for {@code pushStages}, 0 for none. */
	static long pipelineLayout(VkDevice vk, List<Runnable> destroyers, int pushStages, int pushBytes, long... setLayouts) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkPipelineLayoutCreateInfo info = VkPipelineLayoutCreateInfo.calloc(stack).sType$Default().pSetLayouts(stack.longs(setLayouts));
			if (pushBytes > 0) {
				info.pPushConstantRanges(VkPushConstantRange.calloc(1, stack).stageFlags(pushStages).size(pushBytes));
			}
			LongBuffer out = stack.mallocLong(1);
			VkBridge.check(vkCreatePipelineLayout(vk, info, null, out), "vkCreatePipelineLayout");
			long layout = out.get(0);
			destroyers.add(() -> vkDestroyPipelineLayout(vk, layout, null));
			return layout;
		}
	}

	/** Set layouts of a draw's pipeline layout: frame, inputs and its own set, then the pass's storage if it has any (not 0). */
	static long[] drawSetLayouts(long frame, long inputs, long own, long storage) {
		return storage != 0L ? new long[] {frame, inputs, own, storage} : new long[] {frame, inputs, own};
	}

	/**
	 * Binds a draw's own set 2 and, if the pass has storage ({@code storageSet} not 0), the pass's set 3 after it: binding set 2 with a
	 * pipeline layout other than the one it was last bound with disturbs every set above it.
	 */
	static void bindDrawSets(VkCommandBuffer cmd, MemoryStack stack, long pipelineLayout, long set, long storageSet) {
		vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipelineLayout, 2, storageSet != 0L ? stack.longs(set, storageSet) : stack.longs(set), null);
	}

	/** Room for {@code sets} sets; {@code counts}: a type of descriptor and how many of it there are in all of them, the next type and so on. */
	static long pool(VkDevice vk, List<Runnable> destroyers, int sets, int... counts) {
		long pool = pool(vk, sets, counts);
		destroyers.add(() -> vkDestroyDescriptorPool(vk, pool, null));
		return pool;
	}

	/** The same for the frame that is being recorded only. */
	static long framePool(VulkanDevice device, int sets, int... counts) {
		VkDevice vk = device.vkDevice();
		long pool = pool(vk, sets, counts);
		VkBridge.encoder(device).queueForDestroy(() -> vkDestroyDescriptorPool(vk, pool, null));
		return pool;
	}

	private static long pool(VkDevice vk, int sets, int... counts) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkDescriptorPoolSize.Buffer sizes = VkDescriptorPoolSize.calloc(counts.length / 2, stack);
			for (int i = 0; i < sizes.capacity(); i++) {
				sizes.get(i).type(counts[2 * i]).descriptorCount(counts[2 * i + 1]);
			}
			LongBuffer out = stack.mallocLong(1);
			VkBridge.check(vkCreateDescriptorPool(vk, VkDescriptorPoolCreateInfo.calloc(stack).sType$Default().maxSets(sets).pPoolSizes(sizes), null, out),
				"vkCreateDescriptorPool");
			return out.get(0);
		}
	}

	static long allocate(VkDevice vk, long pool, long setLayout) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			LongBuffer out = stack.mallocLong(1);
			VkBridge.check(vkAllocateDescriptorSets(vk, VkDescriptorSetAllocateInfo.calloc(stack).sType$Default().descriptorPool(pool)
				.pSetLayouts(stack.longs(setLayout)), out), "vkAllocateDescriptorSets");
			return out.get(0);
		}
	}

	/** An image with its sampler. */
	static void texture(MemoryStack stack, VkWriteDescriptorSet write, long set, int binding, long view, long sampler) {
		write.sType$Default().dstSet(set).dstBinding(binding).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(1)
			.pImageInfo(VkDescriptorImageInfo.calloc(1, stack).sampler(sampler).imageView(view).imageLayout(VK_IMAGE_LAYOUT_GENERAL));
	}

	/** An image alone: {@code type} says whether it is sampled or storage. */
	static void image(MemoryStack stack, VkWriteDescriptorSet write, long set, int binding, int type, long view) {
		write.sType$Default().dstSet(set).dstBinding(binding).descriptorType(type).descriptorCount(1)
			.pImageInfo(VkDescriptorImageInfo.calloc(1, stack).imageView(view).imageLayout(VK_IMAGE_LAYOUT_GENERAL));
	}

	static void sampler(MemoryStack stack, VkWriteDescriptorSet write, long set, int binding, long sampler) {
		write.sType$Default().dstSet(set).dstBinding(binding).descriptorType(VK_DESCRIPTOR_TYPE_SAMPLER).descriptorCount(1)
			.pImageInfo(VkDescriptorImageInfo.calloc(1, stack).sampler(sampler));
	}

	static void uniforms(MemoryStack stack, VkWriteDescriptorSet write, long set, int binding, long buffer, long offset, long bytes) {
		buffer(stack, write, set, binding, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, buffer, offset, bytes);
	}

	/** All of it from {@code offset} with VK_WHOLE_SIZE as {@code bytes}. */
	static void storageBuffer(MemoryStack stack, VkWriteDescriptorSet write, long set, int binding, long buffer, long offset, long bytes) {
		buffer(stack, write, set, binding, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, buffer, offset, bytes);
	}

	private static void buffer(MemoryStack stack, VkWriteDescriptorSet write, long set, int binding, int type, long buffer, long offset, long bytes) {
		write.sType$Default().dstSet(set).dstBinding(binding).descriptorType(type).descriptorCount(1)
			.pBufferInfo(VkDescriptorBufferInfo.calloc(1, stack).buffer(buffer).offset(offset).range(bytes));
	}
}
