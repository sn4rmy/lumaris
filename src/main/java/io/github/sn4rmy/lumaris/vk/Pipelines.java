package io.github.sn4rmy.lumaris.vk;

import io.github.sn4rmy.lumaris.pack.PackError;
import io.github.sn4rmy.lumaris.shader.ShaderCompiler;
import io.github.sn4rmy.lumaris.shader.SpirvInfo;
import java.nio.ByteBuffer;
import java.nio.LongBuffer;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkComputePipelineCreateInfo;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkGraphicsPipelineCreateInfo;
import org.lwjgl.vulkan.VkPipelineCacheCreateInfo;
import org.lwjgl.vulkan.VkPipelineColorBlendAttachmentState;
import org.lwjgl.vulkan.VkPipelineColorBlendStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineDepthStencilStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineDynamicStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineMultisampleStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineRasterizationStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineShaderStageCreateInfo;
import org.lwjgl.vulkan.VkPipelineVertexInputStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineViewportStateCreateInfo;
import org.lwjgl.vulkan.VkShaderModuleCreateInfo;
import org.lwjgl.vulkan.VkSpecializationInfo;
import org.lwjgl.vulkan.VkSpecializationMapEntry;

import static org.lwjgl.vulkan.VK10.*;

/**
 * Shader modules and pipelines of packs, made through one {@code VkPipelineCache} that lives as long as the game: a reload (F6, an option,
 * a profile) makes the same pipelines again and gets them from the cache. Each stage gets only the specialization constants its module
 * declares, so changing an option leaves the pipelines that do not use it identical. While a pack loads, {@link PipelineBuilds} makes
 * pipelines on several threads.
 */
public final class Pipelines {
	private static @Nullable VkDevice cacheDevice;
	private static long cache;
	/** The constant ids each live shader module declares. */
	private static final Map<Long, int[]> SPEC_IDS = new ConcurrentHashMap<>();

	private Pipelines() {
	}

