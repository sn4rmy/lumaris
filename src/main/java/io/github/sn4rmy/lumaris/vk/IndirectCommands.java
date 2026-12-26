package io.github.sn4rmy.lumaris.vk;

import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import io.github.sn4rmy.lumaris.pack.PackError;
import io.github.sn4rmy.lumaris.shader.ShaderCompiler;
import java.nio.ByteBuffer;
import java.nio.LongBuffer;
import java.util.List;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.vma.VmaAllocationCreateInfo;
import org.lwjgl.vulkan.*;

import static org.lwjgl.util.vma.Vma.*;
import static org.lwjgl.vulkan.VK10.*;

/**
 * Indirect dispatches and draws whose counts a pack's shader wrote into one of its buffers (docs/FORMAT.md §4.16). A one-invocation compute
 * shader of Lumaris's own reads the counts, clamps each to the pack's limit and writes the command into a buffer only Lumaris writes, so a
 * wrong count in the pack can never ask the GPU for more work than the pack declared. Nothing is read back to the CPU.
 */
final class IndirectCommands {
	/** One command per slot: VkDispatchIndirectCommand (12 bytes) or VkDrawIndirectCommand (16). */
	private static final int COMMAND_BYTES = 16;
	/** Every slot is bound on its own, and 256 is the most a GPU may ask for as the alignment of that (minStorageBufferOffsetAlignment). */
	static final int STRIDE = 256;
	private static final int PUSH_BYTES = 48;
	private static final String SHADER = """
		#version 460
		layout(local_size_x = 1) in;
		layout(std430, set = 0, binding = 0) readonly buffer Source { uint words[]; } source;
		layout(std430, set = 0, binding = 1) writeonly buffer Commands { uint words[]; } commands;
		layout(push_constant) uniform Args {
		    uvec4 at;     // x: first word of the counts, y: how many, z: 1 for a draw
		    uvec4 limit;  // the largest value of each count
		    uvec4 local;  // a dispatch: the workgroup size in x, y and z
		} args;
		void main() {
		    uvec3 n = uvec3(1u);
		    for (uint i = 0u; i < args.at.y; i++) {
		        n[i] = min(source.words[args.at.x + i], args.limit[i]);
		    }
		    if (args.at.z == 0u) {
		        uvec3 groups = (n + args.local.xyz - 1u) / args.local.xyz;
		        commands.words[0] = groups.x;
		        commands.words[1] = groups.y;
		        commands.words[2] = groups.z;
		    } else {
		        commands.words[0] = n.x - n.x % 3u;
		        commands.words[1] = n.y;
		        commands.words[2] = 0u;
		        commands.words[3] = 0u;
		    }
		}
		""";

	private final VkDevice vk;
	private final long buffer;
	private final long pipelineLayout;
	private final long pipeline;
	/** Set 0 of each slot: the pack's buffer the counts come from and {@link #buffer}. */
	private final long[] sets;

	/** Every slot needs its {@link #source} before it is recorded. */
	IndirectCommands(VulkanDevice device, int slots, List<Runnable> destroyers) throws PackError {
		this.vk = device.vkDevice();
		this.sets = new long[slots];
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkBufferCreateInfo info = VkBufferCreateInfo.calloc(stack).sType$Default().size((long) STRIDE * slots)
				.usage(VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_INDIRECT_BUFFER_BIT).sharingMode(VK_SHARING_MODE_EXCLUSIVE);
			VmaAllocationCreateInfo alloc = VmaAllocationCreateInfo.calloc(stack).usage(VMA_MEMORY_USAGE_AUTO_PREFER_DEVICE);
			LongBuffer out = stack.mallocLong(1);
			PointerBuffer allocation = stack.mallocPointer(1);
			VkBridge.check(vmaCreateBuffer(device.vma(), info, alloc, out, allocation, null), "vmaCreateBuffer");
			long b = out.get(0);
			long a = allocation.get(0);
			this.buffer = b;
			destroyers.add(() -> vmaDestroyBuffer(device.vma(), b, a));

			VkDescriptorSetLayoutBinding.Buffer bindings = VkDescriptorSetLayoutBinding.calloc(2, stack);
			for (int i = 0; i < 2; i++) {
				bindings.get(i).binding(i).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).descriptorCount(1).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
			}
			VkBridge.check(vkCreateDescriptorSetLayout(this.vk, VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default().pBindings(bindings), null, out),
				"vkCreateDescriptorSetLayout");
			long setLayout = out.get(0);
			destroyers.add(() -> vkDestroyDescriptorSetLayout(this.vk, setLayout, null));