	public static long module(VkDevice vk, ByteBuffer spirv) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			LongBuffer out = stack.mallocLong(1);
			VkBridge.check(vkCreateShaderModule(vk, VkShaderModuleCreateInfo.calloc(stack).sType$Default().pCode(spirv), null, out), "vkCreateShaderModule");
			SPEC_IDS.put(out.get(0), SpirvInfo.specIds(spirv));
			return out.get(0);
		}
	}

	public static void destroyModule(VkDevice vk, long module) {
		SPEC_IDS.remove(module);
		vkDestroyShaderModule(vk, module, null);
	}

	/**
	 * What all graphics pipelines have in common: filled triangles, one sample, viewport and scissor set while recording. Missing are the
	 * shaders ({@link ProgramStages#apply}) and, in a pass with a depth buffer, the {@link #depth} test. {@code vertexInput}: null if the
	 * shaders make the vertices; {@code attachments}: one per colour output, null without any.
	 */
	static VkGraphicsPipelineCreateInfo.Buffer describe(MemoryStack stack, @Nullable VkPipelineVertexInputStateCreateInfo vertexInput, int cullMode, int frontFace,
		VkPipelineColorBlendAttachmentState.@Nullable Buffer attachments, long layout, long renderPass) {
		VkPipelineColorBlendStateCreateInfo blend = VkPipelineColorBlendStateCreateInfo.calloc(stack).sType$Default();
		if (attachments != null) {
			blend.pAttachments(attachments);
		}
		VkGraphicsPipelineCreateInfo.Buffer info = VkGraphicsPipelineCreateInfo.calloc(1, stack);
		info.get(0).sType$Default()
			.pVertexInputState(vertexInput != null ? vertexInput : VkPipelineVertexInputStateCreateInfo.calloc(stack).sType$Default())
			.pViewportState(VkPipelineViewportStateCreateInfo.calloc(stack).sType$Default().viewportCount(1).scissorCount(1))
			.pRasterizationState(VkPipelineRasterizationStateCreateInfo.calloc(stack).sType$Default()
				.polygonMode(VK_POLYGON_MODE_FILL).cullMode(cullMode).frontFace(frontFace).lineWidth(1.0F))
			.pMultisampleState(VkPipelineMultisampleStateCreateInfo.calloc(stack).sType$Default().rasterizationSamples(VK_SAMPLE_COUNT_1_BIT))
			.pColorBlendState(blend)
			.pDynamicState(VkPipelineDynamicStateCreateInfo.calloc(stack).sType$Default()
				.pDynamicStates(stack.ints(VK_DYNAMIC_STATE_VIEWPORT, VK_DYNAMIC_STATE_SCISSOR)))
			.layout(layout)
			.renderPass(renderPass);
		return info;
	}

	static VkPipelineDepthStencilStateCreateInfo depth(MemoryStack stack, boolean test, boolean write, int compare) {
		return VkPipelineDepthStencilStateCreateInfo.calloc(stack).sType$Default().depthTestEnable(test).depthWriteEnable(write).depthCompareOp(compare);
	}

	static long graphics(VkDevice vk, MemoryStack stack, VkGraphicsPipelineCreateInfo.Buffer info) {
		LongBuffer out = stack.mallocLong(1);
		VkBridge.check(createGraphics(vk, info, out), "vkCreateGraphicsPipelines");
		return out.get(0);
	}

	/** The same for a program of the pack: an error names its {@code file} and {@code what} it is. */
	static long graphics(VkDevice vk, MemoryStack stack, VkGraphicsPipelineCreateInfo.Buffer info, String file, String what) throws PackError {
		LongBuffer out = stack.mallocLong(1);
		int result = createGraphics(vk, info, out);
		if (result != VK_SUCCESS) {
			throw new PackError(file, what + ": vkCreateGraphicsPipelines failed (VkResult " + result + ")");
		}
		return out.get(0);
	}

	private static int createGraphics(VkDevice vk, VkGraphicsPipelineCreateInfo.Buffer info, LongBuffer out) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			for (VkGraphicsPipelineCreateInfo pipeline : info) {
				for (int i = 0; i < pipeline.stageCount(); i++) {
					usedConstants(pipeline.pStages().get(i), stack);
				}
			}
			return vkCreateGraphicsPipelines(vk, cache(vk), info, null, out);
		}
	}

	/** One with a shader of Lumaris's own. */
	static long compute(VkDevice vk, String name, String source, long layout) throws PackError {
		ByteBuffer spirv = ShaderCompiler.compileInternal(name, source, ShaderCompiler.Stage.COMPUTE);
		long module = 0L;
		try (MemoryStack stack = MemoryStack.stackPush()) {
			LongBuffer out = stack.mallocLong(1);
			module = module(vk, spirv);
			VkBridge.check(compute(vk, module, null, layout, out), "vkCreateComputePipelines for " + name);
			return out.get(0);
		} finally {
			if (module != 0L) {
				destroyModule(vk, module);
			}
			MemoryUtil.memFree(spirv);
		}
	}

	/** vkCreateComputePipelines through the cache; returns the VkResult. */
	static int compute(VkDevice vk, long module, @Nullable VkSpecializationInfo constants, long layout, LongBuffer out) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkComputePipelineCreateInfo.Buffer info = VkComputePipelineCreateInfo.calloc(1, stack);
			info.get(0).sType$Default().layout(layout).stage(VkPipelineShaderStageCreateInfo.calloc(stack).sType$Default()
				.stage(VK_SHADER_STAGE_COMPUTE_BIT).module(module).pName(stack.UTF8("main")).pSpecializationInfo(constants));
			usedConstants(info.get(0).stage(), stack);
			return vkCreateComputePipelines(vk, cache(vk), info, null, out);
		}
	}

	/** The game is closing. */
	public static void destroyCache() {
		if (cache != 0L && cacheDevice != null) {
			vkDestroyPipelineCache(cacheDevice, cache, null);
		}
		cache = 0L;
		cacheDevice = null;
	}

	private static synchronized long cache(VkDevice vk) {
		if (cache == 0L) {
			try (MemoryStack stack = MemoryStack.stackPush()) {
				LongBuffer out = stack.mallocLong(1);
				VkBridge.check(vkCreatePipelineCache(vk, VkPipelineCacheCreateInfo.calloc(stack).sType$Default(), null, out), "vkCreatePipelineCache");
				cache = out.get(0);
				cacheDevice = vk;
			}
		}
		return cache;
	}

	/** Replaces the stage's specialization info by one with only the constants its module declares, packed in id order of the original. */
	private static void usedConstants(VkPipelineShaderStageCreateInfo stage, MemoryStack stack) {
		VkSpecializationInfo all = stage.pSpecializationInfo();
		if (all == null) {
			return;
		}
		VkSpecializationMapEntry.Buffer entries = all.pMapEntries();
		ByteBuffer data = all.pData();
		if (entries == null || data == null) {
			return;
		}
		int[] ids = SPEC_IDS.getOrDefault(stage.module(), new int[0]);
		int count = 0;
		int bytes = 0;
		for (VkSpecializationMapEntry entry : entries) {
			if (declares(ids, entry.constantID())) {
				count++;
				bytes += (int) entry.size();
			}
		}
		VkSpecializationInfo used = VkSpecializationInfo.calloc(stack);
		if (count > 0) {
			VkSpecializationMapEntry.Buffer usedEntries = VkSpecializationMapEntry.calloc(count, stack);
			ByteBuffer usedData = stack.calloc(8, bytes);
			int k = 0;
			int offset = 0;
			for (VkSpecializationMapEntry entry : entries) {
				if (declares(ids, entry.constantID())) {
					usedEntries.get(k++).constantID(entry.constantID()).offset(offset).size(entry.size());
					MemoryUtil.memCopy(MemoryUtil.memAddress(data) + entry.offset(), MemoryUtil.memAddress(usedData) + offset, entry.size());
					offset += (int) entry.size();
				}
			}
			used.pMapEntries(usedEntries).pData(usedData);
		}
		stage.pSpecializationInfo(used);
	}

	private static boolean declares(int[] ids, int id) {
		for (int known : ids) {
			if (known == id) {
				return true;
			}
		}
		return false;
	}
}