			VkPipelineLayoutCreateInfo layoutInfo = VkPipelineLayoutCreateInfo.calloc(stack).sType$Default().pSetLayouts(stack.longs(setLayout))
				.pPushConstantRanges(VkPushConstantRange.calloc(1, stack).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT).size(PUSH_BYTES));
			VkBridge.check(vkCreatePipelineLayout(this.vk, layoutInfo, null, out), "vkCreatePipelineLayout");
			long layout = out.get(0);
			this.pipelineLayout = layout;
			destroyers.add(() -> vkDestroyPipelineLayout(this.vk, layout, null));

			ByteBuffer spirv = ShaderCompiler.compileInternal("<lumaris:indirect.comp>", SHADER, ShaderCompiler.Stage.COMPUTE);
			long module = 0L;
			try {
				module = Pipelines.module(this.vk, spirv);
				VkComputePipelineCreateInfo.Buffer pipelineInfo = VkComputePipelineCreateInfo.calloc(1, stack);
				pipelineInfo.get(0).sType$Default().layout(layout).stage(VkPipelineShaderStageCreateInfo.calloc(stack).sType$Default()
					.stage(VK_SHADER_STAGE_COMPUTE_BIT).module(module).pName(stack.UTF8("main")));
				int result = Pipelines.compute(this.vk, pipelineInfo, out);
				if (result != VK_SUCCESS) {
					throw new PackError("pack.json", "the indirect command pipeline failed (VkResult " + result + ")");
				}
				long p = out.get(0);
				this.pipeline = p;
				destroyers.add(() -> vkDestroyPipeline(this.vk, p, null));
			} finally {
				if (module != 0L) {
					Pipelines.destroyModule(this.vk, module);
				}
				MemoryUtil.memFree(spirv);
			}

			VkDescriptorPoolSize.Buffer sizes = VkDescriptorPoolSize.calloc(1, stack);
			sizes.get(0).type(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).descriptorCount(2 * slots);
			VkBridge.check(vkCreateDescriptorPool(this.vk, VkDescriptorPoolCreateInfo.calloc(stack).sType$Default().maxSets(slots).pPoolSizes(sizes),
				null, out), "vkCreateDescriptorPool");
			long pool = out.get(0);
			destroyers.add(() -> vkDestroyDescriptorPool(this.vk, pool, null));
			for (int slot = 0; slot < slots; slot++) {
				VkBridge.check(vkAllocateDescriptorSets(this.vk, VkDescriptorSetAllocateInfo.calloc(stack).sType$Default().descriptorPool(pool)
					.pSetLayouts(stack.longs(setLayout)), out), "vkAllocateDescriptorSets");
				this.sets[slot] = out.get(0);
				bind(stack, slot, 1, this.buffer, offset(slot), COMMAND_BYTES);
			}
		}
	}

	/** The buffer of the pack {@code slot} reads its counts from, while the GPU does not use the slot. */
	void source(int slot, long buffer) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			bind(stack, slot, 0, buffer, 0, VK_WHOLE_SIZE);
		}
	}

	private void bind(MemoryStack stack, int slot, int binding, long buffer, long offset, long range) {
		VkWriteDescriptorSet.Buffer write = VkWriteDescriptorSet.calloc(1, stack);
		write.get(0).sType$Default().dstSet(this.sets[slot]).dstBinding(binding).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).descriptorCount(1)
			.pBufferInfo(VkDescriptorBufferInfo.calloc(1, stack).buffer(buffer).offset(offset).range(range));
		vkUpdateDescriptorSets(this.vk, write, null);
	}

	long buffer() {
		return this.buffer;
	}

	static long offset(int slot) {
		return (long) slot * STRIDE;
	}

	/**
	 * Outside a render pass, after the writes of the counts are visible to compute shaders: the command of {@code slot}. {@code max}: the
	 * largest value of each count. {@code local}: the workgroup size of a dispatch, null for a draw. Leaves the compute bind point to the
	 * caller to bind again.
	 */
	void record(VkCommandBuffer cmd, MemoryStack stack, int slot, int offset, int[] max, int @org.jspecify.annotations.Nullable [] local) {
		// the previous use of this slot (an earlier repetition) has read its command; its write is available since the barrier below
		VkMemoryBarrier.Buffer again = VkMemoryBarrier.calloc(1, stack).sType$Default().dstAccessMask(VK_ACCESS_SHADER_WRITE_BIT);
		vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_DRAW_INDIRECT_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0, again, null, null);
		vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, this.pipeline);
		vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, this.pipelineLayout, 0, stack.longs(this.sets[slot]), null);
		ByteBuffer args = stack.calloc(4, PUSH_BYTES);
		args.putInt(0, offset / 4).putInt(4, max.length).putInt(8, local == null ? 1 : 0);
		for (int i = 0; i < 3; i++) {
			args.putInt(16 + 4 * i, i < max.length ? max[i] : 1);
			args.putInt(32 + 4 * i, local == null ? 1 : Math.max(1, local[i]));
		}
		vkCmdPushConstants(cmd, this.pipelineLayout, VK_SHADER_STAGE_COMPUTE_BIT, 0, args);
		vkCmdDispatch(cmd, 1, 1, 1);
		VkMemoryBarrier.Buffer written = VkMemoryBarrier.calloc(1, stack).sType$Default().srcAccessMask(VK_ACCESS_SHADER_WRITE_BIT)
			.dstAccessMask(VK_ACCESS_INDIRECT_COMMAND_READ_BIT);
		vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_DRAW_INDIRECT_BIT, 0, written, null, null);
	}
}
